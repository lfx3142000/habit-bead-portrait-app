package com.habitbeads.app.data.candidate

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.habitbeads.app.backup.BackupCodec
import com.habitbeads.app.backup.SafetyCodec
import com.habitbeads.app.backup.SafetyCopy
import com.habitbeads.app.data.HabitEntryEntity
import java.security.MessageDigest

private const val SEGMENT = 4096
private val digests = object : ThreadLocal<MessageDigest>() {
    override fun initialValue() = MessageDigest.getInstance("SHA-256")
}

// Preserve the exact lowercase, unpadded representation of existing stamps.
private fun hash(bytes: ByteArray): String {
    val digest = checkNotNull(digests.get()).digest(bytes)
    val digits = "0123456789abcdef"
    val out = CharArray(64)
    for (i in digest.indices) {
        val v = digest[i].toInt() and 255
        out[i*2] = digits[v ushr 4]
        out[i*2+1] = digits[v and 15]
    }
    var first = 0
    while (first < 63 && out[first] == '0') first++
    return String(out,first,64-first)
}

private fun stamp(id: WorkingIdentity, revision: Long, digest: String) =
    "${id.epoch}|${id.generation}|$revision|$digest"

private fun sealStamp(id: WorkingIdentity, revision: Long, prior: String, image: ByteArray) =
    stamp(id,revision,hash("segment-v1|$prior|${hash(image)}".toByteArray()))

private fun editStamp(id: WorkingIdentity, revision: Long, prior: String, digest: String) =
    stamp(id,revision,hash("editor-v1|$prior|$digest".toByteArray()))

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

// All reads run inside one SQLite transaction. Size before allocating and copy
// once per part instead of doubling a buffer, then copying the entire result.
internal fun SQLiteDatabase.readParts(epoch: Long, revision: Long? = null, edit: Boolean = false,
                                     inspect: (Cursor) -> Unit = {}): ByteArray {
    val table = if (revision == null) "parts" else if (edit) "editor_parts" else "segment_parts"
    val where = if (revision == null) "epoch=?" else "epoch=? AND revision=?"
    val args = if (revision == null) arrayOf(epoch.toString()) else arrayOf(epoch.toString(),revision.toString())
    val size = rawQuery("SELECT sum(length(data)) FROM $table WHERE $where",args).use { c ->
        check(c.moveToFirst())
        c.number(0).also { check(it in 1L..BackupCodec.MAX_BYTES.toLong()) }.toInt()
    }
    val image = ByteArray(size)
    var at = 0
    val extra = if (revision == null) "" else ",revision,prior,stamp"
    rawQuery("SELECT n,data,epoch$extra FROM $table WHERE $where ORDER BY n",args).use { c ->
        check(c.count == (size+65535)/65536)
        while (c.moveToNext()) {
            check(c.number(0) == c.position.toLong() && c.number(2) == epoch)
            check(c.getType(1) == Cursor.FIELD_TYPE_BLOB)
            inspect(c)
            val bytes = c.getBlob(1)
            check(bytes.size == minOf(65536,size-at))
            bytes.copyInto(image,at)
            at += bytes.size
        }
    }
    check(at == size)
    return image
}

// Projection over a validated base. A physically present zero is distinct from
// an absent row. Only an actual 1 -> 0 transition removes the entry.
private class Projection(val copy: SafetyCopy) {
    private val changes = mutableMapOf<Int,MutableMap<String,HabitEntryEntity?>>()
    private var size = copy.entries.size

    private fun find(cell: Cell): HabitEntryEntity? {
        val touched = changes[cell.habit]
        if (touched != null && touched.containsKey(cell.date)) return touched[cell.date]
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
        changes.getOrPut(cell.habit) { mutableMapOf() }[cell.date] = if (change.after == 0) null
            else HabitEntryEntity(cell.habit,cell.date,change.after,change.time)
    }

    fun image(revision: Long, paid: Boolean): ByteArray {
        val entries = ArrayList<HabitEntryEntity>(size)
        for (e in copy.entries) if (changes[e.habitId]?.containsKey(e.dateKey) != true) entries.add(e)
        for (days in changes.values) days.values.filterNotNullTo(entries)
        check(entries.size == size)
        entries.sortWith(compareBy({ it.habitId },{ it.dateKey }))
        return SafetyCodec.encode(SafetyCopy(copy.settings.copy(revision=revision),copy.sequence,
            copy.habits,entries),paid)
    }
}

