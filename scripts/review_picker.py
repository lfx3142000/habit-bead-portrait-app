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


def snapshot():
    shell("am", "force-stop", PACKAGE)
    with tempfile.TemporaryDirectory() as tmp:
        name = "habit_beads.db"
        for item in shell("run-as", PACKAGE, "ls", "databases").splitlines():
            if item in (name, name+"-wal"):
                Path(tmp, item).write_bytes(adb("exec-out","run-as",PACKAGE,"cat","databases/"+item))
        db = sqlite3.connect(str(Path(tmp,name)))
        result = [db.execute("SELECT * FROM "+t).fetchall()
                  for t in ("habits","habit_entries","tracker_settings")]
        db.close()
        return result


def review():
    tap(find("Options"))
    tap(find("Review backup"))
    find("Review a backup?")


def choose(label):
    tap(find("Choose file"))
    for _ in range(8):
        time.sleep(1)
        if "dumped" not in shell("uiautomator","dump","/sdcard/window.xml").lower():
            continue
        nodes = ET.fromstring(adb("exec-out","cat","/sdcard/window.xml")).iter("node")
        for n in nodes:
            if "documentsui" in n.get("package","") and label in n.get("text",""):
                x,y,r,b = map(int,re.findall(r"\d+",n.get("bounds")))
                return ((x+r)//2,(y+b)//2)
    raise AssertionError("Missing synthetic fixture in Android picker")


def seed(name, data):
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp,name+".json")
        path.write_bytes(data)
        dest = "/sdcard/Download/"+path.name
        adb("push",str(path),dest)
        shell("am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE",
              "-d","file://"+dest)
        return dest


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

snapshot()
key = "shared_prefs/habit_beads_preferences.xml"
prefs = b'<map><boolean name="premium_unlocked" value="false" /></map>'
shell("run-as",PACKAGE,"mkdir","-p","shared_prefs")
subprocess.run(["adb","-s","emulator-5554","shell","-T","run-as",PACKAGE,"dd","of="+key],
               input=prefs,check=True)
before = snapshot()
raw = json.dumps(dict(format="com.habitbeads.portrait.backup",version=1,
    exportedAt="2026-01-01T00:00:00Z",
    habits=[dict(ref=9,name="SyntheticPrivate",subtitle="HiddenNote",colorArgb="#FF123456",target=1,weeklyGoal=4)],
    entries=[dict(habitRef=9,date="2024-02-29",count=7)],
    preferences=dict(theme="Grape",showBeadNumbers=True))).encode()
good = seed("ValidFixture",raw)
bad = seed("BrokenFixture",raw[:-3])
start()
review()
tap(find("Cancel"))
review()
choose("ValidFixture")
for _ in range(4):
    if "documentsui" not in shell("dumpsys","window").split("mCurrentFocus=")[-1].splitlines()[0].lower():
        break
    shell("input","keyevent","KEYCODE_BACK")
    time.sleep(2)
find("Habit Beads")
print("PASS confirmation and OpenDocument cancellation")
review()
tap(choose("BrokenFixture"))
find("Cannot review backup")
tap(find("Close"))
review()
tap(choose("ValidFixture"))
find("Backup comparison")
find("incoming",r"1 habit .*7 beads .*1 weekly goal")
find("current",r"3 habits .*2 beads .*0 weekly goals")
xml = Path("evidence/latest.xml").read_bytes()
assert b"SyntheticPrivate" not in xml and b"HiddenNote" not in xml
for value, orient in (("1","land"), ("0","port")):
    shell("wm","user-rotation","lock",value)
    time.sleep(2)
    assert "-"+orient+"-" in shell("am","get-config").splitlines()[0]
find("Backup comparison")
tap(find("Close"))
print("PASS invalid, comparison and rotation")
review()
point = choose("ValidFixture")
pid = shell("pidof",PACKAGE)
assert pid.isdigit()
shell("am","kill","--user","0",PACKAGE)
time.sleep(2)
assert not any(line.split()[1] == pid for line in shell("ps","-A").splitlines()[1:] if len(line.split())>1)
tap(point)
find("Habit Beads")
new = shell("pidof",PACKAGE)
assert new.isdigit() and new != pid
time.sleep(2)
find("Options")
assert snapshot() == before
assert adb("exec-out","run-as",PACKAGE,"cat",key) == prefs
assert adb("exec-out","cat",good) == raw and adb("exec-out","cat",bad) == raw[:-3]
print("PASS no replay after picker process death",pid,new,"unchanged files, tracker and preferences")
