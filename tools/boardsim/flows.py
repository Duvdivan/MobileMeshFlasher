"""Things a test does over and over: open the app, hand it a file, flash, and answer Android's questions."""
import re
import time

import phone as p

FOLDER = "/sdcard/Download/simfw/"


def fresh(notice=False):
    """The app as newly installed; its opening notice read, unless the test is about that."""
    # Home first: Android clears away the last test's task a second late otherwise, and takes the new process for its own.
    p.adb("shell", "input keyevent 3"); time.sleep(0.5); p.adb("shell", "am force-stop " + p.APP); time.sleep(0.5)
    p.adb("shell", "pm clear " + p.APP); p.adb("logcat", "-c")
    for attempt in range(3):                       # just after an install, Android can let a start go by
        p.adb("shell", f"am start -n {p.APP}/.MainActivity")
        try: p.wait_for("I understand", 12); break
        except AssertionError:
            if attempt == 2: raise
    if not notice: p.tap("^I understand$"); p.wait_for("STEP 1")


_sent = {}


def put(local, name=None):
    """Copies a file onto the emulator, where the app can be given it. Once is enough for each file and name."""
    name = name or re.split(r"[/\\]", local)[-1]
    if _sent.get(name, (None,))[0] != local:
        p.adb("shell", "mkdir -p " + FOLDER); p.adb("push", local, FOLDER + name)
        p.adb("shell", f"content call --uri content://media --method scan_file --arg {FOLDER}{name}")            # or Android's file chooser does not know it yet
        _sent[name] = (local, None)
    return name


def give(name, mime="application/octet-stream"):
    """Opens a file with the app, as tapping a finished download does."""
    local, number = _sent.get(name, (None, None))
    if number is None:
        row = p.adb("shell", f"content query --uri content://media/external/file --projection _id --where \"_data='/storage/emulated/0/Download/simfw/{name}'\"")
        found = re.search(r"_id=(\d+)", row)
        assert found, f"{name} is not in the media store: {row}"
        number = found[1]; _sent[name] = (local, number)
    p.adb("shell", f"su shell am start -a android.intent.action.VIEW -t {mime} -d content://media/external/file/{number} -n {p.APP}/.MainActivity --grant-read-uri-permission")


class Watch:
    """Watches the screen, answering what Android asks and noting it, until something appears."""

    def __init__(self, say=lambda *a: None): self.asked, self.stacked, self.say, self.always, self.plugged = [], 0, say, False, 0

    def _first_question(self):
        """Android asks about a board a moment after it is plugged in, and a person answers that before doing anything else."""
        while time.time() - self.plugged < 10 and not (self.always and self.asked):
            q = p.android_asks()
            if q: self._answer(q); break
            time.sleep(0.15)
        self.plugged = 0

    def until(self, pattern, timeout=60, never=None):
        self._first_question()
        end, look = time.time() + timeout, time.time() + 5
        while True:
            nodes = p.screen()
            q = p.android_asks(nodes)
            if q:
                self._answer(q); continue
            text = p.words(nodes)
            if re.search(pattern, text, re.I | re.S): return text
            if never and re.search(never, text, re.I | re.S): raise AssertionError(f"saw {never!r}:\n{text}")
            if time.time() > end: raise AssertionError(f"waited {timeout}s for {pattern!r}. On screen:\n{text}")
            if time.time() > look: look = time.time() + 5; assert "FATAL EXCEPTION" not in p.crashes(), f"the app crashed while waiting for {pattern!r}"
            time.sleep(0.2)


    def help(self, nodes):
        """Answers Android's question if it is up, and says whether it was."""
        q = p.android_asks(nodes)
        if q: self._answer(q)
        return bool(q)

    def _answer(self, q):
        """Says yes to Android's question, once, and waits for it to go."""
        time.sleep(0.35)                                       # it may still be sliding into place
        nodes = p.screen()
        if not (now := p.android_asks(nodes)): return
        self.plugged = 0; self.asked.append(now.text); self.say("Android asks:", now.text)
        tick = p.find("^Always open", nodes)
        if self.always and tick and not tick.checked: p.tap_at(*tick.middle); time.sleep(0.25)
        p.tap_at(*p.find("^OK$", nodes).middle)
        gone = time.time() + 4
        while time.time() < gone:
            time.sleep(0.15)
            after = p.android_asks()
            if after and after.text != now.text: self.stacked += 1; self.say("   ...with another question under it"); return
            if not after: break
        time.sleep(0.25)


def replug(watch, plug):
    """Plugs a board back in and deals with Android's question about it, which takes a moment to come."""
    plug()
    end = time.time() + 4
    while time.time() < end and not p.android_asks(): time.sleep(0.1)
    watch.until(".", 5)


def _until(action, done, tries=6, wait=3.0):
    """Android's file chooser goes on loading after it shows, and ignores taps meanwhile: repeats [action] until [done]."""
    for _ in range(tries):
        action(); end = time.time() + wait
        while time.time() < end:
            if done(): time.sleep(0.4); return
            time.sleep(0.2)
    raise AssertionError("Android's file chooser did not get there. On screen:\n" + p.words())


def _rows():
    """Shows files as a list rather than as pictures, so that more of them fit."""
    if p.find("^List view$"): p.tap("^List view$", scroll=False); time.sleep(0.8)


def _downloads():
    def go(): p.tap("Show roots", scroll=False); time.sleep(0.9); p.tap("^Downloads$", scroll=False)
    p.wait_for("Show roots", 10); time.sleep(0.8)
    if not p.find("^Files in Downloads$"): _until(go, lambda: p.find("^Files in Downloads$"))


def choose(name, *folders):
    """Picks a file in Android's file chooser, starting from its Downloads folder."""
    _downloads(); _rows()
    for folder in folders: _until(lambda: p.tap("^" + re.escape(folder) + "$"), lambda: any(n.text == folder and n.box[1] < 260 for n in p.screen()))          # it is the title now
    _until(lambda: p.tap("^" + re.escape(name) + "$"), lambda: not p.find("Show roots"))


def save_here(watch):
    """Accepts the name Android's file chooser suggests, in its Downloads folder."""
    _downloads(); _until(lambda: p.tap("^Save$", scroll=False), lambda: not p.find("Show roots"))


def flash(watch, timeout=60, expect="Done", erase=False, during=None):
    """Presses Flash, says yes, and waits for the run to end. Returns the closing screen's text and the seconds taken."""
    if erase:
        p.tap("Erase everything first")
        time.sleep(0.3)
    p.tap("^flash$|^Update bootloader$", scroll=False)
    p.wait_for("Are you sure")
    p.press("confirm")
    start = time.time()
    if during: during()
    text = watch.until(r"(^|\n)(Done|It did not work|Sent, but not confirmed)\n", timeout)
    assert re.search(rf"(^|\n){expect}\n", text), f"expected {expect!r}:\n{text}"
    took = time.time() - start
    p.still()                                                  # the buttons come a moment after the words
    return p.words(), took
