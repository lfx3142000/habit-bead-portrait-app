package com.habitbeads.app.backup

import com.habitbeads.app.data.HabitEntryEntity
import com.habitbeads.app.data.candidate.CandidateHabit
import com.habitbeads.app.data.candidate.TrackerSettings
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

// No generated toString containing private rows. Access comes from the caller, never the file.
internal class SafetyCopy(
    val settings: TrackerSettings,
    val sequence: Int?,
    val habits: List<CandidateHabit>,
    val entries: List<HabitEntryEntity>
)

internal class RecoveryAccessRequired : IllegalArgumentException(
    "Access is required for retained habits. Your trackers remain on this device. Check access and try again."
)

internal object SafetyCodec {
    private const val MAGIC = 0x48425346 // HBSF
    private const val VERSION = 1
    private const val SCHEMA = 2

    private fun valid(copy: SafetyCopy, premium: Boolean) {
        val s = copy.settings
        require(s.id == 1 && s.initialized && s.legacyImported && s.revision in 1 until Long.MAX_VALUE)
        require(s.theme in setOf("Warm", "Forest", "Ocean", "Grape"))
        require(copy.habits.size <= BackupCodec.MAX_HABITS && copy.entries.size <= BackupCodec.MAX_ENTRIES)
        val ids = mutableSetOf<Int>()
        var last = 0
        for (h in copy.habits) {
            require(h.id > last && ids.add(h.id))
            last = h.id
            require(h.name.isNotBlank() && h.name.length <= 60 && h.subtitle.length <= 70)
            for (v in listOf(h.name, h.subtitle)) {
                require(v.none { it.isISOControl() } && Charsets.UTF_8.newEncoder().canEncode(v))
            }
            require(h.target == 1 && h.displayOrder >= 0 && h.createdAt >= 0 && h.updatedAt >= 0)
            require(h.weeklyGoal == null || h.weeklyGoal in 1..7)
        }
        require(if (copy.sequence == null) last == 0 else copy.sequence in last until Int.MAX_VALUE)
        var prior = 0
        var day = ""
        for (e in copy.entries) {
            require(e.habitId in ids && e.count in 0..9 && e.updatedAt >= 0)
            BackupCodec.checkDate(e.dateKey)
            require(e.habitId > prior || (e.habitId == prior && e.dateKey > day))
            prior = e.habitId
            day = e.dateKey
        }
        if (!premium && (copy.habits.count { !it.isArchived } > 5 ||
            copy.habits.any { it.colorArgb !in standardColors })) throw RecoveryAccessRequired()
    }

    private fun DataOutputStream.text(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeShort(bytes.size)
        write(bytes)
    }

    internal fun strictText(bytes: ByteArray): String {
        require(bytes.size <= 280)
        if (bytes.size == 10 && bytes.all { it >= 0 }) return String(bytes,Charsets.US_ASCII)
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun DataInputStream.text(): String {
        val size = readUnsignedShort()
        require(size <= 280)
        return strictText(ByteArray(size).also { readFully(it) })
    }

    private fun DataInputStream.flag(): Boolean = readUnsignedByte().also { require(it <= 1) } == 1

    fun encode(copy: SafetyCopy, premium: Boolean): ByteArray {
        valid(copy, premium)
        // Fixed-width numbers, bounded strings and row caps bound the payload below 4 MiB.
        val buffer = ByteArrayOutputStream(256 + copy.habits.size*160 + copy.entries.size*28)
        with(DataOutputStream(buffer)) {
            writeInt(MAGIC)
            writeInt(VERSION)
            writeInt(SCHEMA)
            writeInt(copy.sequence ?: -1)
            val s = copy.settings
            writeInt(s.id)
            text(s.theme)
            writeBoolean(s.showBeadNumbers)
            writeBoolean(s.initialized)
            writeBoolean(s.legacyImported)
            writeLong(s.revision)
            writeInt(copy.habits.size)
            for (h in copy.habits) {
                writeInt(h.id)
                text(h.name)
                text(h.subtitle)
                writeInt(h.colorArgb)
                writeInt(h.target)
                writeInt(h.displayOrder)
                writeBoolean(h.isArchived)
                writeLong(h.createdAt)
                writeLong(h.updatedAt)
                writeInt(h.weeklyGoal ?: 0)
            }
            writeInt(copy.entries.size)
            for (e in copy.entries) {
                writeInt(e.habitId)
                text(e.dateKey)
                writeInt(e.count)
                writeLong(e.updatedAt)
            }
        }
        require(buffer.size() <= BackupCodec.MAX_BYTES - 32)
        return buffer.toByteArray().let { it + MessageDigest.getInstance("SHA-256").digest(it) }
    }

    fun decode(bytes: ByteArray, premium: Boolean): SafetyCopy {
        require(bytes.size in 44..BackupCodec.MAX_BYTES)
        val length = bytes.size - 32
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes, 0, length)
        require(digest.digest().contentEquals(bytes.copyOfRange(length, bytes.size)))
        return with(DataInputStream(ByteArrayInputStream(bytes, 0, length))) {
            require(readInt() == MAGIC && readInt() == VERSION && readInt() == SCHEMA)
            val seq = readInt().takeUnless { it == -1 }
            val settings = TrackerSettings(readInt(), text(), flag(), flag(), flag(), readLong())
            val rows = List(readInt().also { require(it in 0..BackupCodec.MAX_HABITS) }) {
                CandidateHabit(readInt(), text(), text(), readInt(), readInt(), readInt(), flag(),
                    readLong(), readLong(), readInt().takeUnless { it == 0 })
            }
            val entries = List(readInt().also { require(it in 0..BackupCodec.MAX_ENTRIES) }) {
                HabitEntryEntity(readInt(), text(), readInt(), readLong())
            }
            require(read() == -1)
            SafetyCopy(settings, seq, rows, entries).also { valid(it, premium) }
        }
    }
}
