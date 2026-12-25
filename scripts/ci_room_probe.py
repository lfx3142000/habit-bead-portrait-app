"""Instrument ONLY the disposable runner copy, never a normal app build."""
import os
from pathlib import Path
import sys
import zipfile

root = Path(os.environ["RUNNER_TEMP"]) / "pause-copy"
marker = "ROOM_DEATH_BARRIER"
if len(sys.argv) == 3:
    for filename, expected in zip(sys.argv[1:], (False, True)):
        with zipfile.ZipFile(filename) as apk:
            present = any(marker.encode() in apk.read(n) for n in apk.namelist() if n.endswith(".dex"))
            print("Barrier in DEX", filename, present)
            assert expected == present
    sys.exit()

assert os.environ.get("GITHUB_ACTIONS") == "true"
assert root.is_dir() and not (root / ".git").exists()
source = root / "app/src/main/java/com/habitbeads/app/data/candidate/CandidateDatabase.kt"
code = source.read_text()


def patch(anchor, addition):
    global code
    assert code.count(anchor) == 1, anchor
    code = code.replace(anchor, anchor + addition)


patch("        seedSettings(db, true)", '\n        deathBarrier(db, "migration")')
patch("internal val freshV2 = object : RoomDatabase.Callback() {",
      '\n    override fun onOpen(db: SupportSQLiteDatabase) = deathBarrier(db, "gap")')
patch("    check(dao.finishImport(theme, numbers) == 1)",
      '\n    deathBarrier(openHelper.writableDatabase, "import")')

source.write_text(code + r'''
private fun deathBarrier(db: SupportSQLiteDatabase, phase: String) {
    val dir = checkNotNull(java.io.File(checkNotNull(db.path)).parentFile)
    if (!java.io.File(dir, "arm-$phase").exists()) return
    val tx = db.inTransaction()
    check(tx == (phase != "gap"))
    val state = db.query("SELECT initialized, legacyImported, revision FROM tracker_settings WHERE id=1").use {
        check(it.moveToFirst())
        listOf(it.getInt(0), it.getInt(1), it.getLong(2)).joinToString(",")
    }
    val goals = db.query("SELECT COUNT(*) FROM habits WHERE weeklyGoal IS NOT NULL").use {
        check(it.moveToFirst())
        it.getInt(0)
    }
    val tmp = java.io.File(dir, "checkpoint.tmp")
    tmp.writeText("ROOM_DEATH_BARRIER $phase $tx $state $goals " + android.os.Process.myPid())
    check(tmp.renameTo(java.io.File(dir, "reached-$phase")))
    android.os.SystemClock.sleep(90000)
    error("Barrier timeout")
}
''')
