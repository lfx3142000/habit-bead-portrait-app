"""Only the fresh API 33 CI emulator. No provider other than local Downloads."""
from portrait_smoke import adb, shell, PACKAGE, find, tap
import json
import sys
fixture = sys.argv[1]
archived = fixture.startswith("archived-")
paid = fixture.endswith("simulated")
version = int(sys.argv[2])
assert version > 1058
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


def reveal(label):
    for _ in range(6):
        time.sleep(.6)
        if "dumped" not in shell("uiautomator","dump","/sdcard/window.xml").lower():
            continue
        xml = adb("exec-out","cat","/sdcard/window.xml")
        for n in ET.fromstring(xml).iter("node"):
            if n.get("text") == label:
                x,y,r,b = map(int,re.findall(r"-?\d+",n.get("bounds")))
                if b-y>24 and r>x:
                    tap(((x+r)//2,(y+b)//2))
                    return
        shell("input","swipe","540","1550","540","790","410")
    raise AssertionError("Unable to reach "+label)


def options():
    tap(find("Options"))
    reveal("Export backup")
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
        # OpenDocument navigates to primary:Download (singular breadcrumb).
        # Accept that directory or the Downloads root only. Also check the
        # actual saved file in /sdcard/Download and its full JSON below.
        if not any(n.get("text") in ("Download","Downloads","Fixture.json") for n in nodes):
            continue
        for n in nodes:
            if n.get("text", "").lower() == "save" and n.get("enabled") == "true":
                x, y, r, b = map(int, re.findall(r"\d+", n.get("bounds")))
                return ((x+r)//2, (y+b)//2)
    print("Local chooser",[(n.get("resource-id"),n.get("text")) for n in nodes
         if "documentsui" in n.get("package","") and n.get("text")][:16])
    raise AssertionError("Local Downloads picker unavailable")


def export():
    options()
    tap(picker())
    find("Backup verified")
    tap(find("OK"))
    find("Habit Beads")
    files = shell("ls", "/sdcard/Download").splitlines()
    name, = [n for n in files if re.fullmatch(r"Habit-Beads-\d{4}-\d\d-\d\d(?: \(\d+\))?.json", n)]
    path = "/sdcard/Download/" + name
    raw = adb("exec-out", "cat", path) if " " not in path else adb("exec-out","cat","'"+path+"'")
    assert b"premium" not in raw
    shell("mv", "'"+path+"'", "/sdcard/Download/checked-"+str(time.time_ns())+".json")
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
            # Create both repeat counts in the stopped disposable v2 fixture.
            read_id, = db.execute("SELECT id FROM habits WHERE name='Read'").fetchone()
            db.execute("INSERT INTO habit_entries VALUES(?,?,2,2)",(read_id,shell("date","+%F")))
            db.execute("UPDATE tracker_settings SET revision=revision+2")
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
find("Read today", rf"Read on {today}: 0 beads\..*")

def installed(code):
    assert f"versionCode={code} " in shell("dumpsys","package",PACKAGE)
    uid = shell("run-as",PACKAGE,"id","-u")
    print("Installed", PACKAGE, code, uid)
    return uid


uid = installed(1058)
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

def review():
    tap(find("Options"))
    reveal("Review backup")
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



def preview():
    review()
    tap(choose("Fixture"))
    find("Backup comparison")
    find("incoming",r"1 habit .*7 beads .*1 weekly goal")


def proceed(undo=False):
    if undo:
        tap(find("Options"))
        reveal("Switch back")
        find("Backup comparison")
    tap(find("Continue"))
    find("Switch back?" if undo else "Use this backup?")


def imported(n):
    return find("imported count",rf"Orchid on {today}: {n} beads\..*")


def previous():
    find("No habits yet") if archived else find("two", r"Read on .*: 2 beads\..*")


def access_loss():
    if not paid:
        return
    denied = prefs.replace(b'true',b'false')
    write(key,denied)
    shell("am","start","-W","-n",PACKAGE+"/com.habitbeads.app.MainActivity")
    find("Tracker paused")
    find("access", r"A retained tracker requires access.*")
    shell("am","force-stop",PACKAGE)
    assert adb("exec-out","run-as",PACKAGE,"cat",key) == denied
    write(key,prefs)
    print("PASS access loss blocked, simulated preference restored by harness")


raw = json.dumps(dict(format="com.habitbeads.portrait.backup",version=1,
    exportedAt="2026-01-01T00:00:00Z",
    habits=[dict(ref=9,name="Orchid",subtitle="Test",colorArgb="#FF123456" if paid else "#FFB76E5F",
                 target=1,weeklyGoal=4)],
    entries=[dict(habitRef=9,date="2024-02-29",count=7)],
    preferences=dict(theme="Ocean",showBeadNumbers=True))).encode()
source = seed("Fixture",raw)
start()
review()
tap(find("Cancel"))
preview()
proceed()
tap(find("Cancel"))
previous()
unchanged()
assert "activation-required" not in shell("run-as",PACKAGE,"ls","no_backup")
print("PASS cancel before setup",fixture)
start()
if fixture == "free":
    review()
    point = choose("Fixture")
    pid = shell("pidof",PACKAGE)
    assert pid.isdigit()
    shell("am","kill","--user","0",PACKAGE)
    time.sleep(2)
    assert not any(line.split()[1] == pid for line in shell("ps","-A").splitlines()[1:] if len(line.split())>1)
    tap(point)
    find("Habit Beads")
    new = shell("pidof",PACKAGE)
    assert new.isdigit() and new != pid
    previous()
    print("PASS picker process death, no replay",pid,new)
preview()
if fixture == "free":
    for value, orient in (("1","land"), ("0","port")):
        shell("wm","user-rotation","lock",value)
        time.sleep(2)
        assert "-"+orient+"-" in shell("am","get-config").splitlines()[0]
    find("Backup comparison")
    print("PASS preview survived actual rotation")
changed = raw.replace(b"Orchid",b"Edited")
seed("Fixture",changed)
assert adb("exec-out","cat",source) == changed
proceed()
tap(find("Use backup"))
tap(imported(0))
tap(imported(1))
imported(2)
unchanged()
access_loss()
start()
imported(2)
print("PASS immutable preview, imported logging and cold reopen")
tap(find("Options"))
tap(find("Show last 7 days"))
tap(find("Goal 4 days"))
tap(find("3 days"))
find("Goal 3 days")
tap(find("Done"))
proceed(True)
tap(find("Cancel"))
imported(2)
proceed(True)
tap(find("Switch back"))
previous()
unchanged()
start()
previous()
proceed(True)
tap(find("Switch back"))
imported(2)
unchanged()
start()
imported(2)
result = export()
assert len(result["habits"])==1
assert result["habits"][0]["name"]=="Orchid" and result["habits"][0]["weeklyGoal"]==3
assert result["entries"]==[dict(habitRef=1,date="2024-02-29",count=7),
                           dict(habitRef=1,date=shell("date","+%F"),count=2)]
assert result["preferences"]==dict(theme="Ocean",showBeadNumbers=True)
assert adb("exec-out","cat",source) == changed
print("PASS cancel undo, switch twice, cold reopen, edited export and unchanged selected file",fixture)
if fixture == "free":
    shell("wm","density","480")
    shell("settings","put","system","font_scale","1.3")
    time.sleep(3)
    assert "w360dp" in shell("am","get-config").splitlines()[0]
    assert shell("settings","get","system","font_scale") == "1.3"
    proceed(True)
    tap(find("Cancel"))
    find("Habit Beads")
    tap(find("Options"))
    reveal("Erase all habits and restore defaults…")
    find("Erase all habits and restore defaults?")
    tap(find("Cancel"))
    find("Habit Beads")
    print("PASS 360dp 130% font, switch and reset Cancel")
unchanged()
print("PASS protected original Room rows and preferences unchanged",fixture)
