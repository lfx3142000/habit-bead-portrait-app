"""Only for the new disposable CI AVD. Never target an installed app."""
import json
import hashlib
import sys
from datetime import date, timedelta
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



def stop():
    shell("am", "force-stop", PACKAGE)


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


def prefs():
    return adb("exec-out", "run-as", PACKAGE, "cat", "shared_prefs/habit_beads_preferences.xml")


def habit(name):
    return find("row " + name, r"Habit " + re.escape(name) + r"(, .*)?\. Tap to edit.*")


def archive(name):
    tap(habit(name))
    tap(find("Delete habit"))
    tap(find("Delete"))
    time.sleep(1)


def add(name):
    tap(find("Add habit"))
    tap(find("android.widget.EditText"))
    shell("input", "text", name)
    find(name)
    tap(find("Add"))
    time.sleep(1)


def hold(point):
    x, y = map(str, point)
    shell("input", "swipe", x, y, x, y, "850")


def set_goal(row, days):
    button = find("Set goal", near=row)
    assert abs(button[1] - row[1]) < 90
    tap(button)
    tap(find(str(days) + " days"))
    find("Goal " + str(days) + " days")


def installed(version):
    info = shell("dumpsys", "package", PACKAGE)
    assert f"versionCode={version} " in info
    uid = shell("run-as", PACKAGE, "id", "-u")
    print("Installed", version, "uid", uid)
    return uid


def interrupt():
    # Stop the candidate once its process exists. Inspect the actual durable phase.
    shell("am", "start", "-a", "android.intent.action.MAIN", "-c",
          "android.intent.category.LAUNCHER", "-n", PACKAGE + "/com.habitbeads.app.MainActivity")
    pid = shell(f"for n in $(seq 1 100); do pidof {PACKAGE} && break; sleep .05; done")
    assert pid.isdigit()
    stop()
    assert not shell(f"pidof {PACKAGE} || true")
    print("Stopped startup PID", pid)
    return pid


def legacy_bytes():
    base = shell("run-as", PACKAGE, "ls").splitlines()
    if "shared_prefs" not in base:
        return None
    files = shell("run-as", PACKAGE, "ls", "shared_prefs").splitlines()
    if "habit_beads_preferences.xml" not in files:
        return None
    return prefs()


def kill_at(phase, empty):
    arm = "databases/arm-" + phase
    reached = "databases/reached-" + phase
    shell("run-as", PACKAGE, "touch", arm)
    shell("am", "start", "-a", "android.intent.action.MAIN", "-c",
          "android.intent.category.LAUNCHER", "-n", PACKAGE + "/com.habitbeads.app.MainActivity")
    for _ in range(100):
        if "reached-" + phase in shell("run-as", PACKAGE, "ls", "databases").splitlines():
            break
        time.sleep(.3)
    else:
        print(shell("logcat", "-d", "-t", "60", "AndroidRuntime:E", "*:S"))
        raise AssertionError("Did not reach " + phase)
    receipt = shell("run-as", PACKAGE, "cat", reached)
    pid = shell("pidof", PACKAGE)
    print(receipt, "live PID", pid)
    tx = "false" if phase == "gap" else "true"
    settings = "1,1,1" if phase == "import" else "1,0,0"
    goals = 2 if phase == "import" and not empty else 0
    assert pid.isdigit() and receipt == f"ROOM_DEATH_BARRIER {phase} {tx} {settings} {goals} {pid}"
    stop()
    assert not shell(f"pidof {PACKAGE} || true")
    print("Confirmed dead", phase, pid)
    shell("run-as", PACKAGE, "rm", arm)
    return pid


def crash_sequence(uid, old, empty, original):
    assert installed(1056) == uid
    seen = set()
    for phase in ("migration", "gap", "import"):
        pid = kill_at(phase, empty)
        assert pid not in seen
        seen.add(pid)
        observed = dump(phase)
        assert legacy_bytes() == original
        if phase == "migration":
            assert observed == old
        else:
            assert observed == dict(old, version=2, settings=[(1, "Warm", 0, 1, 0, 0)],
                                    goals={row[0]: None for row in old["rows"]})
        print("PASS durable", phase, "unchanged preferences")
    # Same app/version/signature without test barriers. No uninstall or clear.
    print("Production-path retry", adb("install", "-r", "app/build/outputs/apk/debug/app-debug.apk"))
    assert installed(1056) == uid
    return pid


