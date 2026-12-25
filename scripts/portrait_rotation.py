"""Disposable CI emulator only. Seed synthetic debug data without premium access."""
import json
import re
import sqlite3
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from portrait_smoke import PACKAGE, OUT, adb, find, shell, screenshot, tap

DB = "databases/habit_beads.db"
PREF = "shared_prefs/habit_beads_preferences.xml"


def read(path):
    return adb("exec-out", "run-as", PACKAGE, "cat", path)


def write(path, data):
    subprocess.run(["adb", "-s", "emulator-5554", "shell", "-T", "run-as", PACKAGE,
                    "dd", "of=" + path], input=data, check=True, timeout=30)
    assert read(path) == data


def database(folder):
    path = Path(folder) / "fixture.db"
    path.write_bytes(read(DB))
    files = shell("run-as", PACKAGE, "ls", "databases")
    if "habit_beads.db-wal" in files:
        Path(str(path) + "-wal").write_bytes(read(DB + "-wal"))
    return sqlite3.connect(path)


def seed():
    # Only called after launcher initialization and force-stop on a new AVD.
    with tempfile.TemporaryDirectory() as folder:
        con = database(folder)
        con.execute("PRAGMA journal_mode=DELETE")
        for i, name in enumerate(names, 1):
            if i <= 3:
                con.execute("UPDATE habits SET name=?,subtitle='',displayOrder=? WHERE id=?",
                            (name, i, i))
            elif not con.execute("SELECT id FROM habits WHERE id=?", (i,)).fetchone():
                con.execute("""INSERT INTO habits
                    (id,name,subtitle,colorArgb,target,displayOrder,isArchived,createdAt,updatedAt)
                    VALUES (?,?,'',-11223344,1,?,0,1,1)""", (i, name, i))
            else:
                con.execute("UPDATE habits SET name=? WHERE id=?", (name, i))
            con.execute("INSERT OR REPLACE INTO habit_entries (habitId,dateKey,count,updatedAt) VALUES (?,?,?,1)",
                        (i, date, counts[i-1]))
        con.commit()
        con.close()
        shell("run-as", PACKAGE, "mkdir", "-p", "shared_prefs")
        for suffix in ("-wal", "-shm"):
            if "habit_beads.db" + suffix in shell("run-as", PACKAGE, "ls", "databases"):
                shell("run-as", PACKAGE, "rm", DB + suffix)
        write(DB, (Path(folder) / "fixture.db").read_bytes())
    prefs = ET.Element("map")
    for i, goal in enumerate(goals, 1):
        ET.SubElement(prefs, "int", name=f"weekly_goal_{i}", value=str(goal))
    write(PREF, ET.tostring(prefs))


def snapshot(stage):
    prefs = {e.get("name"): int(e.get("value")) for e in ET.fromstring(read(PREF))
             if e.get("name", "").startswith("weekly_goal_")}
    with tempfile.TemporaryDirectory() as folder:
        con = database(folder)
        rows = con.execute("""SELECT h.id,h.name,e.count FROM habits h
            LEFT JOIN habit_entries e ON e.habitId=h.id AND e.dateKey=?
            WHERE h.isArchived=0 ORDER BY h.displayOrder,h.id""", (date,)).fetchall()
        con.close()
    actual = [(i, name, count, prefs[f"weekly_goal_{i}"]) for i, name, count in rows]
    print(size, stage, date, actual)
    (OUT / f"{size}-{stage}.json").write_text(json.dumps(actual))
    assert actual == list(zip(range(1, size+1), names, counts, goals))


def launch():
    print(shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-n",
                PACKAGE + "/com.habitbeads.app.MainActivity"))
    find("Habit Beads")
    find("Today", r"Today, .*")


def tree():
    for _ in range(5):
        if "dumped" in shell("uiautomator", "dump", "/sdcard/window.xml").lower():
            return ET.fromstring(adb("exec-out", "cat", "/sdcard/window.xml"))
    raise AssertionError("No window dump")


