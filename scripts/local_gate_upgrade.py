"""Local flag continuity only. Requires a fresh CI emulator with no app installed."""
import hashlib
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from datetime import date, timedelta
from portrait_smoke import PACKAGE, OUT, adb, shell, find, tap, screenshot
from signed_upgrade import add, dump, habit, installed, launch, prefs


def fixture(paid):
    assert os.environ.get("GITHUB_ACTIONS") == "true"
    assert os.environ["ANDROID_SERIAL"] == "emulator-5554"
    assert adb("emu", "avd", "name").decode().splitlines()[0].strip() == "portraitSmoke"
    assert not shell("pm", "list", "packages", PACKAGE)
    assert hashlib.sha256(open("55.apk", "rb").read()).hexdigest() == (
        "416eb0730405b6a8d76900644b9f99469f3b24261893f61a43a5eb864833fe91")
    assert b"Success" in adb("install", "55.apk")
    uid = installed(1055)
    # Create only on a virgin installation, before its first launch.
    assert "shared_prefs" not in shell("run-as", PACKAGE, "ls").splitlines()
    shell("run-as", PACKAGE, "mkdir", "shared_prefs")
    root = ET.Element("map")
    ET.SubElement(root, "boolean", name="premium_unlocked", value=str(paid).lower())
    ET.SubElement(root, "int", name="fixture_sentinel", value="123")
    xml = ET.tostring(root, encoding="utf-8", xml_declaration=True)
    subprocess.run(["adb", "-s", "emulator-5554", "shell", "-T", "run-as", PACKAGE, "dd",
                    "of=shared_prefs/habit_beads_preferences.xml"], input=xml, check=True)
    assert prefs() == xml
    return uid, xml


def check(tag, original):
    data = dump(tag)
    assert prefs() == original
    print("PREFS MATCH", tag, hashlib.sha256(original).hexdigest())
    return data


def gate(paid, name):
    tap(habit(name))
    if paid:
        find("Custom color")
        find("Red slider label", r"Red \d+")
    else:
        find("Custom color requires premium")
    tap(find("Cancel"))
    tap(find("Add habit"))
    if paid:
        find("Custom color")
        tap(find("Cancel"))
    else:
        find("Unlock Habit Beads")
        find("Free includes up to 5 habits.")
        tap(find("Done"))
    tap(find("Options"))
    find("Unlimited habits and custom colors unlocked" if paid else "Free plan includes up to 5 habits")
    find("Custom colors unlocked" if paid else "Custom colors require premium")
    tap(find("Done"))
    print("GATE VERIFIED", "simulated" if paid else "free")


def custom(name):
    tap(find("Add habit"))
    tap(find("android.widget.EditText"))
    shell("input", "text", name)
    find(name)
    find("Custom color")
    find("Red slider label", r"Red \d+")
    nodes = ET.parse(OUT / "latest.xml").iter("node")
    sliders = [n for n in nodes if n.get("class") == "android.widget.SeekBar"]
    assert len(sliders) == 3
    x, y, right, bottom = map(int, re.findall(r"\d+", sliders[0].get("bounds")))
    tap((x + (right-x)//6, (y+bottom)//2))
    find("custom low red", r"Red [1-5]\d")
    label, = [n.get("text") for n in ET.parse(OUT / "latest.xml").iter("node")
              if re.fullmatch(r"Red [1-5]\d", n.get("text", ""))]
    red = int(label.split()[1])
    print("Selected red", name, red)
    tap(find("Add"))
    habit(name)
    return red


def reset(confirm):
    tap(find("Options"))
    tap(find("Erase all habits and restore defaults…"))
    find("Erase all habits and restore defaults?")
    tap(find("Erase all habits" if confirm else "Cancel"))
    time.sleep(1)


def test(paid):
    uid, original = fixture(paid)
    launch(360)
    find("Today", r"Today, .*")
    add("Fourth")
    add("Fifth")
    if paid:
        sixth_red = custom("Sixth")
    size = 6 if paid else 5
    name = "Sixth" if paid else "Fifth"
    today = date.fromisoformat(shell("date", "+%F"))
    for day, count in [(today, 0), (today, 1), (today - timedelta(days=1), 0)]:
        tap(find("date cell", rf"{name} on {day.strftime('%a %-d')}: {count} beads\..*"))
    gate(paid, name)
    screenshot("v1")
    before = check("v1", original)
    assert before["version"] == 1 and len(before["rows"]) == size
    if paid:
        assert (before["rows"][-1][3] >> 16) & 255 == sixth_red
        assert before["rows"][-1][3] != before["rows"][-2][3]
    assert [(i, day, n) for i, day, n, _ in before["entries"]] == [
        (size, str(today - timedelta(days=1)), 1), (size, str(today), 2)]
    assert b"Success" in adb("install", "-r", "app/build/outputs/apk/debug/app-debug.apk")
    assert installed(1056) == uid
    assert prefs() == original
    launch(360)
    gate(paid, name)
    reset(False)
    habit(name)
    after = check("after-cancel", original)
    assert after["version"] == 2 and after["rows"] == before["rows"]
    assert after["entries"] == before["entries"]
    assert after["settings"] == [(1, "Warm", 0, 1, 1, 1)]
    assert not any(after["goals"].values())
    launch(360)
    gate(paid, name)
    screenshot("v2-cold")
    assert check("cold", original) == after
    print("PASS upgrade, gate, full history, color, cancel and cold start")
    launch(360)
    if paid:
        seventh_red = custom("Seventh")
        seventh = check("seventh", original)
        assert len(seventh["rows"]) == 7 and seventh["entries"] == before["entries"]
        # Different layout bounds can map the same fractional tap to different red values.
        assert seventh["rows"][:6] == before["rows"]
        assert (seventh["rows"][-1][3] >> 16) & 255 == seventh_red
        assert (seventh["rows"][-1][3] & 0xff00ffff) == (before["rows"][-1][3] & 0xff00ffff)
        launch(360)
    reset(True)
    habit("Stretch")
    cleared = check("reset", original)
    assert len(cleared["rows"]) == 3 and min(cleared["goals"]) > size
    assert not cleared["entries"] and not any(cleared["goals"].values())
    launch(360)
    add("NewFour")
    add("NewFive")
    gate(paid, "NewFive")
    if paid:
        reset_red = custom("NewSix")
    final = check("post-reset", original)
    assert len(final["rows"]) == size
    if paid:
        assert (final["rows"][-1][3] >> 16) & 255 == reset_red
    print("PASS explicit disposable reset, relaunch and gate recheck", size)


if __name__ == "__main__":
    try:
        assert sys.argv[1] in ("free", "simulated")
        test(sys.argv[1] == "simulated")
    except Exception:
        screenshot("failure")
        raise
