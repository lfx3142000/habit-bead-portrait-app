package com.habitbeads.app.backup

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.CodingErrorAction

internal data class BackupV1(
    val exportedAt: String,
    val habits: List<BackupHabit>,
    val entries: List<BackupEntry>,
    val preferences: BackupPreferences
)

internal data class BackupHabit(
    val ref: Int,
    val name: String,
    val subtitle: String,
    val colorArgb: String,
    val target: Int,
    val weeklyGoal: Int?
)

internal data class BackupEntry(val habitRef: Int, val date: String, val count: Int)
internal data class BackupPreferences(val theme: String, val showBeadNumbers: Boolean)

internal object BackupCodec {
    private const val FORMAT = "com.habitbeads.portrait.backup"
    const val MAX_BYTES = 8 * 1024 * 1024
    const val MAX_HABITS = 100
    const val MAX_ENTRIES = 100_000
    private val timestamp = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]Z")
    private val color = Regex("#[0-9A-Fa-f]{8}")
    private val themes = setOf("Warm", "Ocean", "Forest", "Grape")

    // Probe at most one byte past the limit, even for unknown-length streams.
    private class Limited(source: InputStream) : FilterInputStream(source) {
        private var remaining = MAX_BYTES
        override fun read(): Int = super.read().also {
            if (it != -1) require(--remaining >= 0)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, minOf(length, remaining + 1)).also {
                if (it > 0) remaining -= it
                require(remaining >= 0)
            }
    }

    // The caller owns the stream. No recursive traversal or skipping unknown values:
    // the deepest legal path is root -> array -> record -> scalar.
    fun decode(source: InputStream): BackupV1 {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader = JsonReader(InputStreamReader(Limited(source), decoder))
        reader.strictness = Strictness.STRICT
        return try {
            reader.document()
        } catch (e: IOException) {
            throw IllegalArgumentException("Unreadable backup", e)
        } catch (e: IllegalStateException) {
            throw IllegalArgumentException("Invalid backup structure", e)
        }
    }

    private fun JsonReader.fields(expected: Set<String>, consume: (String) -> Unit) {
        beginObject()
        val missing = expected.toMutableSet()
        while (hasNext()) {
            val key = nextName()
            require(missing.remove(key))
            consume(key)
        }
        endObject()
        require(missing.isEmpty())
    }

    private fun <T> JsonReader.rows(max: Int, read: () -> T): List<T> {
        beginArray()
        val result = ArrayList<T>()
        while (hasNext()) {
            require(result.size < max)
            result.add(read())
        }
        endArray()
        return result
    }

    private fun JsonReader.string(): String {
        require(peek() == JsonToken.STRING)
        return nextString()
    }

    private fun JsonReader.integer(): Int {
        require(peek() == JsonToken.NUMBER)
        return nextString().toInt()
    }

    private val rootKeys = setOf("format", "version", "exportedAt", "habits", "entries", "preferences")
    private val habitKeys = setOf("ref", "name", "subtitle", "colorArgb", "target", "weeklyGoal")
    private val entryKeys = setOf("habitRef", "date", "count")

    private fun JsonReader.document(): BackupV1 {
        var time = ""
        var habits = emptyList<BackupHabit>()
        var entries = emptyList<BackupEntry>()
        var theme = ""
        var numbers = false
        fields(rootKeys) { key ->
            when (key) {
                "format" -> require(string() == FORMAT)
                "version" -> require(integer() == 1)
                "exportedAt" -> time = string()
                "habits" -> habits = rows(MAX_HABITS) { habit() }
                "entries" -> entries = rows(MAX_ENTRIES) { entry() }
                "preferences" -> fields(setOf("theme", "showBeadNumbers")) {
                    if (it == "theme") theme = string() else numbers = nextBoolean()
                }
            }
        }
        require(peek() == JsonToken.END_DOCUMENT)
        return BackupV1(time, habits, entries, BackupPreferences(theme, numbers)).also(::validate)
    }

    private fun JsonReader.habit(): BackupHabit {
        var ref = 0
        var name = ""
        var subtitle = ""
        var argb = ""
        var target = 0
        var goal: Int? = null
        fields(habitKeys) {
            when (it) {
                "ref" -> ref = integer()
                "name" -> name = string()
                "subtitle" -> subtitle = string()
                "colorArgb" -> argb = string()
                "target" -> target = integer()
                "weeklyGoal" -> if (peek() == JsonToken.NULL) nextNull() else goal = integer()
            }
        }
        return BackupHabit(ref, name, subtitle, argb, target, goal)
    }

    private fun JsonReader.entry(): BackupEntry {
        var ref = 0
        var date = ""
        var count = 0
        fields(entryKeys) {
            when (it) {
                "habitRef" -> ref = integer()
                "date" -> date = string()
                "count" -> count = integer()
            }
        }
        return BackupEntry(ref, date, count)
    }

    // Gregorian civil dates, including pre-1582 dates, without a time-zone conversion.
    internal fun checkDate(value: String) {
        require(value.length == 10 && value[4] == '-' && value[7] == '-')
        fun digit(i: Int): Int {
            val c = value[i]
            require(c in '0'..'9')
            return c - '0'
        }
        val year = digit(0)*1000 + digit(1)*100 + digit(2)*10 + digit(3)
        val month = digit(5)*10 + digit(6)
        val day = digit(8)*10 + digit(9)
        require(year > 0 && month in 1..12)
        val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        val last = when (month) {
            2 -> if (leap) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
        require(day in 1..last)
    }

    private fun validate(data: BackupV1) {
        require(data.habits.size <= MAX_HABITS && data.entries.size <= MAX_ENTRIES)
        require(timestamp.matches(data.exportedAt))
        checkDate(data.exportedAt.take(10))
        require(data.preferences.theme in themes)
        val refs = mutableSetOf<Int>()
        for (h in data.habits) {
            require(h.ref > 0 && refs.add(h.ref))
            require(h.name.isNotBlank() && h.name.length <= 60 && h.subtitle.length <= 70)
            for (text in listOf(h.name, h.subtitle)) {
                require(text.none { it.isISOControl() } && Charsets.UTF_8.newEncoder().canEncode(text))
            }
            require(color.matches(h.colorArgb) && h.target == 1)
            require(h.weeklyGoal == null || h.weeklyGoal in 1..7)
        }
        val seen = mutableSetOf<Pair<Int, String>>()
        for (e in data.entries) {
            require(e.habitRef in refs && e.count in 1..9)
            checkDate(e.date)
            require(seen.add(e.habitRef to e.date))
        }
    }

    fun encode(data: BackupV1): ByteArray {
        validate(data)
        val output = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, off: Int, len: Int) {
                require(len <= MAX_BYTES - size())
                super.write(bytes, off, len)
            }
            override fun write(b: Int) {
                require(size() < MAX_BYTES)
                super.write(b)
            }
        }
        val refs = data.habits.mapIndexed { index, h -> h.ref to index + 1 }.toMap()
        JsonWriter(OutputStreamWriter(output, Charsets.UTF_8)).use { w ->
            w.beginObject()
            w.name("format").value(FORMAT)
            w.name("version").value(1L)
            w.name("exportedAt").value(data.exportedAt)
            w.name("habits").beginArray()
            for (h in data.habits) {
                w.beginObject()
                w.name("ref").value(refs.getValue(h.ref).toLong())
                w.name("name").value(h.name)
                w.name("subtitle").value(h.subtitle)
                w.name("colorArgb").value(h.colorArgb)
                w.name("target").value(h.target.toLong())
                w.name("weeklyGoal")
                if (h.weeklyGoal == null) w.nullValue() else w.value(h.weeklyGoal.toLong())
                w.endObject()
            }
            w.endArray()
            w.name("entries").beginArray()
            for (e in data.entries.sortedWith(compareBy({ refs.getValue(it.habitRef) }, { it.date }))) {
                w.beginObject()
                w.name("habitRef").value(refs.getValue(e.habitRef).toLong())
                w.name("date").value(e.date)
                w.name("count").value(e.count.toLong())
                w.endObject()
            }
            w.endArray()
            w.name("preferences").beginObject()
            w.name("theme").value(data.preferences.theme)
            w.name("showBeadNumbers").value(data.preferences.showBeadNumbers)
            w.endObject()
            w.endObject()
        }
        return output.toByteArray()
    }
}
