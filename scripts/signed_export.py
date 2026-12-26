"""Only the fresh API 33 CI emulator. No provider other than local Downloads."""
from portrait_smoke import adb, shell, PACKAGE, find, tap
import json
import sys
fixture = sys.argv[1]
archived = fixture.startswith("archived-")
paid = fixture.endswith("simulated")
version = int(sys.argv[2])
assert version > 1057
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


def snapshot(seed=False):
    shell("am", "force-stop", PACKAGE)
    with tempfile.TemporaryDirectory() as tmp:
        name = "habit_beads.db"
        for item in shell("run-as", PACKAGE, "ls", "databases").splitlines():
            if item in (name, name+"-wal"):
                Path(tmp, item).write_bytes(adb("exec-out","run-as",PACKAGE,"cat","databases/"+item))
        db = sqlite3.connect(str(Path(tmp,name)))
        result = [db.execute("SELECT * FROM "+t).fetchall()
                  for t in ("habits","habit_entries","tracker_settings")]
        if seed:
            db.execute("pragma journal_mode=DELETE")
            db.execute("UPDATE habits SET displayOrder=3-id, weeklyGoal=id+1")
            db.execute("UPDATE habits SET name='Twin', subtitle='Note '||id WHERE id IN (1,2)")
            db.execute("INSERT INTO habit_entries VALUES(1,'2024-02-29',7,1)")
            db.execute("UPDATE tracker_settings SET theme='Grape',showBeadNumbers=1")
            if archived:
                db.execute("UPDATE habits SET isArchived=1,weeklyGoal=NULL")
            db.commit()
        db.close()
        if seed:
            shell("run-as", PACKAGE, "mv", "databases", "synthetic-original")
            shell("run-as", PACKAGE, "mkdir", "databases")
            write("databases/"+name, Path(tmp,name).read_bytes())
    return result


def write(path, data):
    subprocess.run(["adb","-s","emulator-5554","shell","-T","run-as",PACKAGE,"dd","of="+path],
                   input=data, check=True)


assert adb("emu","avd","name").decode().splitlines()[0].strip() == "portraitSmoke"
assert not shell("pm","list","packages",PACKAGE)
assert b"Success" in adb("install","stable.apk")
shell("settings","put","system","screen_off_timeout","1800000")
shell("wm","density","360")
time.sleep(2)
start()
from datetime import date
today = date.fromisoformat(shell("date","+%F")).strftime("%a %-d")
for i in range(2):
    tap(find("Read today", rf"Read on {today}: {i} beads\..*"))
find("two", r"Read on .*: 2 beads\..*")

def installed(code):
    assert f"versionCode={code} " in shell("dumpsys","package",PACKAGE)
    uid = shell("run-as",PACKAGE,"id","-u")
    print("Installed", PACKAGE, code, uid)
    return uid


uid = installed(1057)
snapshot(True)
shell("run-as",PACKAGE,"mkdir","-p","shared_prefs")
key = "shared_prefs/habit_beads_preferences.xml"
prefs = ('<map><boolean name="premium_unlocked" value="'+str(paid).lower()+
         '" /><int name="sentinel" value="91" /></map>').encode()
write(key,prefs)
start()
find("No habits yet") if archived else find("two", r"Read on .*: 2 beads\..*")
before = snapshot()
assert len(before[0]) == 3 and len(before[1]) == 2
assert adb("exec-out","run-as",PACKAGE,"cat",key) == prefs
assert b"Success" in adb("install","-r","next.apk")
assert installed(version) == uid


def unchanged():
    assert snapshot() == before
    assert adb("exec-out","run-as",PACKAGE,"cat",key) == prefs


start()
find("No habits yet") if archived else find("two", r"Read on .*: 2 beads\..*")
options()
tap(find("Cancel"))
options()
picker()
shell("input","keyevent","KEYCODE_BACK")
find("Habit Beads")
unchanged()
print("PASS signed update and two cancellation paths", fixture)
start()
data = export()
assert data["version"] == 1 and data["format"] == "com.habitbeads.portrait.backup"
assert data["preferences"] == dict(theme="Grape", showBeadNumbers=True)
rows = sorted((row for row in before[0] if not row[6]), key=lambda r:r[5])
assert data["habits"] == [dict(ref=i,name=r[1],subtitle=r[2],colorArgb="#%08X"%(r[3]&0xffffffff),
                               target=r[4],weeklyGoal=r[9]) for i,r in enumerate(rows,1)]
assert data["entries"] == [dict(habitRef=i,date=e[1],count=e[2])
                           for i,r in enumerate(rows,1) for e in before[1] if e[0]==r[0]]
unchanged()
start()
find("No habits yet") if archived else find("two", r"Read on .*: 2 beads\..*")
unchanged()
print("PASS local export, ordered active rows, history, preferences and cold restart", fixture)
