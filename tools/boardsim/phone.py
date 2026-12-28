"""Drives the app on the emulator's screen, the way a person would: read what it says, tap, wait.

Needs UiServer running in the emulator (build_ui_server.sh), and ADB set to the path of adb. UI_PORT is the port it is
reached on, for a second emulator beside the first.
"""
import os
import re
import socket
import subprocess
import sys
import time

ADB = os.environ.get("ADB", "adb")
APP = "org.mobilemeshflasher.app"
UI_PORT = int(os.environ.get("UI_PORT", 9009))


def adb(*args, raw=False, timeout=150):
    out = subprocess.run([ADB, *args], capture_output=True, timeout=timeout, env=dict(os.environ, MSYS_NO_PATHCONV="1")).stdout
    return out if raw else out.decode("utf-8", "replace")


class Node:
    def __init__(self, line):
        f = (line.rstrip("\n").split("\t") + [""] * 13)[:13]
        self.layer = int(f[0]); self.box = tuple(map(int, f[1:5])); self.flags = f[5]
        self.cls, self.package, self.id = f[6].split(".")[-1], f[7], f[8].split("/")[-1]
        self.text, self.desc, self.hint, self.state = (x.replace("\\n", "\n").replace("\\\\", "\\") for x in f[9:13])

    enabled = property(lambda s: "e" in s.flags)
    checked = property(lambda s: "c" in s.flags)
    clickable = property(lambda s: "k" in s.flags)
    scrollable = property(lambda s: "s" in s.flags)
    selected = property(lambda s: "x" in s.flags)
    middle = property(lambda s: ((s.box[0] + s.box[2]) // 2, (s.box[1] + s.box[3]) // 2))
    height = property(lambda s: s.box[3] - s.box[1])


_link = None


def ask(command):
    """Sends one command to UiServer and returns its answer's lines."""
    global _link
    for attempt in range(3):
        try:
            if _link is None:
                s = socket.create_connection(("127.0.0.1", UI_PORT), 10); s.settimeout(20)
                _link = s.makefile("rw", encoding="utf-8", newline="\n")
            _link.write(command + "\n"); _link.flush()
            out = []
            while True:
                line = _link.readline()
                if not line: raise ConnectionError
                if line == ".\n": return out
                out.append(line)
        except (OSError, ConnectionError):
            _link = None; time.sleep(0.5)
    raise RuntimeError("UiServer is not answering: run build_ui_server.sh")


def screen():
    """Everything on the screen. On a computer busy with other work Android can fail to say; that is not an empty screen, so it is asked again."""
    end = time.time() + 15
    while True:
        nodes = [Node(l) for l in ask("dump") if l[0].isdigit()]
        if nodes or time.time() > end: return nodes
        time.sleep(0.3)


def words(nodes=None): return "\n".join(t for n in (screen() if nodes is None else nodes) for t in (n.text, n.desc) if t)


def find(pattern, nodes=None):
    """The front-most thing whose text, description or tag matches."""
    rx = re.compile(pattern, re.I | re.S)
    hits = [n for n in (screen() if nodes is None else nodes) if n.height > 0 and (rx.search(n.text) or rx.search(n.desc) or n.id == pattern)]
    return max(hits, key=lambda n: n.layer) if hits else None


def by(tag, nodes=None):
    """The thing the app marks with [tag], or None if it is not on screen."""
    return next((n for n in (screen() if nodes is None else nodes) if n.id == tag and n.height > 0), None)


helper = None            # deals with Android's own questions, which can come up at any moment; see flows.Watch.help


def _helped(nodes): return bool(helper and helper(nodes))


def tap_at(x, y): ask(f"tap {x} {y}")


def still(limit=5):
    """Waits until nothing on screen moves any more, which on a busy computer can take a while."""
    end, before = time.time() + limit, None
    while time.time() < end:
        now = [(n.id, n.text, n.box) for n in screen()]
        if now == before: return
        before = now; time.sleep(0.2)


def swipe(up=900, x=540, start=1650, ms=220): ask(f"swipe {x} {start} {x} {start - up} {ms}"); time.sleep(0.2); still()


def _in_reach(n, look):
    """Scrolls a little further if [n] only just shows at the bottom edge. What does not move is a bar that belongs there."""
    if n.middle[1] < 1980 or n.height > 60 and n.middle[1] < 2060: return n              # lower down, a page's own bar can cover most of it
    swipe(500)
    return look() or n


def tap(pattern, wait=20, scroll=True):
    """Taps the first thing that matches, scrolling down to look for it if need be."""
    end = time.time() + wait
    last = None
    while True:
        nodes = screen()
        if _helped(nodes): continue
        n = find(pattern, nodes)
        if n:
            settled = find(pattern)                      # it may still be sliding into place
            if settled and settled.box == n.box:
                if scroll: n = _in_reach(n, lambda: find(pattern))
                tap_at(*n.middle); time.sleep(0.25)
                return n
            time.sleep(0.1); continue
        if time.time() > end: raise AssertionError(f"nothing on screen matches {pattern!r}. On screen:\n{words(nodes)}")
        seen = words(nodes)
        if scroll and seen != last and any(k.scrollable for k in nodes): swipe()
        else: time.sleep(0.15)
        last = seen


def press(tag, wait=20, scroll=False):
    """Taps the thing the app marks with [tag], once it has stopped moving."""
    end = time.time() + wait
    while True:
        nodes = screen(); n = by(tag, nodes)
        if _helped(nodes): continue
        if n:
            settled = by(tag)
            if settled and settled.box == n.box:
                if scroll: _in_reach(n, lambda: by(tag)); still(3); n = by(tag) or n              # a page can go on sliding for a while
                tap_at(*n.middle); time.sleep(0.25); return n
        if time.time() > end: raise AssertionError(f"nothing on screen is marked {tag!r}. On screen:\n{words(nodes)}")
        if scroll and not n: swipe()
        else: time.sleep(0.1)


def wait_for(pattern, timeout=12, never=None):
    """Waits until something on screen matches, and returns all the text on screen."""
    end = time.time() + timeout
    while True:
        nodes = screen()
        if _helped(nodes): continue
        text = words(nodes)
        if re.search(pattern, text, re.I | re.S): return text
        if never and re.search(never, text, re.I | re.S): raise AssertionError(f"saw {never!r} while waiting for {pattern!r}:\n{text}")
        if time.time() > end: raise AssertionError(f"waited {timeout}s for {pattern!r}. On screen:\n{text}")
        time.sleep(0.05)


def top():
    for _ in range(4): ask("swipe 540 700 540 2150 60")
    time.sleep(0.5)


def android_asks(nodes=None):
    """Android's own question about the USB device if it is showing, else None."""
    nodes = screen() if nodes is None else nodes
    return find(r"^(Open|Allow) Mobile Mesh Flasher", [n for n in nodes if n.package == "com.android.systemui"])


def shot(path):
    with open(path, "wb") as f: f.write(adb("exec-out", "screencap", "-p", raw=True))


def back(): adb("shell", "input", "keyevent", "4"); time.sleep(0.4)


def crashes(): return adb("logcat", "-d", "-s", "AndroidRuntime:E")


if __name__ == "__main__":
    print(words() if len(sys.argv) < 2 else globals()[sys.argv[1]](*sys.argv[2:]))