def scan(stage, log=False):
    seen = []
    tapped = set()
    for page in range(10):
        cells = []
        root = tree()
        for node in root.iter("node"):
            m = re.fullmatch(r"(\w+) on " + today + r": (\d+) beads\..*",
                             node.get("content-desc", ""))
            if m:
                x, y, r, b = map(int, re.findall(r"-?\d+", node.get("bounds")))
                if b-y >= 95 and 700 <= (y+b)//2 <= 1760 and r-x >= 95:
                    cells.append(((y+b)//2, (x+r)//2, m[1], int(m[2])))
        print(size, stage, page, sorted(cells))
        assert cells, [node.attrib for node in root.iter("node") if "Top on" in node.get("content-desc", "")]
        for y, x, name, count in sorted(cells):
            i = names.index(name)
            assert count == counts[i]
            if name not in seen:
                seen.append(name)
            if log and i in special and i not in tapped:
                tap((x, y))
                counts[i] += 1
                tapped.add(i)
                time.sleep(.6)
        if names[-1] in seen:
            break
        shell("input", "swipe", "940", "1350", "940", "810", "900")
        time.sleep(.5)
    assert seen == names, seen
    if log:
        assert tapped == set(special)
    screenshot(f"{size}-{stage}")
    time.sleep(1)
    snapshot(stage)


def rotate():
    pid = shell("pidof", PACKAGE)
    for n in range(1, 21):
        target = "land" if n % 2 else "port"
        shell("wm", "user-rotation", "lock", str(n % 2))
        for _ in range(20):
            time.sleep(.45)
            config = shell("am", "get-config").splitlines()[0]
            if "-" + target + "-" in config:
                break
        assert "-" + target + "-" in config
        time.sleep(.8)
        assert shell("pidof", PACKAGE) == pid
        assert PACKAGE in shell("dumpsys", "activity", "activities").split("mResumedActivity")[-1] or PACKAGE in shell("dumpsys", "window", "windows")
        print(size, "rotation", n, pid, config)
        if n == 1:
            find("Habit Beads")
            screenshot(f"{size}-landscape")
    find("Habit Beads")


assert adb("emu", "avd", "name").decode().splitlines()[0].strip() == "portraitSmoke"
assert not shell("pm", "list", "packages", PACKAGE)
print(adb("install", "app/build/outputs/apk/debug/app-debug.apk"))
shell("wm", "user-rotation", "lock", "0")
launch()
date = shell("date", "+%F")
today = shell("date", "+%a_%d").replace("_0", " ").replace("_", " ")
try:
    for size in (5, 20):
        shell("am", "force-stop", PACKAGE)
        special = {0: "Top", size//2: "Middle", size-1: "Last"}
        names = [special.get(i, f"Row{i+1:02}") for i in range(size)]
        counts = [1] * size
        goals = [1] * size
        for i, count, goal in zip(special, (1, 2, 3), (2, 4, 6)):
            counts[i], goals[i] = count, goal
        seed()
        launch()
        shell("dumpsys", "gfxinfo", PACKAGE, "reset")
        scan("logged", True)
        frames = shell("dumpsys", "gfxinfo", PACKAGE)
        (OUT / f"{size}-frames.txt").write_text(frames)
        print(size, [line for line in frames.splitlines() if "Janky frames:" in line or "Total frames rendered:" in line])
        if size == 20:
            for _ in range(5):
                shell("input", "swipe", "940", "810", "940", "1350", "350")
            time.sleep(1)
        rotate()
        scan("rotated")
        old = shell("pidof", PACKAGE)
        shell("am", "force-stop", PACKAGE)
        launch()
        assert shell("pidof", PACKAGE) != old
        scan("cold")
        tap(find("Options"))
        tap(find("Show last 7 days"))
        for goal in (2, 4, 6):
            for _ in range(10):
                if any(n.get("text") == f"Goal {goal} days" for n in tree().iter("node")):
                    print("Visible goal", goal)
                    break
                shell("input", "swipe", "500", "1550", "500", "870", "850")
            else:
                raise AssertionError(goal)
        tap(find("Done"))
        print("PASS", size)
except Exception:
    screenshot("failure")
    raise
