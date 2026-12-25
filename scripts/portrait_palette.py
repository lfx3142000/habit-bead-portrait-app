"""Palette regression for the disposable API 33 portraitSmoke emulator only."""
import base64
import io
import re
import time
from PIL import Image
from portrait_smoke import PACKAGE, OUT, adb, shell, screenshot, find, tap

colors = {"Linen": "4F7E8A", "Mist": "4E7F92", "Sage": "5E7D5B", "Dusk": "756A86"}


def capture(name, choice, center):
    screenshot(name)
    image = Image.open(OUT / (name + ".png")).convert("RGB")
    assert image.size == (1080, 2400)
    x, y = center
    region = image.crop((x - 90, y - 50, x + 90, y + 50))
    count = list(region.getdata()).count(tuple(bytes.fromhex(colors[choice])))
    print(name, choice, "primary pixels", count)
    preview = io.BytesIO()
    image.resize((360, 800)).quantize(32).save(preview, "PNG")
    print("Preview", name, base64.b64encode(preview.getvalue()).decode())
    assert count > 6000


def check(scale):
    shell("am", "force-stop", PACKAGE)
    shell("settings", "put", "system", "font_scale", scale)
    time.sleep(2)
    size = shell("wm", "size")
    density = shell("wm", "density")
    config = shell("am", "get-config").splitlines()[0]
    print(size, density, config, "font", shell("settings", "get", "system", "font_scale"))
    assert size.endswith("1080x2400") and density.endswith("480")
    assert "-w360dp-" in config and "-port-" in config
    assert float(shell("settings", "get", "system", "font_scale")) == float(scale)
    print(shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-n",
                PACKAGE + "/com.habitbeads.app.MainActivity"))
    find("Habit Beads")
    tap(find("Options"))
    points = {label: find(label) for label in colors}
    assert len(set(points.values())) == 4
    capture(scale + "-initial", "Linen", points["Linen"])
    for choice in ("Mist", "Sage", "Dusk"):
        tap(points[choice])
        time.sleep(1)
        capture(scale + "-" + choice, choice, points[choice])
    tap(find("Done"))
    tap(find("Options"))
    capture(scale + "-reopened", "Dusk", find("Dusk"))
    tap(find("Show last 7 days"))
    time.sleep(1)
    shell("input", "swipe", "540", "1580", "540", "550", "350")
    time.sleep(1)
    screenshot(scale + "-scroll")
    find("Build")
    tap(find("Done"))
    tap(find("Options"))
    tap(find("Linen"))
    capture(scale + "-restored", "Linen", find("Linen"))
    tap(find("Done"))
    find("Habit Beads")
    print("PASS palette", scale)


assert adb("emu", "avd", "name").decode().splitlines()[0].strip() == "portraitSmoke"
assert not shell("pm", "list", "packages", PACKAGE)
OUT.mkdir(exist_ok=True)
print(adb("install", "app/build/outputs/apk/debug/app-debug.apk"))
try:
    for scale in ("1.0", "1.3"):
        check(scale)
except Exception:
    screenshot("failure")
    raise
