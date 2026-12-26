"""Only patch an ephemeral git archive. The checkout and ordinary APK stay clean."""
from pathlib import Path
import os
import sys

root = Path(os.environ["RUNNER_TEMP"]) / "catalog-probe"
assert root == Path(sys.argv[1]) and root.resolve() != Path.cwd()
base = root / "app/src/main/java/com/habitbeads/app/backup"
(base / "CatalogBarrier.kt").write_text("""
package com.habitbeads.app.backup

internal fun barrier(context: android.content.Context, phase: String) {
    val root = context.noBackupFilesDir
    val arm = java.io.File(root,"arm")
    if (!arm.isFile || !root.name.startsWith("repository-")) return
    val point = arm.readText()
    if (phase == "presync" && point == "full")
        throw android.system.ErrnoException("injected sync",android.system.OsConstants.ENOSPC)
    if (point != phase) return
    java.io.File(context.filesDir,"proof-" + root.name.removePrefix("repository-"))
        .writeText("$phase ${android.os.Process.myPid()}")
    Thread.sleep(90000)
    error("host did not stop")
}
""")


def patch(name, pairs):
    path = base / name
    text = path.read_text()
    for old,new in pairs:
        assert text.count(old) == 1, old
        text = text.replace(old,new)
    path.write_text(text)


patch("SafetyVerification.kt", [
    ('try { Os.fsync(fd) }', 'try { barrier(context,"presync"); Os.fsync(fd); barrier(context,"synced") }')
])
patch("RecoveryCatalog.kt", [
    ('check(folder.mkdir())','check(folder.mkdir()); barrier(context,"directory")'),
    ('db.version = 1','db.version = 1; barrier(context,"schema")'),
    ('open(expected == null).use', 'barrier(context,"verified")\n        open(expected == null).use'),
    ('db.setTransactionSuccessful()', 'barrier(context,"inserted")\n                db.setTransactionSuccessful()'),
    ('} finally { db.endTransaction() }','} finally { db.endTransaction() }\n            barrier(context,"committed")'),
    ('check(latest() == next)','barrier(context,"readback")\n        check(latest() == next)\n        barrier(context,"returned")')
])