def test(empty, death=False):
    assert adb("emu", "avd", "name").decode().splitlines()[0].strip() == "portraitSmoke"
    assert not shell("pm", "list", "packages", PACKAGE)
    print(adb("install", "55.apk"))
    uid = installed(1055)
    launch(360)
    find("Today", r"Today, .*")
    today = date.fromisoformat(shell("date", "+%F"))
    ui.today = today.strftime("%a %-d")
    yesterday = (today - timedelta(days=1)).strftime("%a %-d")
    archive("Stretch")
    if empty:
        archive("Read")
        archive("Morning mobility and posture reset")
        find("No habits yet")
    else:
        add(NAME)
        tap(bead(0))
        tap(bead(1))
        bead(2)
        tap(find("previous date", rf"{NAME} on {yesterday}: 0 beads\..*"))
        add("Read")
        # Give the two identically named rows different histories.
        first = habit("Read")
        tap(find("original Read", rf"Read on {ui.today}: 0 beads\..*", near=first))
        tap(find("Options"))
        tap(find("Show last 7 days"))
        set_goal(find(NAME), 3)
        set_goal(find("Read"), 5)
        tap(find("Hide last 7 days"))
        tap(find("Dusk"))
        tap(toggle(False))
        toggle(True)
        tap(find("Done"))
        bead(2)
    screenshot("v1")
    old = dump("before")
    assert old["version"] == 1
    assert any(row[6] for row in old["rows"])
    if empty:
        assert len(old["rows"]) == 3 and all(row[6] for row in old["rows"])
    else:
        legacy = prefs()
        assert sum(row[1] == "Read" for row in old["rows"]) == 2
        assert [(h, d, n) for h, d, n, _ in old["entries"]] == [
            (3, str(today), 1), (4, str(today - timedelta(days=1)), 1), (4, str(today), 2)]
    original = legacy_bytes()
    print("Legacy file SHA256", hashlib.sha256(original).hexdigest() if original else "absent")
    if death:
        print("In-place", adb("install", "-r", "paused.apk"))
        pid = crash_sequence(uid, old, empty, original)
    else:
        print("In-place", adb("install", "-r", "app/build/outputs/apk/debug/app-debug.apk"))
        assert installed(1056) == uid
        pid = interrupt()
        partial = dump("interrupted")
        assert partial["rows"] == old["rows"] and partial["entries"] == old["entries"]
    launch(360)
    print("Retry PID", shell("pidof", PACKAGE))
    assert shell("pidof", PACKAGE) != pid
    if empty:
        find("No habits yet")
        find("Add first habit")
    else:
        bead(2)
        tap(find("Options"))
        toggle(True)
        tap(find("Show last 7 days"))
        row = find(NAME)
        assert abs(find("Goal 3 days")[1] - row[1]) < 90
        assert abs(find("2 days")[1] - row[1]) < 90
        find("Goal 5 days")
        screenshot("migrated-options")
        tap(find("Hide last 7 days"))
        tap(find("Erase all habits and restore defaults…"))
        tap(find("Cancel"))
        bead(2)
    after = dump("after")
    assert after["version"] == 2
    assert after["rows"] == old["rows"] and after["entries"] == old["entries"]
    assert after["settings"] == [(1, "Warm" if empty else "Grape", int(not empty), 1, 1, 1)]
    expected = {} if empty else {3: 5, 4: 3}
    assert after["goals"] == {r[0]: expected.get(r[0]) for r in old["rows"]}
    launch(480)
    if empty:
        find("No habits yet")
    else:
        bead(2)
    screenshot("cold")
    assert dump("cold") == after
    assert legacy_bytes() == original
    print("PASS signed upgrade and cold persistence", "archived-only" if empty else "populated")
    if empty:
        return
    assert prefs() == legacy
    launch(360)
    hold(bead(2))
    hold(bead(1))
    bead(0)
    tap(bead(0))
    bead(1)
    tap(find("Options"))
    tap(find("Show last 7 days"))
    tap(find("Goal 3 days"))
    tap(find("No goal"))
    find("Set goal", near=find(NAME))
    tap(find("Done"))
    tap(habit(NAME))
    tap(find("android.widget.EditText"))
    shell("input", "keyevent", "KEYCODE_MOVE_END")
    shell("input", "text", "Edited")
    tap(find("Save"))
    edited = NAME + "Edited"
    x, y = habit(edited)
    shell("input", "draganddrop", str(x), str(y), str(x), str(y-75), "550")
    time.sleep(1)
    changed = dump("edits")
    assert changed["goals"][4] is None
    assert any(r[0] == 4 and r[1] == edited for r in changed["rows"])
    assert (4, str(today), 1) in [e[:3] for e in changed["entries"]]
    print("Order after drag", [r[0] for r in changed["rows"] if not r[6]])
    launch(360)
    archive(edited)
    archived = dump("archived")
    assert any(r[0] == 4 and r[6] for r in archived["rows"])
    assert all(e[0] != 4 for e in archived["entries"])
    assert prefs() == legacy
    launch(360)
    tap(find("Options"))
    tap(find("Erase all habits and restore defaults…"))
    find("Erase all habits and restore defaults?")
    tap(find("Erase all habits"))
    habit("Stretch")
    reset = dump("reset")
    assert len(reset["rows"]) == 3 and min(reset["goals"]) > 5
    assert not reset["entries"] and not any(reset["goals"].values())
    assert reset["settings"][0][1:3] == ("Grape", 1)
    launch(360)
    habit("Stretch")
    assert dump("reset-cold") == reset and prefs() == legacy
    print("PASS editing, goal removal, archive, reset and unchanged legacy file")


if __name__ == "__main__":
    try:
        test(sys.argv[1] == "empty", "--death" in sys.argv)
    except Exception:
        screenshot("failure")
        raise
