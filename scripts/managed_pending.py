"""Only for the new disposable CI AVD. Never target an installed app."""
import json
import re
import sqlite3
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path
import portrait_smoke as ui
from portrait_smoke import PACKAGE, NAME, OUT, adb, shell, find, tap, screenshot, bead, summary


def launch(dpi):
    shell("wm", "density", str(dpi))
    time.sleep(2)
    config = shell("am", "get-config").splitlines()[0]
    print(config)
    assert f"-w{1080*160//dpi}dp-" in config
    print(shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-n",
                PACKAGE + "/com.habitbeads.app.MainActivity"))
    find("Habit Beads")


def toggle(expected):
    find("Bead numbers")
    nodes = ET.parse(OUT / "latest.xml").iter("node")
    switch, = [n for n in nodes if n.get("checkable") == "true"]
    assert switch.get("checked") == str(expected).lower()
    x, y, right, bottom = map(int, re.findall(r"-?\d+", switch.get("bounds")))
    return ((x + right)//2, (y + bottom)//2)



from datetime import date, timedelta
import hashlib


def stop():
    shell("am", "force-stop", PACKAGE)


def row():
    return find("SmokeHabit row", r"Habit SmokeHabit(, .*)?\. Tap to edit.*")


def rotate(value, orientation):
    shell("wm", "user-rotation", "lock", value)
    for _ in range(30):
        time.sleep(.25)
        config = shell("am", "get-config").splitlines()[0]
        if "-" + orientation + "-" in config:
            print(config)
            time.sleep(1)
            return
    raise AssertionError(orientation)


def note(text):
    tap(row())
    tap(find("android.widget.EditText", near=(540, 2400)))
    shell("input", "text", text)
    find(text)


def history():
    return [(i, str(today - timedelta(days=day)), (i + day) % 9 + 1, 1234)
            for i in range(1, 5) for day in range(5007, 7, -1)]


def verify(tag, revision, changes, seed=False, order=None):
    stop()
    files = shell("run-as", PACKAGE, "ls", "databases").splitlines()
    with tempfile.TemporaryDirectory() as folder:
        db = Path(folder) / "habit_beads.db"
        for name in (db.name, db.name + "-wal"):
            if name in files:
                (Path(folder) / name).write_bytes(adb("exec-out", "run-as", PACKAGE, "cat", "databases/" + name))
        con = sqlite3.connect(db)
        assert con.execute("pragma integrity_check").fetchone() == ("ok",)
        assert con.execute("pragma user_version").fetchone() == (2,)
        if seed:
            assert not con.execute("select * from habit_entries").fetchall()
            con.execute("pragma journal_mode=DELETE")
            con.executemany("INSERT INTO habit_entries(habitId,dateKey,count,updatedAt) VALUES(?,?,?,?)", history())
            con.commit()
        settings = con.execute("SELECT * FROM tracker_settings").fetchall()
        habits = con.execute("SELECT id,name,subtitle,weeklyGoal FROM habits ORDER BY displayOrder,id").fetchall()
        entries = con.execute("SELECT habitId,dateKey,count,updatedAt FROM habit_entries ORDER BY habitId,dateKey").fetchall()
        original = [e for e in entries if e[1] != str(today)]
        current = [(e[0], e[2]) for e in entries if e[1] == str(today)]
        digest = hashlib.sha256(json.dumps(original).encode()).hexdigest()
        print(tag, settings, habits, len(entries), current, digest)
        assert original == history()
        assert current == changes
        assert settings == [(1, "Grape", 1, 1, 1, revision)]
        assert [h[0] for h in habits] == (order or [1, 2, 3, 4])
        assert (4, NAME, "KeepMe", 3) in habits
        assert len({e[:2] for e in entries}) == len(entries)
        con.close()
        if seed:
            shell("run-as", PACKAGE, "mv", "databases", "before-history")
            shell("run-as", PACKAGE, "mkdir", "databases")
            subprocess.run(["adb", "-s", "emulator-5554", "shell", "-T", "run-as", PACKAGE,
                            "dd", "of=databases/habit_beads.db"], input=db.read_bytes(), check=True)
        return settings, habits, entries


def roundtrip():
    rotate("1", "land")
    rotate("0", "port")


def dump(tag):
    stop()
    files = shell("run-as", PACKAGE, "ls", "databases").splitlines()
    with tempfile.TemporaryDirectory() as folder:
        db = Path(folder) / "habit_beads.db"
        for name in (db.name, db.name + "-wal"):
            if name in files:
                (Path(folder) / name).write_bytes(adb("exec-out", "run-as", PACKAGE, "cat", "databases/" + name))
        con = sqlite3.connect(db)
        assert con.execute("pragma integrity_check").fetchone() == ("ok",)
        version = con.execute("pragma user_version").fetchone()[0]
        rows = con.execute("""SELECT id,name,subtitle,colorArgb,target,displayOrder,isArchived,createdAt,updatedAt
                             FROM habits ORDER BY displayOrder,id""").fetchall()
        entries = con.execute("SELECT * FROM habit_entries ORDER BY habitId,dateKey").fetchall()
        result = dict(version=version, rows=rows, entries=entries)
        if version == 2:
            result["goals"] = dict(con.execute("SELECT id,weeklyGoal FROM habits"))
            result["settings"] = con.execute("SELECT * FROM tracker_settings").fetchall()
        master = con.execute("SELECT identity_hash FROM room_master_table WHERE id=42").fetchone()[0]
        expected = {1: "c1b6373cc449554e9a4f02469c2b0b10", 2: "e6fb4a9ce5be2e99b8327fbdfa1d520c"}
        assert master == expected[version]
        columns = {row[1] for row in con.execute("PRAGMA table_info(habits)")}
        assert ("weeklyGoal" in columns) == (version == 2)
        assert bool(con.execute("PRAGMA table_info(tracker_settings)").fetchall()) == (version == 2)
        print("SQLite verified", tag, version, master)
        con.close()
    print(tag, result)
    (OUT / (tag + ".json")).write_text(json.dumps(result))
    return result


def exercise():

    assert adb("emu", "avd", "name").decode().splitlines()[0].strip() == "portraitSmoke"
    assert not shell("pm", "list", "packages", PACKAGE)
    print(adb("install", "app/build/outputs/apk/debug/app-debug.apk"))
    print(adb("install", "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"))
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    shell("wm", "dismiss-keyguard")
    launch(360)
    find("Today", r"Today, .*")
    tap(find("Add habit"))
    tap(find("android.widget.EditText"))
    shell("input", "text", NAME)
    find(NAME)
    tap(find("Select habit color 2"))
    roundtrip()
    find(NAME)
    tap(find("Add"))
    bead(0)
    before = dump("added")
    assert before["rows"][-1][:4] == (4, NAME, "", 0xFFC2945F - 2**32)
    launch(360)
    note("DiscardMe")
    roundtrip()
    find("DiscardMe")
    tap(find("Cancel"))
    bead(0)
    note("BackMe")
    roundtrip()
    find("BackMe")
    shell("input", "keyevent", "KEYCODE_BACK")
    bead(0)
    tap(row())
    tap(find("Delete habit"))
    find("Delete habit?")
    roundtrip()
    bead(0)
    tap(find("Options"))
    tap(find("Erase all habits and restore defaults…"))
    find("Erase all habits and restore defaults?")
    roundtrip()
    bead(0)
    note("MemoryOnly")
    assert dump("discarded") == before
    launch(360)
    bead(0)
    note("KeepMe")
    tap(find("Select habit color 3"))
    roundtrip()
    find(NAME)
    find("KeepMe")
    screenshot("after-rotation")
    tap(find("Save"))
    find("saved subtitle", r"Habit SmokeHabit, KeepMe\..*")
    saved_edit = dump("edited")
    assert saved_edit["settings"][0][-1] == before["settings"][0][-1] + 1
    assert saved_edit["rows"][:-1] == before["rows"][:-1]
    assert saved_edit["rows"][-1][:4] == (4, NAME, "KeepMe", 0xFF6F9A8D - 2**32)
    print("PASS draft add, cancel, back, destructive dialogs, cold discard and single edit")
    launch(360)
    tap(find("Options"))
    tap(find("Show last 7 days"))
    tap(find("Set goal", near=find(NAME)))
    tap(find("3 days"))
    find("Goal 3 days")
    tap(find("Hide last 7 days"))
    tap(find("Dusk"))
    tap(toggle(False))
    toggle(True)
    tap(find("Done"))
    bead(0)
    first = bead(0)
    second = find("Read today", rf"Read on {ui.today}: 0 beads\..*")
    verify("seed", 7, [], seed=True)
    result = subprocess.check_output(["adb", "-s", "emulator-5554", "shell", "am", "instrument", "-w",
            "-e", "first", "%d,%d" % first, "-e", "second", "%d,%d" % second,
            "-e", "fixture", "disposable-20k", "-e", "class", "com.habitbeads.app.PendingTapTest",
            PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"], timeout=180, text=True)
    print(result)
    assert "OK (1 test)" in result
    print(shell("run-as", PACKAGE, "cat", "files/pending-timing.txt"))
    verify("after-bursts", 19, [(3, 3), (4, 9)])
    launch(360)
    x, y = map(str, bead(9))
    shell("input", "swipe", x, y, x, y, "850")
    bead(8)
    x, y = row()
    for attempt in range(3):
        shell("input", "draganddrop", str(x), str(y), str(x), str(y-75), "850")
        time.sleep(2)
        bead(8)
        moved = row()[1]
        print("Row movement", y, moved)
        if moved != y:
            break
    assert moved < y, "Drag did not move the synthetic habit"
    screenshot("after-drag")
    frames = shell("dumpsys", "gfxinfo", PACKAGE)
    (OUT / "frames.txt").write_text(frames)
    print([line for line in frames.splitlines() if "Janky frames:" in line or "Total frames rendered:" in line])
    saved = verify("after-drag", 21, [(3, 3), (4, 8)], order=[1, 2, 4, 3])
    launch(480)
    bead(8)
    find("saved subtitle", r"Habit SmokeHabit, KeepMe\..*")
    summary_row = summary()
    assert abs(find("Goal 3 days")[1] - summary_row[1]) < 90
    tap(find("Hide last 7 days"))
    toggle(True)
    tap(find("Done"))
    assert verify("cold", 21, [(3, 3), (4, 8)], order=[1, 2, 4, 3]) == saved
    print("PASS pending taps, rotation, cap, decrement, reorder, notes, settings, goals and cold history")
    for mode in ("exercise", "inspect"):
        stop()
        result = subprocess.check_output(["adb", "-s", "emulator-5554", "shell", "am", "instrument", "-w",
                "-e", "fixture", "disposable-20k", "-e", "mode", mode, "-e", "class",
                "com.habitbeads.app.ManagedLauncherTest",
                PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"], timeout=230, text=True)
        print(result)
        assert "OK (1 test)" in result
    stop()
    launch(360)
    bead(9)
    find("saved managed edit", r"Habit SmokeHabit, AfterSwitch\..*")
    tap(row())
    find("AfterSwitch")
    roundtrip()
    find("AfterSwitch")
    tap(find("Delete habit"))
    find("Delete habit?")
    tap(find("Cancel"))
    bead(9)
    print("PASS 20k managed switch, stale commands, queue, edit, undo/redo, cold restart and archive Cancel")


today = date.fromisoformat(shell("date", "+%F"))
ui.today = today.strftime("%a %-d")
try:
    exercise()
except Exception:
    screenshot("failure")
    if (OUT / "latest.xml").exists():
        print("Visible synthetic controls", [n.get("text") for n in ET.parse(OUT / "latest.xml").iter("node") if n.get("text")][:16])
    raise
