"""Files coming and going: Android's file chooser, saved settings, files opened from other apps, and odd cases.

usage: python test_files.py <folder of real firmware files> [name of one test]
"""
import json
import os
import re
import tempfile
import time
import zipfile

import flows as f
import phone as p
from boards import EspBoard, MeshCoreNode
from harness import check, run
from test_screens import connect, node, retype

RELEASE = "firmware-esp32s3-2.7.26.54e0d8d.zip"
V3 = "ESP32-S3__heltec_v3-merged.bin"


def _forget_saved():
    """Clears files these tests saved, from the folder and from the list Android keeps of it."""
    for x in p.adb("shell", "ls /sdcard/Download/*.meshconfig*.json 2>/dev/null").split("\n"):
        if x.strip(): p.adb("shell", f"rm '{x.strip()}'; su shell content call --uri content://media --method scan_file --arg '/storage/emulated/0/Download/{x.strip().split('/')[-1]}'")


def saved_settings_go_onto_the_next_node(t):
    first, b = node(t, name="Hilltop"); first.settings |= {"radio": "869.618,62.5,8,8", "tx": "20", "flood.max": "32", "owner.info": "ask at the hut", "path.hash.mode": "1"}
    t.watch.until("ESP32 board"); connect(t); _forget_saved()
    p.tap("^Save to a file$"); f.save_here(t.watch); t.watch.until("Saved to a file", 15)
    where = p.adb("shell", "ls /sdcard/Download/*.meshconfig.json").strip(); check(where.endswith("Hilltop.meshconfig.json"), "it is named after the node: " + where)
    saved = json.loads(p.adb("shell", f"cat '{where}'")); text = json.dumps(saved)
    check(first.private_key not in text and first.fixed["public.key"] not in text and "password" not in {k for k in saved["settings"] if saved["settings"][k]} - {"guest.password"}, "no keys and no admin password in it")

    b.unplug(); p.wait_for("The board was unplugged"); bare = MeshCoreNode(board="Heltec V3", name="New"); bare.fixed["public.key"] = "B2" * 32
    f.replug(t.watch, EspBoard(t.bus, "ESP32-S3", 8, "cp210x", bare).plug); p.press("connect"); t.watch.until("1-byte path hash", 40); p.tap("^Keep 1 byte$")
    p.tap("^Load a file$"); f.choose("Hilltop.meshconfig.json"); text = t.watch.until("Settings loaded", 15); check("6 settings differ" in text and "The name came from the file too" in text, "it says what differs"); p.tap("^OK$")
    check(not [c for c in bare.commands if c.startswith("set ")], "nothing is written yet"); p.press("review"); p.wait_for("Write to the node"); p.press("write"); t.watch.until("Restarted and read back", 60)
    check({k: bare.settings[k] for k in first.settings} == first.settings, "the second node now has the first one's settings"); check(bare.fixed["public.key"] == "B2" * 32, "and still its own identity")
    _forget_saved()


def a_new_identity_key(t):
    n, b = node(t); t.watch.until("ESP32 board"); connect(t); old = n.private_key
    p.tap("^Identity key$"); p.tap("Give it a new random key"); p.wait_for("Change the identity key"); check(n.private_key == old, "nothing has changed yet"); p.tap("^Change it$")
    text = t.watch.until("Identity key changed", 20); check(n.private_key != old and n.fixed["public.key"] in text.replace("\n", ""), "the node has a new key, and its new public key is shown")
    p.tap("^Restart now$"); t.watch.until("Restarted and read back", 40); check("reboot" in n.commands, "restarted")
    p.tap("^Identity key$"); p.tap("Show its key"); p.tap("^Show$"); text = t.watch.until("private key", 20); check(n.private_key.lower() in text.replace("\n", "").lower(), "the key can be shown, to back it up"); p.tap("^Close$")
    p.swipe(3000); p.swipe(3000); p.tap("^Log$"); check(n.private_key.lower() not in p.words().replace("\n", "").lower(), "and is not in the log")


def three_files_added_by_hand(t):
    b = EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshCoreNode()).plug(); t.watch.until("ESP32 board")
    names = ["firmware-heltec-v3-2.7.26.54e0d8d.factory.bin", "mt-esp32s3-ota.bin", "littlefs-heltec-v3-2.7.26.54e0d8d.bin"]
    with zipfile.ZipFile(os.path.join(t.files, RELEASE)) as z: held = {x: z.read(x) for x in names}
    for x in names:
        with open(os.path.join(tempfile.gettempdir(), x), "wb") as h: h.write(held[x])
        f.put(os.path.join(tempfile.gettempdir(), x))
    f.give(names[0]); t.watch.until("Heltec v3"); p.tap("^Advanced$")
    for x in names[1:]: p.tap("^Add a file$"); f.choose(x, "simfw"); t.watch.until(re.escape(x.split("-2.7")[0]), 15)
    f.flash(t.watch, 90); at = {names[0]: 0, names[1]: 0x340000, names[2]: 0x670000}
    for x in names: check(bytes(b.flash[at[x]:at[x] + len(held[x])]) == held[x], f"{x} is at 0x{at[x]:X}")
    for x in names: os.remove(os.path.join(tempfile.gettempdir(), x))


def a_file_opened_from_another_app(t):
    n, b = node(t); t.watch.until("ESP32 board"); p.tap("^Console$"); p.wait_for("serial terminal")
    t.load(V3, "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater"); check("STEP 1" in p.words(), "the main screen comes up to show it")
    connect(t); retype("name", "Half typed"); f.give(f.put(os.path.join(t.files, V3), "Heltec_v3_room_server-v1.19.0-a292187-merged.bin")); time.sleep(1.5)
    check("Review 1 change" in p.words(), "settings being typed are not swept away"); p.back(); p.tap("^Leave$"); p.wait_for("Heltec v3 room server")


def a_file_that_is_not_firmware(t):
    b = EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshCoreNode()).plug(); t.watch.until("ESP32 board"); local = os.path.join(tempfile.gettempdir(), "holiday.bin")
    with open(local, "wb") as h: h.write(b"\xff\xd8\xff\xe0 not firmware " * 500)
    f.give(f.put(local)); p.wait_for("holiday.bin"); time.sleep(0.5); check(p.by("problem") and not p.by("flash").enabled, "it is refused, with a reason"); os.remove(local)


def two_boards_at_once(t):
    a = EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshCoreNode()).plug(); t.watch.until("ESP32 board"); t.load(V3, "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater"); check(p.by("flash").enabled, "one is fine")
    other = EspBoard(t.bus, "ESP32-S3", 16, "native", MeshCoreNode()); f.replug(t.watch, other.plug); p.wait_for("2 boards are plugged in"); check(not p.by("flash").enabled, "two are one too many")
    other.unplug(); time.sleep(1.5); check("2 boards" not in p.words() and p.by("flash").enabled, "and one is fine again")


if __name__ == "__main__": run(globals(), "saved_settings_go_onto_the_next_node a_new_identity_key three_files_added_by_hand a_file_opened_from_another_app a_file_that_is_not_firmware two_boards_at_once")