internal class Generation private constructor(
    val id: WorkingIdentity, private val base: ByteArray, private val paid: Boolean,
    private val baseRevision: Long, private val tail: String, private val log: List<Change>,
    private val decoded: SafetyCopy?, private val completed: Long = 0L,
    val sealedParts: Long = 0L, private val editorPrior: String? = null
) {
    private constructor(id: WorkingIdentity, bytes: ByteArray, paid: Boolean, copy: SafetyCopy) :
        this(id,bytes,paid,copy.settings.revision,stamp(id,copy.settings.revision,hash(bytes)),emptyList(),copy)
    constructor(id: WorkingIdentity, bytes: ByteArray, paid: Boolean) :
        this(id,bytes,paid,SafetyCodec.decode(bytes,paid))

    val revision get() = baseRevision + log.size
    val changeCount get() = completed + log.size
    private val checkpoint by lazy {
        if (log.size == SEGMENT) projection.image(revision,paid) else null
    }
    val key by lazy { checkpoint?.let { sealStamp(id,revision,tail,it) } ?: tail }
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
        check(log.size < SEGMENT && revision < Long.MAX_VALUE-1) { "Revision capacity exhausted" }
        val change = Change(revision+1,key,cell,count,after,System.currentTimeMillis())
        return Generation(id,base,paid,baseRevision,change.key(id),log+change,decoded,completed,sealedParts).also {
            it.projection // enforce capacity and replay legality before any SQL
        }
    }

    // Infrequent non-bead commands create immutable logical checkpoints at the
    // next revision. No new activation epoch and no change to the undo target.
    fun edited(image: ByteArray, currentAccess: Boolean): Generation {
        check(paid == currentAccess)
        val copy = SafetyCodec.decode(image,paid)
        check(copy.settings.revision == revision+1)
        return Generation(id,image,paid,revision+1,editStamp(id,revision+1,key,hash(image)),
            emptyList(),copy,editorPrior=key)
    }

    fun append(db: SQLiteDatabase, expected: Generation, currentAccess: Boolean) {
        if (editorPrior != null) {
            check(paid == currentAccess && id == expected.id && revision == expected.revision+1 &&
                editorPrior == expected.key && log.isEmpty())
            db.execSQL("""CREATE TABLE IF NOT EXISTS editor_parts(
                epoch INTEGER NOT NULL, revision INTEGER NOT NULL, prior TEXT NOT NULL,
                stamp TEXT NOT NULL, n INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY(epoch,revision,n))""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS live_editor BEFORE INSERT ON editor_parts
                WHEN NOT EXISTS(SELECT 1 FROM head WHERE epoch=NEW.epoch AND stamp=NEW.prior)
                BEGIN SELECT RAISE(ABORT,'stale editor'); END""")
            for (op in listOf("UPDATE","DELETE")) {
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS protect_editor_$op BEFORE $op ON editor_parts
                    BEGIN SELECT RAISE(ABORT,'protected'); END""")
            }
            for (offset in base.indices step 65536) {
                val part = base.copyOfRange(offset,minOf(offset+65536,base.size))
                db.execSQL("INSERT INTO editor_parts VALUES(?,?,?,?,?,?)",
                    arrayOf<Any>(id.epoch,revision,editorPrior,key,offset/65536,part))
            }
            return
        }
        val c = log.last()
        check(paid == currentAccess && expected.id == id && expected.key == c.prior &&
            expected.revision+1 == c.revision && revision == c.revision)
        db.execSQL("INSERT INTO bead_changes VALUES(?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any>(id.epoch,id.generation.toString(),c.revision,c.prior,c.cell.habit,c.cell.date,
                c.was,c.after,c.time,tail))
        checkpoint?.let { image ->
            for (n in image.indices step 65536) {
                val part = image.copyOfRange(n, minOf(n+65536,image.size))
                db.execSQL("INSERT INTO segment_parts VALUES(?,?,?,?,?,?)",
                    arrayOf<Any>(id.epoch,revision,tail,key,n/65536,part))
            }
        }
    }

    // Limit live replay memory to one segment. Never discard a committed row.
    // A cached seal can skip semantic replay only after the full prefix has
    // rehashed to its exact stamp under the same identity and access.
    class Verifier {
        private class Proof(val id: WorkingIdentity, val digest: String, val paid: Boolean,
                            val original: Long, val anchor: Long, val anchorKey: String, val tail: String,
                            val prefix: ByteArray)
        private val proofs = linkedMapOf<Pair<Long,Long>,Proof>()
        private var active: Pair<Proof,SafetyCopy>? = null

        // Recompute an exact typed fingerprint, never compare against a digest
        // supplied by SQLite. Fixed 256-row batches keep CursorWindow bounded.
        // Hex encodes text including delimiters, embedded NULs and non-ASCII bytes.
        // This is only a lease-local shortcut for a previously replayed prefix.
        private fun fingerprint(db: SQLiteDatabase, epoch: Long, start: Long, end: Long): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            var from = start
            while (from < end) {
                val to = from + 256
                check(to <= end)
                db.rawQuery("""SELECT count(*),CAST(group_concat(line,';') AS BLOB) FROM (
                    SELECT CASE WHEN typeof(epoch)='integer' AND typeof(uuid)='text'
                    AND typeof(revision)='integer' AND typeof(prior)='text'
                    AND typeof(habit)='integer' AND typeof(day)='text' AND typeof(was)='integer'
                    AND typeof(afterCount)='integer' AND typeof(changedAt)='integer'
                    AND typeof(stamp)='text' THEN
                    epoch||','||hex(uuid)||','||revision||','||hex(prior)||','||habit||','||
                    hex(day)||','||was||','||afterCount||','||changedAt||','||hex(stamp)
                    ELSE '!' END AS line FROM bead_changes
                    WHERE epoch=? AND revision>? AND revision<=? ORDER BY revision)""",
                    arrayOf(epoch.toString(),from.toString(),to.toString())).use { rows ->
                    check(rows.moveToFirst() && rows.getInt(0) == 256)
                    digest.update(rows.getBlob(1))
                    digest.update(0.toByte())
                }
                from = to
            }
            return digest.digest()
        }

        private fun loadSeal(db: SQLiteDatabase, id: WorkingIdentity, revision: Long, prior: String): Pair<ByteArray,String> {
            var key: String? = null
            val image = db.readParts(id.epoch,revision) { c ->
                check(c.number(3) == revision && c.text(4) == prior)
                if (key == null) key = c.text(5)
                check(c.text(5) == key)
            }
            val stamp = sealStamp(id,revision,prior,image)
            check(key == stamp)
            return image to stamp
        }

        fun read(db: SQLiteDatabase, id: WorkingIdentity, bytes: ByteArray, paid: Boolean,
                 baseKey: String, current: Boolean, start: Long = 0L,
                 previous: String? = null, until: Long = Long.MAX_VALUE): Generation {
            check(id.epoch in 1L..32L)
            val digest = hash(bytes)
            val slot = id.epoch to start
            val prior = proofs[slot]?.takeIf { it.id == id && it.digest == digest && it.paid == paid }
            var copy = if (prior == null) SafetyCodec.decode(bytes,paid) else null
            val original = copy?.settings?.revision ?: checkNotNull(prior).original
            if (prior != null && prior.anchor > original) {
                check(prior.anchor < until)
                check(prior.prefix.contentEquals(fingerprint(db,id.epoch,original,prior.anchor)))
            }
            var revision = original
            var anchorKey = if (previous == null) stamp(id,revision,digest) else {
                check(revision == start)
                editStamp(id,revision,previous,digest)
            }
            check(anchorKey == baseKey)
            var image = bytes
            var parts = 0L
            while (true) {
                if (prior != null && revision == prior.anchor) {
                    check(anchorKey == prior.anchorKey)
                    copy = active?.takeIf { it.first === prior }?.second
                }
                val knownSeal = prior != null && revision < prior.anchor
                var tail = anchorKey
                if (knownSeal) {
                    val last = revision + SEGMENT
                    db.rawQuery("SELECT prior FROM bead_changes WHERE epoch=? AND revision=?",
                        arrayOf(id.epoch.toString(),(revision+1).toString())).use { first ->
                        check(first.moveToFirst() && first.text(0) == anchorKey)
                    }
                    val link = db.rawQuery("SELECT stamp FROM bead_changes WHERE epoch=? AND revision=?",
                        arrayOf(id.epoch.toString(),last.toString())).use { c ->
                        check(c.count == 1 && c.moveToFirst())
                        c.text(0)
                    }
                    val batch = loadSeal(db,id,last,link)
                    image = batch.first
                    anchorKey = batch.second
                    revision = last
                    parts += (image.size+65535)/65536
                    continue
                }
                val log = mutableListOf<Change>()
                var count = 0
                db.rawQuery("""SELECT uuid,revision,prior,habit,day,was,afterCount,changedAt,stamp,epoch
                    FROM bead_changes WHERE epoch=? AND revision>? AND revision<? ORDER BY revision LIMIT $SEGMENT""",
                    arrayOf(id.epoch.toString(),revision.toString(),until.toString())).use { c ->
                    while (c.moveToNext()) {
                        count++
                        check(c.number(9) == id.epoch && c.text(0) == id.generation.toString())
                        check(revision < Long.MAX_VALUE-count && c.number(1) == revision+count)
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
                if (count == SEGMENT) {
                    val (next, verifiedStamp) = loadSeal(db,id,revision+SEGMENT,tail)
                    run {
                        val state = Projection(copy ?: SafetyCodec.decode(image,paid))
                        log.forEach(state::apply)
                        check(state.image(revision+SEGMENT,paid).contentEquals(next))
                        copy = SafetyCodec.decode(next,paid)
                    }
                    revision += SEGMENT
                    anchorKey = verifiedStamp
                    image = next
                    parts += (image.size+65535)/65536
                    continue
                }
                if (current && copy == null) copy = SafetyCodec.decode(image,paid)
                val result = Generation(id,image,paid,revision,tail,log,copy,revision-original,parts)
                if (log.isNotEmpty() && prior?.tail != tail) result.projection
                val prefix = if (prior != null && revision == prior.anchor) prior.prefix
                    else fingerprint(db,id.epoch,original,revision)
                val verified = Proof(id,digest,paid,original,revision,anchorKey,tail,prefix)
                proofs[slot] = verified
                if (proofs.size > 64) proofs.remove(proofs.keys.first())
                if (current) active = verified to checkNotNull(copy)
                return result
            }
        }
    }
}
