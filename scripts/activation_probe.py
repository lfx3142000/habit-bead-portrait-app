"""Only patch an ephemeral git archive. The checkout and ordinary APK stay clean."""
from pathlib import Path
import os
import sys

root = Path(os.environ["RUNNER_TEMP"]) / ("adoption-probe" if sys.argv[2:] == ["combined"] else "activation-probe")
assert root == Path(sys.argv[1]) and root.resolve() != Path.cwd()
base = root / "app/src/main/java/com/habitbeads/app/data/candidate"
(base / "ActivationBarrier.kt").write_text("""
package com.habitbeads.app.data.candidate

internal fun barrier(context: android.content.Context, phase: String) {
    val root = context.noBackupFilesDir
    val arm = java.io.File(root,"arm")
    if (!arm.isFile || !root.name.startsWith("activation-")) return
    val point = arm.readText()
    if (point != phase) return
    java.io.File(context.filesDir,"proof-" + root.name.removePrefix("activation-"))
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


patch("RecoveryOwner.kt", [
    ('return Confirmation(target.id,portable == null,current,incoming)', 'barrier(context,"stage")\n        return Confirmation(target.id,portable == null,current,incoming)')
])
patch("ActivationLedger.kt", [
    ('next.append(db,expected,paid)', '''next.append(db,expected,paid)
                    barrier(context,if (next.changeCount == 0L) "metadata_row" else "edit_row")'''),
    ('check(selected(paid).current.key == next.key)', '''check(selected(paid).current.key == next.key)
        if (expected?.id == next.id) barrier(context,if (next.changeCount == 0L) "metadata_verified" else "edit_verified")'''),
    ('db.setTransactionSuccessful()', '''val action = when {
                    next.id.epoch == 3L -> "undo"
                    expected?.id == next.id -> if (next.changeCount == 0L) "metadata" else "edit"
                    else -> "switch"
                }
                barrier(context, action + "_tx")
                db.setTransactionSuccessful()'''),
    ('sync(folder)\n        check(selected', '''val action = when {
            next.id.epoch == 3L -> "undo"
            expected?.id == next.id -> if (next.changeCount == 0L) "metadata" else "edit"
            else -> "switch"
        }
        barrier(context, action + "_done")
        sync(folder)
        check(selected''')
])
