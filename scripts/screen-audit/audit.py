"""Runs Trupost on the emulator at many phones' and tablets' screen sizes and captures the main screens.

Each profile sets the emulator's screen (wm size / wm density, and font scale), opens the app fresh and walks
through: inbox, a conversation, compose, settings, masked addresses, privacy and security. Screenshots go to
OUT/<profile>/<screen>.png. Usage: python3 audit.py [profile-name ...]
"""
import os, re, subprocess, sys, time

DEV = "emulator-5554"
PKG = "io.github.gprot42.trupost.debug"
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "audit")  # screenshots, not committed

# name, width px, height px, density dpi, font scale. Densities are the makers' usual defaults, so the size in dp
# (what layout depends on) matches the real phone.
PROFILES = [
    ("galaxy-a07", 720, 1600, 300, 1.0),
    ("galaxy-a17", 1080, 2340, 450, 1.0),
    ("galaxy-a26", 1080, 2340, 450, 1.0),
    ("galaxy-a36", 1080, 2340, 450, 1.0),
    ("galaxy-a56", 1080, 2340, 450, 1.0),
    ("galaxy-s26", 1080, 2340, 450, 1.0),
    ("galaxy-s26-plus", 1440, 3120, 600, 1.0),
    ("galaxy-s26-ultra", 1440, 3120, 600, 1.0),
    ("galaxy-z-flip7", 1080, 2520, 450, 1.0),
    ("galaxy-z-fold7-cover", 1080, 2520, 450, 1.0),
    ("galaxy-z-fold7-open", 1968, 2184, 420, 1.0),
    ("redmi-a5", 720, 1640, 320, 1.0),
    ("redmi-15c", 720, 1600, 320, 1.0),
    ("redmi-note-15", 1080, 2400, 440, 1.0),
    ("redmi-note-15-pro", 1220, 2712, 480, 1.0),
    ("xiaomi-17", 1220, 2656, 480, 1.0),
    ("pixel-10", 1080, 2424, 420, 1.0),
    ("pixel-10-pro-xl", 1344, 2992, 480, 1.0),
    ("pixel-10a", 1080, 2424, 420, 1.0),
    ("oneplus-15", 1272, 2772, 480, 1.0),
    ("moto-g-2026", 720, 1604, 280, 1.0),
    ("oppo-a5", 720, 1604, 320, 1.0),
    ("vivo-y29", 720, 1608, 320, 1.0),
    ("honor-x9c", 1224, 2700, 480, 1.0),
    ("tecno-spark", 720, 1600, 320, 1.0),
    # Tablets, landscape and portrait.
    ("tab-a9-8in", 1340, 800, 213, 1.0),
    ("tab-a9plus", 1920, 1200, 240, 1.0),
    ("pixel-tablet", 2560, 1600, 320, 1.0),
    ("tablet-portrait", 1600, 2560, 320, 1.0),
    # Edge cases: the smallest common phone with large text, and a phone on its side.
    ("small-large-text", 720, 1600, 320, 1.3),
    ("small-largest-text", 720, 1600, 320, 2.0),
    ("phone-landscape", 2424, 1080, 420, 1.0),
]


def adb(*args, check=False):
    return subprocess.run(["adb", "-s", DEV, *args], capture_output=True, text=True, check=check).stdout


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    xml = adb("shell", "cat", "/sdcard/ui.xml")
    found = []
    for m in re.finditer(r'<node[^>]*?text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        label = m.group(1) or m.group(2)
        if label:
            x1, y1, x2, y2 = map(int, m.group(3, 4, 5, 6))
            found.append((label, (x1 + x2) // 2, (y1 + y2) // 2))
    return found


def tap(text, exact=False, scroll=0):
    for _ in range(scroll + 1):
        for label, x, y in nodes():
            if (label == text) if exact else (text.lower() in label.lower()):
                adb("shell", "input", "tap", str(x), str(y))
                time.sleep(1.5)
                return True
        if scroll:
            w, h = size()
            adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.75)), str(w // 2), str(int(h * 0.35)), "300")
            time.sleep(1)
    return False


def size():
    m = re.search(r"Override size: (\d+)x(\d+)", adb("shell", "wm", "size")) or re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size"))
    return int(m.group(1)), int(m.group(2))


def shot(folder, name):
    path = os.path.join(folder, name + ".png")
    with open(path, "wb") as f:
        f.write(subprocess.run(["adb", "-s", DEV, "exec-out", "screencap", "-p"], capture_output=True).stdout)


def back(times=1):
    for _ in range(times):
        adb("shell", "input", "keyevent", "4")
        time.sleep(0.8)


def launch():
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1")
    time.sleep(4)


def run(profile):
    name, w, h, dpi, font = profile
    folder = os.path.join(OUT, name)
    os.makedirs(folder, exist_ok=True)
    adb("shell", "wm", "size", f"{w}x{h}")
    adb("shell", "wm", "density", str(dpi))
    adb("shell", "settings", "put", "system", "font_scale", str(font))
    time.sleep(2)
    launch()
    shot(folder, "1-inbox")
    if tap("Photos from the crag"):
        time.sleep(2)
        shot(folder, "2-conversation")
        if w < h * 1.2 or w * 160 / dpi < 600:  # single pane: the conversation took the screen
            back()
    launch()
    if tap("Write a message"):
        time.sleep(1.5)
        shot(folder, "3-compose")
        back(2)
        if any(l == "Discard draft" for l, _, _ in nodes()):
            tap("Discard draft")
    launch()
    if tap("Settings", exact=True):
        shot(folder, "4-settings")
        if tap("Masked addresses", scroll=3):
            shot(folder, "5-masked")
            back()
        if tap("Privacy and security", scroll=3):
            shot(folder, "6-privacy")
            back()
    print(name, "done", flush=True)


def reset():
    adb("shell", "wm", "size", "reset")
    adb("shell", "wm", "density", "reset")
    adb("shell", "settings", "put", "system", "font_scale", "1.0")


if __name__ == "__main__":
    wanted = set(sys.argv[1:])
    try:
        for p in PROFILES:
            if not wanted or p[0] in wanted:
                run(p)
    finally:
        reset()
