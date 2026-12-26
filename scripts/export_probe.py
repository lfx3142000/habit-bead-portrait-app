"""Modify the runner's disposable checkout only."""
import os
import sys
from pathlib import Path

root = Path(os.environ["RUNNER_TEMP"]) / "probe"
assert root == Path(sys.argv[1]) and root.resolve() != Path.cwd()
src = root / "app/src/main"
folder = src / "java/com/habitbeads/app"
manifest = src / "AndroidManifest.xml"
manifest.write_text(manifest.read_text().replace("</application>", """
<provider android:name=".FaultProvider" android:authorities="com.habitbeads.portrait.fault" android:exported="false"/>
</application>"""))
(folder / "FaultProvider.kt").write_text("""
package com.habitbeads.app
import android.content.*
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File

private val dir get() = File("/data/data/com.habitbeads.portrait/files")
private val mode get() = File(dir,"mode").readText()
fun pauseAt(stage: String) {
    if (mode != stage) return
    File(dir,"paused").writeText(stage)
    repeat(900) {
        if (mode != stage) return
        Thread.sleep(100)
    }
    error("timeout")
}
class FaultProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/json"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun insert(uri: Uri, v: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
    override fun openFile(uri: Uri, access: String): ParcelFileDescriptor {
        val file = File(dir,"fault.json")
        if (access == "r") {
            if (mode == "deny") throw SecurityException()
            file.writeText("{")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(access))
    }
}
""")
file = folder / "BackupAction.kt"
code = file.read_text().replace("it.write(bytes)", "it.write(bytes,0,8); it.flush(); pauseAt(\"write\"); it.write(bytes,8,bytes.size-8)").replace("BackupCodec.decode(it)", "pauseAt(\"verify\"); BackupCodec.decode(it)")
code = code.replace("verifiedCopy(bytes, {", """val dest = if (java.io.File("/data/data/com.habitbeads.portrait/files/mode").readText() in listOf("deny","short"))
                        Uri.parse("content://com.habitbeads.portrait.fault/output") else uri
                    verifiedCopy(bytes, {""").replace("openOutputStream(uri,", "openOutputStream(dest,").replace("openInputStream(uri)", "openInputStream(dest)")
file.write_text(code)
