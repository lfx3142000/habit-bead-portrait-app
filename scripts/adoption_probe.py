"""Only patch an ephemeral git archive. The checkout and ordinary APK stay clean."""
from pathlib import Path
import os
import sys

root = Path(os.environ["RUNNER_TEMP"]) / "adoption-probe"
assert root == Path(sys.argv[1]) and root.resolve() != Path.cwd()
base = root / "app/src/main/java/com/habitbeads/app/data/candidate"
(base / "AdoptionBarrier.kt").write_text("""
package com.habitbeads.app.data.candidate

internal fun adoptionBarrier(context: android.content.Context, phase: String) {
    val root = context.noBackupFilesDir
    val arm = java.io.File(root,"arm")
    if (!arm.isFile || !root.name.startsWith("adoption-")) return
    val point = arm.readText()
    if (point != phase) return
    java.io.File(context.filesDir,"proof-" + root.name.removePrefix("adoption-"))
        .writeText("$phase ${android.os.Process.myPid()}")
    Thread.sleep(90000)
    error("host did not stop")
}

// Set a connection-local ceiling on this disposable database only. The edit
// case forces growth after the normal update, still inside its transaction.
internal fun <T> capped(context: android.content.Context, db: android.database.sqlite.SQLiteDatabase,
                        block: (Boolean) -> T): T {
    val root = context.noBackupFilesDir
    val arm = java.io.File(root,"arm")
    if (!root.name.startsWith("adoption-") || !arm.isFile) return block(false)
    val mode = arm.readText()
    if (!mode.startsWith("full_")) return block(false)
    check(db.inTransaction())
    check(java.io.File(db.path).canonicalFile == java.io.File(root,"activation-v1/selection.db").canonicalFile)
    val pages = android.database.DatabaseUtils.longForQuery(db,"PRAGMA page_count",null)
    val page = android.database.DatabaseUtils.longForQuery(db,"PRAGMA page_size",null)
    val max = android.database.DatabaseUtils.longForQuery(db,"PRAGMA max_page_count=" + (pages+1), null)
    val limit = max*page
    check(max == pages+1 && limit < 8000000) { "cap failed pages=$pages max=$max size=$page" }
    try {
        return block(mode == "full_edit")
    } catch (full: android.database.sqlite.SQLiteFullException) {
        java.io.File(root,"test-full").writeText("SQLITE_FULL maxBytes=$limit pageBytes=$page")
        throw full
    }
}
""")


def patch(name, pairs):
    path = base / name
    text = path.read_text()
    for old,new in pairs:
        assert text.count(old) == 1, old
        text = text.replace(old,new)
    path.write_text(text)


patch("ActivationLedger.kt", [
    ('next.append(db,expected,paid)', '''adoptionBarrier(context,"segment_before")
                    next.append(db,expected,paid)
                    adoptionBarrier(context,"segment_sealed")'''),
    ('check(!folder.exists() && marker.createNewFile())', '''adoptionBarrier(context,"before")
            check(!folder.exists() && marker.createNewFile())'''),
    ('check(folder.mkdir())\n                sync(root)', '''adoptionBarrier(context,"marker")
            check(folder.mkdir())
            sync(root)
            adoptionBarrier(context,"directory")'''),
    ('db.version = 3\n                sync(folder)', '''db.version = 3
                sync(folder)
                adoptionBarrier(context,"schema")'''),
    ('if (expected == null) check(next.id == lease.binding.identity)', '''capped(context,db) { forceGrowth ->
                if (expected == null) check(next.id == lease.binding.identity)'''),
    ('arrayOf<Any>(epoch, offset / 65536, part))', '''arrayOf<Any>(epoch, offset / 65536, part))
                    if (offset == 0) adoptionBarrier(context,"first_part")'''),
    ('db.setTransactionSuccessful()', '''adoptionBarrier(context,"segment_tx")
                adoptionBarrier(context,"transaction")
                if (forceGrowth) {
                    db.execSQL("CREATE TABLE expansion(b BLOB)")
                    db.execSQL("INSERT INTO expansion VALUES(zeroblob(1048576))")
                }
                db.setTransactionSuccessful()
                }'''),
    ('sync(folder)\n        check(selected(paid).current.key == next.key)', '''adoptionBarrier(context,"segment_done")
        adoptionBarrier(context,"committed")
        sync(folder)
        check(selected(paid).current.key == next.key)
        adoptionBarrier(context,"readback")
        adoptionBarrier(context,"segment_verified")''')
])
patch("RecoveryOwner.kt", [
    ('RecoveryOwner(context, lease, ledger, selected.current)', '''adoptionBarrier(context,"first_open")
                    RecoveryOwner(context, lease, ledger, selected.current)''')
])
