import subprocess, time, re, sys, os, xml.etree.ElementTree as ET
ADB = r"C:\AndroidDev\sdk\platform-tools\adb.exe"
PKG = "com.healthmanager.app.debug"

def adb(*args, timeout=60):
    r = subprocess.run([ADB, *args], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout)
    return r.stdout

def dump():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    adb("pull", "/sdcard/ui.xml", r"D:\Users\nova\Desktop\安卓app\docs\_src\ui.xml")
    tree = ET.parse(r"D:\Users\nova\Desktop\安卓app\docs\_src\ui.xml")
    nodes = []
    for n in tree.iter("node"):
        t = n.attrib.get("text", "")
        d = n.attrib.get("content-desc", "")
        b = n.attrib.get("bounds", "")
        nodes.append((t, d, b, n.attrib.get("class", ""), n.attrib.get("clickable", "")))
    return nodes

def find(label, exact=False, nodes=None, idx=0):
    nodes = nodes or dump()
    matches = []
    for t, d, b, cls, clk in nodes:
        if (t == label or d == label) if exact else (label in t or label in d):
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b)
            if m:
                x1, y1, x2, y2 = map(int, m.groups())
                matches.append(((x1+x2)//2, (y1+y2)//2, t or d, b))
    if not matches:
        return None
    return matches[idx]

def tap(label, exact=False, idx=0, wait=1.2):
    nodes = dump()
    m = find(label, exact, nodes, idx)
    if not m:
        print("NOT FOUND:", label)
        print("VISIBLE:", [(t or d)[:20] for t, d, b, c, cl in nodes if (t or d)][:40])
        return False
    adb("shell", "input", "tap", str(m[0]), str(m[1]))
    time.sleep(wait)
    return True

def tapxy(x, y, wait=1.0):
    adb("shell", "input", "tap", str(x), str(y)); time.sleep(wait)

def text(s, wait=0.5):
    adb("shell", "input", "text", s.replace(" ", "%s")); time.sleep(wait)

def back(wait=1.0):
    adb("shell", "input", "keyevent", "4"); time.sleep(wait)

def shot(name):
    adb("shell", "screencap", "-p", "/sdcard/s.png")
    adb("pull", "/sdcard/s.png", rf"D:\Users\nova\Desktop\安卓app\docs\_src\rt_{name}.png")

def visible():
    return [(t or d) for t, d, b, c, cl in dump() if (t or d)]

def wait_for(label, timeout=8, exact=False):
    t0 = time.time()
    while time.time() - t0 < timeout:
        nodes = dump()
        if find(label, exact, nodes):
            return True
        time.sleep(0.6)
    return False


def adb_text(s, wait=0.5):
    adb("shell", "am", "broadcast", "-a", "ADB_INPUT_TEXT", "--es", "msg", s)
    time.sleep(wait)

def clear_text(wait=0.3):
    adb("shell", "am", "broadcast", "-a", "ADB_CLEAR_TEXT")
    time.sleep(wait)

def fill(x, y, value, wait=0.6, clear=True):
    tapxy(x, y, 0.4)
    if clear:
        adb("shell", "am", "broadcast", "-a", "ADB_CLEAR_TEXT"); time.sleep(0.2)
    adb_text(value)
    time.sleep(wait)
