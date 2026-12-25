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


def inspect(empty):
    shell("am", "force-stop", PACKAGE)
    files = shell("run-as", PACKAGE, "ls", "databases").splitlines()
    with tempfile.TemporaryDirectory() as folder:
        db = Path(folder) / "habit_beads.db"
        for name in (db.name, db.name + "-wal"):
            if name in files:
                (Path(folder) / name).write_bytes(adb("exec-out", "run-as", PACKAGE, "cat", "databases/" + name))
        con = sqlite3.connect(db)
        assert con.execute("pragma user_version").fetchone() == (2,)
        settings = con.execute("SELECT theme,showBeadNumbers,initialized,legacyImported,revision FROM tracker_settings").fetchall()
        print("Committed settings", settings)
        if empty:
            assert settings == [("Warm", 0, 1, 1, 1)]
            assert not con.execute("SELECT id FROM habits").fetchall()
        else:
            assert settings == [("Grape", 1, 1, 1, 8)]
            assert con.execute("""SELECT name,weeklyGoal,count FROM habits JOIN habit_entries
                ON id=habitId""").fetchall() == [(NAME, 3, 2)]
        con.close()
    if "shared_prefs" in shell("run-as", PACKAGE, "ls").splitlines():
        assert "habit_beads_preferences.xml" not in shell("run-as", PACKAGE, "ls", "shared_prefs")


def empty_fixture():
    # Park the entire stopped synthetic database directory, including any WAL files.
    shell("run-as", PACKAGE, "mv", "databases", "fresh-case")
    shell("run-as", PACKAGE, "mkdir", "databases")
    schema = json.loads(Path("app/schemas/com.habitbeads.app.data.HabitBeadsDatabase/1.json").read_text())["database"]
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "empty.db"
        con = sqlite3.connect(path)
        for entity in schema["entities"]:
            con.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
        for sql in schema["setupQueries"]:
            con.execute(sql)
        con.execute("PRAGMA user_version=1")
        con.commit()
        con.close()
        subprocess.run(["adb", "-s", "emulator-5554", "shell", "-T", "run-as", PACKAGE,
                        "dd", "of=databases/habit_beads.db"], input=path.read_bytes(), check=True)


assert adb("emu", "avd", "name").decode().splitlines()[0].strip() == "portraitSmoke"
assert not shell("pm", "list", "packages", PACKAGE)
print(adb("install", "app/build/outputs/apk/debug/app-debug.apk"))
try:
    launch(360)
    find("Today", r"Today, .*")
    ui.today = shell("date", "+%a_%d").replace("_0", " ").replace("_", " ")
    tap(find("Add habit"))
    tap(find("android.widget.EditText"))
    shell("input", "text", NAME)
    find(NAME)
    tap(find("Add"))
    tap(bead(0))
    tap(bead(1))
    bead(2)
    row = summary()
    tap(find("Set goal", near=row))
    tap(find("3 days"))
    find("Goal 3 days")
    tap(find("Hide last 7 days"))
    tap(find("Dusk"))
    tap(toggle(False))
    toggle(True)
    tap(find("Erase all habits and restore defaults…"))
    tap(find("Cancel"))
    bead(2)
    inspect(False)
    launch(480)
    bead(2)
    row = summary()
    assert abs(find("Goal 3 days")[1] - row[1]) < 90
    screenshot("candidate-goal")
    tap(find("Hide last 7 days"))
    find("Dusk")
    toggle(True)
    screenshot("candidate-options")
    tap(find("Done"))
    bead(2)
    inspect(False)
    print("PASS fresh, repeat, goal, Dusk, numbers, Cancel and cold narrow launch")
    empty_fixture()
    for _ in range(2):
        launch(480)
        find("No habits yet")
        find("Add first habit")
        screenshot("candidate-empty")
        inspect(True)
    print("PASS empty v1 database stays empty through two launcher starts")
except Exception:
    screenshot("candidate-failure")
    raise
