"""Only the fresh API 33 CI emulator. No provider other than local Downloads."""
from portrait_smoke import adb, shell, PACKAGE, find, tap
import json
import re
import sqlite3
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path


def start():
    shell("input","keyevent","KEYCODE_WAKEUP")
    shell("wm","dismiss-keyguard")
    shell("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
          "android.intent.category.LAUNCHER", "-n", PACKAGE + "/com.habitbeads.app.MainActivity")
    try:
        find("Habit Beads")
    except AssertionError:
        print("Foreground", shell("dumpsys","window").split("mCurrentFocus=")[-1].splitlines()[0][:120])
        print("App alive", bool(shell("ps","-A").count(PACKAGE)))
        raise


def options():
    tap(find("Options"))
    tap(find("Export backup"))
    find("Export backup?")


def picker():
    tap(find("Choose location"))
    for _ in range(8):
        time.sleep(1)
        if "dumped" not in shell("uiautomator", "dump", "/sdcard/window.xml").lower():
            continue
        nodes = list(ET.fromstring(adb("exec-out", "cat", "/sdcard/window.xml")).iter("node"))
        if not any("documentsui" in n.get("package", "") for n in nodes):
            continue
        if not any(n.get("text") == "Downloads" for n in nodes):
            continue
        for n in nodes:
            if n.get("text", "").lower() == "save" and n.get("enabled") == "true":
                x, y, r, b = map(int, re.findall(r"\d+", n.get("bounds")))
                return ((x+r)//2, (y+b)//2)
    raise AssertionError("Local Downloads picker unavailable")


def export():
    options()
    tap(picker())
    find("Backup verified")
    tap(find("OK"))
    find("Habit Beads")
    files = shell("ls", "/sdcard/Download").splitlines()
    name, = [n for n in files if re.fullmatch(r"Habit-Beads-\d{4}-\d\d-\d\d.json", n)]
    path = "/sdcard/Download/" + name
    raw = adb("exec-out", "cat", path)
    assert b"premium" not in raw
    shell("mv", path, "/sdcard/Download/checked-"+str(time.time_ns())+".json")
    return json.loads(raw)


def snapshot(empty=False):
    shell("am", "force-stop", PACKAGE)
    with tempfile.TemporaryDirectory() as tmp:
        name = "habit_beads.db"
        for item in shell("run-as", PACKAGE, "ls", "databases").splitlines():
            if item in (name, name+"-wal"):
                Path(tmp, item).write_bytes(adb("exec-out","run-as",PACKAGE,"cat","databases/"+item))
        db = sqlite3.connect(str(Path(tmp,name)))
        result = [db.execute("SELECT * FROM "+t).fetchall()
                  for t in ("habits","habit_entries","tracker_settings")]
        if empty:
            db.execute("pragma journal_mode=DELETE")
            db.execute("UPDATE habits SET isArchived=1")
            db.commit()
        db.close()
        if empty:
            shell("run-as", PACKAGE, "mv", "databases", "synthetic-original")
            shell("run-as", PACKAGE, "mkdir", "databases")
            write("databases/"+name, Path(tmp,name).read_bytes())
    return result


def write(path, data):
    subprocess.run(["adb","-s","emulator-5554","shell","-T","run-as",PACKAGE,"dd","of="+path],
                   input=data, check=True)


assert adb("emu","avd","name").decode().splitlines()[0].strip() == "portraitSmoke"
assert not shell("pm","list","packages",PACKAGE)
assert b"Success" in adb("install","app/build/outputs/apk/debug/app-debug.apk")
shell("settings","put","system","screen_off_timeout","1800000")
shell("wm","density","360")
time.sleep(2)
start()
from datetime import date
today = date.fromisoformat(shell("date","+%F")).strftime("%a %-d")
for i in range(2):
    tap(find("Read today", rf"Read on {today}: {i} beads\..*"))
find("two", r"Read on .*: 2 beads\..*")
before = snapshot()
start()
options()
for value, orient in (("1","land"), ("0","port")):
    shell("wm","user-rotation","lock",value)
    time.sleep(2)
    assert "-"+orient+"-" in shell("am","get-config").splitlines()[0]
find("Export backup?")
tap(find("Cancel"))
options()
picker()
shell("input","keyevent","KEYCODE_BACK")
find("Habit Beads")
assert snapshot() == before
print("PASS warning and picker cancellation")
start()
data = export()
assert len(data["habits"]) == 3 and len(data["entries"]) == 1
assert data["entries"][0]["count"] == 2
assert snapshot(True) == before
print("PASS free local export and unchanged database")
shell("run-as",PACKAGE,"mkdir","-p","shared_prefs")
prefs = b'<map><boolean name="premium_unlocked" value="true" /></map>'
key = "shared_prefs/habit_beads_preferences.xml"
write(key,prefs)
before = snapshot()
start()
find("No habits yet")
data = export()
assert not data["habits"] and not data["entries"]
assert snapshot() == before and adb("exec-out","run-as",PACKAGE,"cat",key) == prefs
print("PASS simulated premium archived-only export and unchanged stores")
