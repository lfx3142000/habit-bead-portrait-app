package com.habitbeads.app.data.candidate

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.habitbeads.app.backup.BackupCodec
import com.habitbeads.app.backup.SafetyCodec
import com.habitbeads.app.backup.SafetyCopy
import com.habitbeads.app.data.HabitEntryEntity
import java.security.MessageDigest

private const val MAX_CHANGES = 4096
private fun hash(bytes: ByteArray) =
    java.math.BigInteger(1, MessageDigest.getInstance("SHA-256").digest(bytes)).toString(16)

private fun stamp(id: WorkingIdentity, revision: Long, digest: String) =
    "${id.epoch}|${id.generation}|$revision|$digest"

private class Cell(val habit: Int, val date: String)
private class Change(val revision: Long, val prior: String, val cell: Cell,
                     val was: Int, val after: Int, val time: Long) {
    fun key(id: WorkingIdentity): String {
        // Prior binds the generation, epoch, expected revision and preceding digest.
        val body = "bead-v1|$prior|${cell.habit}|${cell.date}|$was|$after|$time"
        return stamp(id, revision, hash(body.toByteArray()))
    }
}

private fun Cursor.number(index: Int): Long {
    check(getType(index) == Cursor.FIELD_TYPE_INTEGER)
    return getLong(index)
}

private fun Cursor.text(index: Int): String {
    check(getType(index) == Cursor.FIELD_TYPE_STRING)
    return getString(index)
}

// Projection over a validated base. A physically present zero is distinct from
// an absent row. Only an actual 1 -> 0 transition removes the entry.
private class Projection(val copy: SafetyCopy) {
    private val changes = mutableMapOf<Pair<Int,String>,HabitEntryEntity?>()
    private var size = copy.entries.size

    private fun find(cell: Cell): HabitEntryEntity? {
        val k = cell.habit to cell.date
        if (changes.containsKey(k)) return changes[k]
        val index = copy.entries.binarySearch {
            val byId = it.habitId.compareTo(cell.habit)
            if (byId != 0) byId else it.dateKey.compareTo(cell.date)
        }
        return copy.entries.getOrNull(index)
    }

    fun count(cell: Cell): Int {
        BackupCodec.checkDate(cell.date)
        require(copy.habits.any { it.id == cell.habit && !it.isArchived })
        return find(cell)?.count ?: 0
    }

    fun apply(change: Change) {
        val cell = change.cell
        check(count(cell) == change.was && change.time >= 0)
        check(change.after in 0..9 && kotlin.math.abs(change.after - change.was) == 1)
        if (find(cell) == null) size++
        if (change.after == 0) size--
        check(size in 0..BackupCodec.MAX_ENTRIES)
        changes[cell.habit to cell.date] = if (change.after == 0) null
            else HabitEntryEntity(cell.habit,cell.date,change.after,change.time)
    }

    fun image(revision: Long, paid: Boolean): ByteArray {
        val entries = copy.entries.filterNot { changes.containsKey(it.habitId to it.dateKey) } +
            changes.values.filterNotNull()
        check(entries.size == size)
        return SafetyCodec.encode(SafetyCopy(copy.settings.copy(revision=revision),copy.sequence,
            copy.habits,entries.sortedWith(compareBy({ it.habitId },{ it.dateKey }))),paid)
    }
}

