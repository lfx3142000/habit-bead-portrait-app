package com.habitbeads.app.backup

import org.junit.Assert.*
import org.junit.Test

class BackupCodecTest {
    private val habit = BackupHabit(1, "Read 📚", "At home", "#FF277DA1", 1, 3)
    private val entry = BackupEntry(1, "2024-02-29", 9)
    private val sample = BackupV1(
        "2026-01-10T12:00:00Z", listOf(habit), listOf(entry), BackupPreferences("Warm", false)
    )
    private val json = BackupCodec.encode(sample).toString(Charsets.UTF_8)
    private fun parse(text: String) = BackupCodec.decode(text.byteInputStream())
    private fun reject(text: String) {
        assertThrows(IllegalArgumentException::class.java) { parse(text) }
    }

    @Test fun roundTripNormalizesRefsAndDatesWithoutChangingInput() {
        val data = sample.copy(
            habits = listOf(habit.copy(ref = 99, weeklyGoal = null), habit.copy(weeklyGoal = 7)),
            entries = listOf(entry, entry.copy(habitRef = 99), BackupEntry(99, "2023-01-01", 2)),
            preferences = BackupPreferences("Grape", true)
        )
        val bytes = BackupCodec.encode(data)
        val actual = BackupCodec.decode(bytes.inputStream())
        assertEquals(listOf(habit.copy(weeklyGoal = null), habit.copy(ref = 2, weeklyGoal = 7)), actual.habits)
        assertEquals(listOf(BackupEntry(1, "2023-01-01", 2), entry, entry.copy(habitRef = 2)), actual.entries)
        assertEquals(data.preferences, actual.preferences)
        assertEquals(99, data.habits.first().ref)
        assertArrayEquals(bytes, BackupCodec.encode(actual))
        assertArrayEquals(bytes, BackupCodec.encode(data.copy(entries = data.entries.reversed())))
        assertFalse(bytes.toString(Charsets.UTF_8).contains("premium"))
    }

    @Test fun intentionalEmptySnapshot() {
        val empty = sample.copy(habits = emptyList(), entries = emptyList())
        assertEquals(empty, BackupCodec.decode(BackupCodec.encode(empty).inputStream()))
        assertEquals(sample, parse(json))
    }

    @Test fun strictWireFormat() {
        for ((from, to) in listOf(
            "portrait.backup" to "other",
            "\"version\":1" to "\"version\":2",
            "\"version\":1" to "\"version\":1,\"version\":1",
            "\"target\":1," to "",
            "\"weeklyGoal\":3" to "\"weeklyGoal\":3,\"premium_unlocked\":true",
            "\"ref\":1" to "\"ref\":1,\"\\u0072ef\":1",
            "\"count\":9" to "\"count\":9,\"count\":9",
            "\"count\":9" to "\"count\":\"9\"",
            "\"count\":9" to "\"count\":9.0",
            "\"count\":9" to "\"count\":9e0",
            "\"count\":9" to "\"count\":[[[9]]]",
            "\"ref\":1" to "\"ref\":2147483648",
            "false" to "\"false\"",
            "false" to "0",
            "false" to "FALSE",
            "Warm" to "Linen",
            "Read 📚" to "\\uD800",
            "Read 📚" to "\\u0001",
            "Read 📚" to " ",
            "Read 📚" to "a".repeat(61),
            "At home" to "b".repeat(71),
            "#FF277DA1" to "#FF277DG1",
            "2024-02-29" to "1900-02-29",
            "2024-02-29" to "2024-04-31",
            "12:00:00Z" to "24:00:00Z",
            "2026-01-10" to "2026-02-29",
            "\"target\":1" to "\"target\":2",
            "\"weeklyGoal\":3" to "\"weeklyGoal\":0",
            "\"weeklyGoal\":3" to "\"weeklyGoal\":8",
            "\"count\":9" to "\"count\":0",
            "\"count\":9" to "\"count\":10",
            "\"habitRef\":1" to "\"habitRef\":2"
        )) {
            assertTrue(from, json.contains(from))
            reject(json.replace(from, to))
        }
        reject(json + "{}")
        reject("/*comment*/" + json)
        reject(json.dropLast(1))
        val bad = json.toByteArray()
        bad[json.indexOf("Read")] = 0xff.toByte()
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(bad.inputStream()) }
    }

    @Test fun rejectAmbiguousRecordsInBothDirections() {
        for (field in listOf("habits", "entries")) {
            val row = json.substringAfter("\"$field\":[").substringBefore("]")
            reject(json.replace(row, "$row,$row"))
        }
        for (data in listOf(
            sample.copy(habits = listOf(habit, habit)),
            sample.copy(entries = listOf(entry, entry)),
            sample.copy(habits = emptyList()),
            sample.copy(habits = listOf(habit.copy(name = "\uD800"))),
            sample.copy(entries = listOf(entry.copy(count = -1)))
        )) assertThrows(IllegalArgumentException::class.java) { BackupCodec.encode(data) }
    }

    @Test fun byteLimitUsesActualUtf8Bytes() {
        val padded = json + " ".repeat(8 * 1024 * 1024 - json.toByteArray().size)
        assertEquals(sample, parse(padded))
        reject(padded + " ")
    }

    @Test fun rowLimitsAndOnePast() {
        val full = sample.copy(
            habits = (1..100).map { habit.copy(ref = it) },
            entries = (0 until 100_000).map {
                BackupEntry(it / 1000 + 1, (1000 + it % 1000).toString() + "-01-01", 1)
            }
        )
        val text = BackupCodec.encode(full).toString(Charsets.UTF_8)
        assertEquals(full, parse(text))
        val extra = BackupEntry(1, "2000-01-01", 1)
        reject(text.replace("\"entries\":[", "\"entries\":[{\"habitRef\":1,\"date\":\"2000-01-01\",\"count\":1},"))
        val row = json.substringAfter("\"habits\":[").substringBefore("]").replace("\"ref\":1", "\"ref\":101")
        reject(text.replace("\"habits\":[", "\"habits\":[$row,"))
        assertThrows(IllegalArgumentException::class.java) {
            BackupCodec.encode(full.copy(habits = full.habits + habit.copy(ref = 101)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupCodec.encode(full.copy(entries = full.entries + extra))
        }
    }
}
