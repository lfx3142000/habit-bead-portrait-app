"""Run only on a new, disposable portraitSmoke AVD with 43.apk and 48.apk."""
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "com.habitbeads.portrait"
NAME = "SmokeHabit"
OUT = Path("evidence")


def adb(*args):
    return subprocess.check_output(["adb", "-s", "emulator-5554", *args], timeout=60)


def shell(*args):
    return adb("shell", *args).decode().strip()


def screenshot(name):
    (OUT / (name + ".png")).write_bytes(adb("exec-out", "screencap", "-p"))


def find(label, pattern=None, near=None):
    for _ in range(6):
        time.sleep(0.45)
        result = shell("uiautomator", "dump", "/sdcard/window.xml")
        if "dumped" not in result.lower():
            continue
        xml = adb("exec-out", "cat", "/sdcard/window.xml")
        (OUT / "latest.xml").write_bytes(xml)
        matches = []
        for node in ET.fromstring(xml).iter("node"):
            if node.get("package") != PACKAGE:
                continue
            values = [node.get(k, "") for k in ("text", "content-desc", "class")]
            if not any(re.fullmatch(pattern, v) if pattern else v == label for v in values):
                continue
            x, y, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds")))
            if right > x and bottom > y:
                matches.append(((x + right) // 2, (y + bottom) // 2))
        if matches:
            print("Found", label, matches)
            return min(matches, key=lambda p: abs(p[1] - near[1])) if near else matches[0]
    raise AssertionError("Missing " + label)


def tap(point):
    shell("input", "tap", *map(str, point))


def launch(build):
    info = shell("dumpsys", "package", PACKAGE)
    assert f"versionCode=10{build} " in info
    print("Launching", build, shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                                   "-c", "android.intent.category.LAUNCHER", "-n",
                                   PACKAGE + "/com.habitbeads.app.MainActivity"))
    find("Habit Beads")


def bead(count):
    return find(f"{NAME} today with {count} beads",
                rf"{NAME} on {today}: {count} beads\..*")


def summary():
    tap(find("Options"))
    tap(find("Show last 7 days"))
    name = find(NAME)
    day = find("1 day")
    assert abs(day[1] - name[1]) < 110
    return name


if __name__ == "__main__":
    assert adb("emu", "avd", "name").decode().splitlines()[0].strip() == "portraitSmoke"
    assert not shell("pm", "list", "packages", PACKAGE), "Requires a clean emulator"
    OUT.mkdir(exist_ok=True)
    try:
        print(adb("install", "43.apk"))
        launch(43)
        find("Today", r"Today, .*")
        today = shell("date", "+%a_%d").replace("_0", " ").replace("_", " ")
        tap(find("Add habit"))
        tap(find("android.widget.EditText"))
        shell("input", "text", NAME)
        find(NAME)
        tap(find("Add"))
        tap(bead(0))
        tap(bead(1))
        bead(2)
        row = summary()
        button = find("Set goal", near=row)
        assert abs(button[1] - row[1]) < 90
        tap(button)
        tap(find("3 days"))
        find("Goal 3 days")
        tap(find("Done"))
        bead(2)
        shell("am", "force-stop", PACKAGE)
        print("In-place update", adb("install", "-r", "48.apk"))
        launch(48)
        bead(2)
        row = summary()
        assert abs(find("Goal 3 days")[1] - row[1]) < 90
        screenshot("48-upgraded")
        tap(find("Hide last 7 days"))
        version = "v0.1.0-portrait.1048 · Build 1048"
        find(version)
        tap(find("Erase all habits and restore defaults…"))
        find("Erase all habits and restore defaults?")
        cancel = find("Cancel")
        screenshot("48-confirmation")
        tap(cancel)
        bead(2)
        shell("am", "force-stop", PACKAGE)
        launch(48)
        bead(2)
        row = summary()
        assert abs(find("Goal 3 days")[1] - row[1]) < 90
        screenshot("48-after-cancel")
        print("PASS: upgrade, version, Cancel, restart, two beads on one day and 3-day goal")
        shell("am", "force-stop", PACKAGE)
        shell("wm", "density", "300")
        shell("settings", "put", "system", "font_scale", "1.3")
        time.sleep(2)
        launch(48)
        tap(find("Options"))
        for label in ("Linen", "Mist", "Sage", "Dusk"):
            find(label)
        screenshot("48-palette")
        print("PASS: four palette labels in accessibility tree at 576dp and 1.3 font scale")
    except Exception:
        screenshot("failure")
        raise