internal class Generation private constructor(
    val id: WorkingIdentity, private val base: ByteArray, private val paid: Boolean,
    private val baseRevision: Long, val key: String, private val log: List<Change>,
    private val decoded: SafetyCopy?
) {
    private constructor(id: WorkingIdentity, bytes: ByteArray, paid: Boolean, copy: SafetyCopy) :
        this(id,bytes,paid,copy.settings.revision,stamp(id,copy.settings.revision,hash(bytes)),emptyList(),copy)
    constructor(id: WorkingIdentity, bytes: ByteArray, paid: Boolean) :
        this(id,bytes,paid,SafetyCodec.decode(bytes,paid))

    val revision get() = baseRevision + log.size
    val changeCount get() = log.size
    val baseSize get() = base.size
    private val projection by lazy {
        Projection(decoded ?: SafetyCodec.decode(base,paid)).also { state -> log.forEach(state::apply) }
    }
    val bytes get() = if (log.isEmpty()) base.copyOf() else projection.image(revision,paid)

    fun adjust(habit: Int, date: String, delta: Int): Generation? {
        require(delta == 1 || delta == -1)
        val cell = Cell(habit,date)
        val count = projection.count(cell)
        val after = (count + delta).coerceIn(0,9)
        if (after == count) return null
        check(log.size < MAX_CHANGES && revision < Long.MAX_VALUE-1)
        val change = Change(revision+1,key,cell,count,after,System.currentTimeMillis())
        return Generation(id,base,paid,baseRevision,change.key(id),log+change,decoded).also {
            it.projection // enforce capacity and replay legality before any SQL
        }
    }

    fun append(db: SQLiteDatabase, expected: Generation, currentAccess: Boolean) {
        val c = log.last()
        check(paid == currentAccess && expected.id == id && expected.key == c.prior &&
            expected.revision+1 == c.revision && revision == c.revision)
        db.execSQL("INSERT INTO bead_changes VALUES(?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any>(id.epoch,id.generation.toString(),c.revision,c.prior,c.cell.habit,c.cell.date,
                c.was,c.after,c.time,key))
    }

    // Validate all bytes and chain links on each read. Keep one decoded active base
    // and compact semantic replay results for sealed generations, scoped to the lease.
    class Verifier {
        private class Proof(val id: WorkingIdentity, val digest: String, val paid: Boolean,
                            val baseRevision: Long, val tail: String)
        private val proofs = mutableMapOf<Long,Proof>()
        private var active: Pair<Proof,SafetyCopy>? = null

        fun read(db: SQLiteDatabase, id: WorkingIdentity, bytes: ByteArray, paid: Boolean,
                 baseKey: String, current: Boolean): Generation {
            check(id.epoch in 1L..32L)
            val digest = hash(bytes)
            val prior = proofs[id.epoch]?.takeIf { it.id == id && it.digest == digest && it.paid == paid }
            var copy = active?.takeIf { it.first === prior }?.second
            if (prior == null || (current && copy == null)) copy = SafetyCodec.decode(bytes,paid)
            val revision = copy?.settings?.revision ?: checkNotNull(prior).baseRevision
            var tail = stamp(id,revision,digest)
            check(tail == baseKey)
            val log = mutableListOf<Change>()
            db.rawQuery("""SELECT uuid,revision,prior,habit,day,was,afterCount,changedAt,stamp,epoch
                FROM bead_changes WHERE epoch=? ORDER BY revision LIMIT ${MAX_CHANGES+1}""",
                arrayOf(id.epoch.toString())).use { c ->
                while (c.moveToNext()) {
                    check(log.size < MAX_CHANGES && c.number(9) == id.epoch && c.text(0) == id.generation.toString())
                    check(revision < Long.MAX_VALUE-log.size-1 && c.number(1) == revision+log.size+1)
                    check(c.text(2) == tail && c.number(3) in 1L..Int.MAX_VALUE.toLong())
                    check(c.number(5) in 0L..9L && c.number(6) in 0L..9L)
                    val change = Change(c.number(1),tail,Cell(c.getInt(3),c.text(4)),
                        c.getInt(5),c.getInt(6),c.number(7))
                    BackupCodec.checkDate(change.cell.date)
                    tail = change.key(id)
                    check(tail == c.text(8))
                    log.add(change)
                }
            }
            val result = Generation(id,bytes,paid,revision,tail,log,copy)
            if (log.isNotEmpty() && prior?.tail != tail) result.projection
            val verified = Proof(id,digest,paid,revision,tail)
            proofs[id.epoch] = verified
            if (current) active = verified to checkNotNull(copy)
            return result
        }
    }
}
