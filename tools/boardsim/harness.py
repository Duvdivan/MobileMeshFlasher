"""Runs the tests in a file one after another against the app on the emulator, each on a fresh start."""
import os
import sys
import time
import traceback

import flows as f
import phone as p
from usbip import Bus

SHOTS = os.environ.get("SHOTS")            # a folder for a picture of the screen when a test fails


def check(ok, what):
    if not ok: raise AssertionError("not so: " + what)


class Test:
    def __init__(self, bus, files): self.bus, self.files, self.watch = bus, files, f.Watch(); p.helper = self.watch.help; bus.on_plug = lambda: setattr(self.watch, "plugged", time.time())

    def real(self, name):
        with open(os.path.join(self.files, name), "rb") as h: return h.read()

    def load(self, file, called, headline):
        """Gives the app a real firmware file under the name [called], waits until it shows, and returns the file's bytes."""
        f.give(f.put(os.path.join(self.files, file), called)); self.watch.until(headline)
        return self.real(file)


def run(where, names):
    files = sys.argv[1]
    wanted = sys.argv[2:] or names.split()
    bus = Bus(int(os.environ.get("SIM_PORT", 3240)), log=lambda *a: None)      # the port the agent in this emulator was given
    failed = 0
    for name in wanted:
        t = Test(bus, files); start = time.time()
        try: f.fresh()
        except AssertionError as e: sys.exit(f"  The app could not be started and tapped, so nothing was tested: {str(e)[:300]}")
        try:
            note = where[name](t)
            crash = p.crashes()
            check("FATAL" not in crash, "no crash:\n" + crash[-1500:])
            print(f"  ok    {name.replace('_', ' '):48s} {time.time() - start:5.1f} s  asked {len(t.watch.asked)}{', STACKED ' + str(t.watch.stacked) + ' ' + str(t.watch.asked) if t.watch.stacked else ''}{'  ' + note if note else ''}", flush=True)
        except Exception as e:
            failed += 1
            print(f"  FAIL  {name.replace('_', ' '):48s} {time.time() - start:5.1f} s\n        {str(e)[:1100]}", flush=True)
            if not isinstance(e, AssertionError): traceback.print_exc()
            if SHOTS: p.shot(os.path.join(SHOTS, name + ".png"))
        for d in list(bus.plugged): d.unplug()
        time.sleep(0.6)
    print(f"{len(wanted) - failed} of {len(wanted)} passed")
    sys.exit(1 if failed else 0)
