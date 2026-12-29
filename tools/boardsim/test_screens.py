"""Node settings, the console, the identification guide, release zips, and leaving the app part-way.

usage: python test_screens.py <folder of real firmware files> [name of one test]
"""
import json
import os
import re
import tempfile
import time
import zipfile

import flows as f
import phone as p
from boards import ConduitSim, EagerlyDeafNode, EspBoard, MeshCoreCompanion, MeshCoreNode, MeshtasticNode, NrfBoard, ObserverNode, PicoBoard, PowerSaverNode, ReportingNode, pb_get
from harness import SHOTS, check, run


def node(t, **more):
    n = MeshCoreNode(board="Heltec V3", **more)
    return n, EspBoard(t.bus, "ESP32-S3", 8, "cp210x", n).plug()


def connect(t, keep=True):
    t.watch.until("STEP 1"); p.tap("^Node settings$"); p.tap("^Connect$"); t.watch.until("uses a 1-byte path hash|Review|Load a file|First, its radio settings", 40)
    if keep and p.find("Keep 1 byte"): p.tap("^Keep 1 byte$"); time.sleep(0.3)


def scroll_to(pattern):
    """Scrolls down from the top until something on screen matches."""
    p.top()
    for _ in range(14):
        if p.find(pattern): return
        p.swipe(700)
    raise AssertionError(f"{pattern!r} is nowhere on the page")


def retype(field, text):
    """Replaces what is in a field."""
    def box():
        """The part that is typed in: what is marked has its name and a hint around it."""
        for _ in range(8):                                                        # the page moves when the keyboard comes and goes
            nodes = p.screen(); whole = p.by(field, nodes)
            edit = whole and next((n for n in nodes if n.cls == "EditText" and whole.box[1] <= n.middle[1] <= whole.box[3] and whole.box[0] <= n.middle[0] <= whole.box[2]), None)
            if edit: return edit
            time.sleep(0.25)
    p.press(field, scroll=True); time.sleep(0.3); b = box(); check(b is not None, f"{field} can be typed in"); p.tap_at(*b.middle); time.sleep(0.25)
    for _ in range(2): p.adb("shell", "input keyevent --longpress 123; input keyevent " + " ".join(["67"] * 34))
    if text: p.adb("shell", "input text " + text.replace(" ", "%s")); time.sleep(0.3)
    p.adb("shell", "input keyevent 111"); time.sleep(0.3)
    if "mInputShown=true" in p.adb("shell", "dumpsys input_method"): p.back()               # the keyboard for numbers does not go by itself
    p.still(3); held = box(); check(held is None or text.lower() in held.text.lower(), f"{text!r} was typed into {field}, which holds {held and held.text!r}")


# ---- node settings ----

def settings_are_read_changed_and_read_back(t):
    n, b = node(t); t.watch.until("ESP32 board"); connect(t)
    text = p.words(); check("Sim Repeater" in text and "v1.14.1" in text and "Heltec V3" in text, "the node is described")
    retype("name", "Hilltop 1"); p.wait_for("Review 1 change")
    p.tap("Review 1 change", scroll=False); text = p.wait_for("Write to the node"); check("was Sim Repeater" in text and "Hilltop 1" in text, "old and new are shown"); check("Not needed" in text, "no restart needed")
    p.press("write"); t.watch.until("Written and read back", 20)
    check(n.settings["name"] == "Hilltop 1", "the node has the new name"); check([c for c in n.commands if c.startswith("set ")] == ["set name Hilltop 1"], "and nothing else was written")
    check("get prv.key" not in n.commands, "its private key was never asked for")


def a_radio_preset_and_a_restart(t):
    n, b = node(t); t.watch.until("ESP32 board"); connect(t)
    p.tap("Choose a regional preset"); p.wait_for("Radio presets"); p.press("search"); p.adb("shell", "input text EU/UK"); time.sleep(0.5); p.tap(r"^EU/UK \(Narrow\)$", scroll=False)
    text = p.wait_for("Review 1 change"); p.tap("Review 1 change", scroll=False); text = p.wait_for("Write to the node")
    check("869.618,62.5,8,8" in text and "needs it" in text, "the radio change is spelled out, restart included")
    p.press("write"); t.watch.until("Restarted and read back", 40); check(n.settings["radio"] == "869.618,62.5,8,8" and "reboot" in n.commands, "written, restarted")


def a_mesh_on_spreading_factor_ten(t):
    n, b = node(t); n.settings["radio"] = "915.7999878,250.0,10,5"; t.watch.until("ESP32 board"); connect(t); scroll_to("Spreading factor: SF"); check(p.find("Spreading factor: SF10"), "SF10 is shown as SF10"); check(not p.by("review"), "and nothing counts as changed")
    p.tap("Choose a regional preset"); p.wait_for("Radio presets"); p.press("search"); p.adb("shell", "input text Costa"); time.sleep(0.5); p.tap("^Costa Rica$", scroll=False); p.wait_for("Review 1 change"); p.tap("Undo", scroll=False); time.sleep(0.4); scroll_to("Spreading factor: SF"); check(p.find("Spreading factor: SF10"), "nor after going back to it")


def the_path_hash_is_advised_and_changed_with_one_tap(t):
    n, b = node(t); t.watch.until("ESP32 board"); connect(t, keep=False)
    text = p.wait_for("uses a 1-byte path hash"); check("does not limit what the node passes on" in text, "it explains that nothing is lost")
    p.tap("^Use 2 bytes$"); t.watch.until("Written and read back", 20); check(n.settings["path.hash.mode"] == "1", "changed"); check("1-byte path hash" not in p.words(), "and not asked again")


def a_refused_setting_stays_in_the_form(t):
    n, b = node(t); t.watch.until("ESP32 board"); connect(t)
    real = n.answer; n.answer = lambda c: "Error, name too odd" if c.startswith("set name") else real(c)
    retype("name", "Odd"); p.tap("Review 1 change", scroll=False); p.press("write")
    text = t.watch.until("Some settings were refused", 20); check("name too odd" in text, "the node's reason is shown"); p.tap("^OK$"); check("Review 1 change" in p.words(), "what was typed is still there")


def turning_the_phone_keeps_what_was_typed(t):
    n, b = node(t); t.watch.until("ESP32 board"); connect(t); retype("name", "Half typed")
    for turned in (1, 0):
        p.adb("shell", f"settings put system accelerometer_rotation 0; settings put system user_rotation {turned}"); time.sleep(1.5)
        text = p.wait_for("Half typed", 25); check("Review 1 change" in text, "what was typed is still there, and still one change")
    p.back(); p.wait_for("Leave without writing"); p.tap("^Stay$")


def a_board_pulled_out_is_noticed(t):
    n, b = node(t); t.watch.until("ESP32 board"); connect(t); retype("name", "Half typed"); b.unplug(); text = p.wait_for("The board was unplugged", 8)
    check("What you typed is kept" in text, "what was typed is safe"); f.replug(t.watch, b.plug); p.press("connect"); t.watch.until("Review 1 change", 40); check("Half typed" in p.words(), "and still there once the same node is back")
    p.tap("Read the settings again", scroll=False); t.watch.until("Connected|Sim Repeater", 20); time.sleep(2); check("Review 1 change" in p.words(), "reading again keeps it too")


def other_firmware_is_named(t):
    b = EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshCoreCompanion("Heltec V3", "v1.19.0")).plug(); t.watch.until("ESP32 board")
    p.tap("^Node settings$"); p.tap("^Connect$"); text = t.watch.until("companion firmware", 40); check("Heltec V3, v1.19.0" in text and "MeshCore app" in text, "a companion is recognised, and where to set it up")
    b.unplug(); time.sleep(1); f.replug(t.watch, EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshtasticNode()).plug)
    p.press("connect", scroll=True); text = t.watch.until("running Meshtastic", 40); check("Meshtastic app" in text, "so is Meshtastic")


def a_board_that_only_talks_when_asked_to(t):
    """Station G2 and others stay silent until the phone raises DTR."""
    EspBoard(t.bus, "ESP32-S3", 16, "firmware", MeshCoreNode(board="Station G2", name="Tower")).plug(); t.watch.until("Station G2"); connect(t); check("Tower" in p.words(), "its settings are read")


def a_new_node_is_taken_through_its_first_steps(t):
    n, b = node(t, name="Heltec Repeater"); n.settings["radio"] = "869.6179810,62.5,8,8"; t.watch.until("ESP32 board"); connect(t, keep=False)
    text = p.wait_for("First, its radio settings"); check("869.618 MHz" in text and "1-byte" not in text, "the radio settings come first"); p.shot(os.path.join(SHOTS, "new-1.png"))
    p.press("choosePreset"); p.wait_for("Radio presets"); p.press("search"); p.adb("shell", "input text Cana"); time.sleep(0.5); p.tap("^Canada$", scroll=False)
    p.wait_for("uses a 1-byte path hash"); check(not [c for c in n.commands if c.startswith("set ")], "nothing is written yet"); p.tap("^Use 3 bytes$"); text = p.wait_for("Review 2 changes")
    check("No admin password set yet" in text, "then the password is pointed out"); p.shot(os.path.join(SHOTS, "new-2.png")); p.tap("^Access$"); time.sleep(0.6); p.top(); p.press("passwordNote"); time.sleep(1.6); text = p.words(); check("which every new node starts with" in text, "and tapping that goes to it"); p.shot(os.path.join(SHOTS, "new-3.png"))
    p.press("review"); check("still the one every new node starts with" in p.wait_for("Write to the node"), "a last reminder"); p.tap("^Cancel$")
    retype("password", "hill7top"); p.wait_for("Review 3 changes"); check(not p.by("passwordNote"), "no longer asked for"); p.press("review"); p.wait_for("Write to the node"); p.press("write"); t.watch.until("Restarted and read back", 40)
    check((n.settings["radio"], n.settings["path.hash.mode"], n.password) == ("910.525,62.5,7,5", "2", "hill7top"), "all three written in one go")
    text = p.words(); check("First, its radio" not in text and "No admin password" not in text and "1-byte" not in text, "and nothing is asked again")
    p.back(); connect(t, keep=False); time.sleep(0.5); text = p.words(); check("First, its radio" not in text and "No admin password" not in text, "nor the next time")


def a_node_in_use_is_not_taken_for_a_new_one(t):
    n, b = node(t); t.watch.until("ESP32 board"); connect(t, keep=False); text = p.wait_for("uses a 1-byte path hash"); check("First, its radio" not in text, "no question about its radio"); p.tap("^Keep 1 byte$"); time.sleep(0.3); check("No admin password" not in p.words(), "nor about its password")


def an_nrf52_node(t):
    n = MeshCoreNode(board="RAK 4631", name="Ridge"); NrfBoard(t.bus, n).plug(); t.watch.until("RAK4631 or RAK3401"); p.tap("^RAK4631$", scroll=False); connect(t); check("Ridge" in p.words(), "its settings are read")


def broker(search, pattern):
    """Picks a broker from the list of them."""
    p.wait_for("The brokers this node's firmware knows"); p.press("search"); p.adb("shell", "input text " + search); time.sleep(0.5); p.tap(pattern, scroll=False); time.sleep(0.4)


def a_broker_is_looked_into_and_changed(t):
    n = ObserverNode(name="Barn roof"); n.own |= {"wifi.ssid": "Barn", "wifi.pwd": "correct horse", "mqtt.iata": "DEN", "mqtt2.preset": "meshomatic"}
    n.trouble = {"meshomatic": "disc, dc:4, first_disc:120s, refused: not authorized (5), 12s ago, cf:4"}
    EspBoard(t.bus, "ESP32-S3", 8, "cp210x", n).plug(); t.watch.until("ESP32 board"); connect(t); time.sleep(3); p.tap("Check its connections again"); p.wait_for("192.168.1.23")
    p.press("details2", scroll=True); time.sleep(0.6); text = p.words()
    check("MeshOMatic" in text and "wss://us-east.meshomatic.net:443/mqtt" in text, "the broker is named, with its address"); check("refused: not authorized" in text, "and why it is not connected")
    check("Signed with the node's own key" in text, "how it logs in is said"); p.shot(os.path.join(SHOTS, "broker-details.png"))
    p.press("mqtt3.preset", scroll=True); p.wait_for("The brokers this node's firmware knows"); p.press("search"); p.adb("shell", "input text meshom"); time.sleep(0.6); check("Already your broker 2" in p.words(), "a broker cannot be picked twice"); p.back(); time.sleep(0.4)
    if p.find("The brokers this node's firmware knows"): p.back()
    p.press("customise2", scroll=True); time.sleep(0.6); check(p.by("review"), "its details can be changed")
    retype("mqtt2.audience", "map.meshomatic.net"); p.press("review"); text = p.wait_for("Write to the node"); check("map.meshomatic.net" in text and "Another, by its address" in text, "the change is spelled out"); p.press("write"); t.watch.until("Written and read back", 30)
    check([n.own[f"mqtt2.{k}"] for k in ("preset", "server", "audience")] == ["custom", "wss://us-east.meshomatic.net:443/mqtt", "map.meshomatic.net"], "the node has it")


def an_observer_that_starts_slowly(t):
    """Seen on a real one: asked while it was starting, it echoed the app's question for Meshtastic, which was taken for an answer."""
    n = ObserverNode(name="Barn roof", boot=8.5, keeps=True); EspBoard(t.bus, "ESP32-S3", 8, "cp210x", n).plug(); t.watch.until("ESP32 board"); connect(t); check("Barn roof" in p.words(), "it is waited for when it is plugged in")
    n.boot = 14; retype("name", "Barn 2"); p.press("review"); p.wait_for("Write to the node"); p.tap("Restart the node afterwards"); p.press("write"); t.watch.until("Restarted and read back", 60, never="running Meshtastic|could not be read"); check("Barn 2" in p.words(), "and after a restart")


def an_observer_is_set_up(t):
    n = ObserverNode(name="Barn roof"); EspBoard(t.bus, "ESP32-S3", 8, "cp210x", n).plug(); t.watch.until("ESP32 board"); connect(t)
    check("Not on Wi-Fi" in p.words() and "has not been given a Wi-Fi network" in p.words(), "it says that nothing gets out yet, and why"); check(not [c for c in n.commands if "pwd" in c or "password" in c.replace("guest.password", "").replace("ro.password", "") or "token" in c], "no secret was asked for")
    retype("wifi.ssid", "Barn"); retype("wifi.pwd", "correct horse"); retype("mqtt.iata", "den"); p.press("mqtt3.preset", scroll=True); broker("mapper", "^MeshMapper$")
    p.tap("Save to a file") if p.find("Save to a file") else (p.top(), p.tap("Save to a file")); text = p.wait_for("Include the passwords"); check("Wi-Fi password" in text, "saving asks about what was typed"); p.back()
    p.press("review"); text = p.wait_for("Write to the node"); check("will be changed" in text and "correct horse" not in text and "DEN" in text, "the password is not shown again"); check("needs it" in text, "and a restart is advised")
    p.press("write"); t.watch.until("Restarted and read back", 60)
    check([n.own[k] for k in ("wifi.ssid", "wifi.pwd", "mqtt.iata", "mqtt3.preset")] == ["Barn", "correct horse", "DEN", "meshmapper"], "the node has it all")
    p.top(); time.sleep(2); p.tap("Check its connections again"); text = p.wait_for("reports are getting out"); check("192.168.1.23" in text and "MeshMapper" in text and "connected" in text, "and its reports get out")


def a_text_setting_can_be_cleared(t):
    n, b = node(t); n.settings["guest.password"] = "hello"; t.watch.until("ESP32 board"); connect(t); retype("guest.password", ""); p.tap("Review 1 change", scroll=False); check("cleared" in p.wait_for("Write to the node"), "it says so")
    p.press("write"); t.watch.until("Written and read back", 20); check(n.settings["guest.password"] == "", "the node has no guest password now")


def power_saving_is_set_up(t):
    n = PowerSaverNode(serial_sleeps=True, name="Hilltop"); EspBoard(t.bus, "ESP32-S3", 16, "cp210x", n).plug(); t.watch.until("ESP32 board"); connect(t)
    text = ""
    while "receiver asleep" not in text: p.swipe(); text = p.words()
    check("receiver asleep 73%" in text and "battery 4.01 V" in text, "how it is doing shows before the section is opened")
    p.tap("^Power$"); p.wait_for("asleep 73% of the time: listens 34 ms, sleeps 96 ms")
    p.press("radio.rxps", scroll=True); time.sleep(0.5); p.tap("^Most that is safe$", scroll=False)
    p.press("gps", scroll=True); p.wait_for("GPS wakes up"); p.press("gps.period", scroll=True); time.sleep(0.5); p.tap("^Every 6 h$", scroll=False)
    p.press("batcontrol", scroll=True); retype("battery.low", "3.2"); retype("reboot.interval", "48")
    p.press("review"); text = p.wait_for("Write to the node"); check("Most that is safe" in text and "Every 6 h" in text and "Stops repeating below 3.20 V, starts again at 3.50 V" in text, "every change is in words")
    p.press("write"); t.watch.until("Written and read back", 30)
    check((n.rx["level"], n.gps, n.period, n.battery, n.hours) == (8, "on", 21600, (3200, 3500), 48), f"the node has it all: {n.rx} {n.gps} {n.period} {n.battery} {n.hours}")
    p.press("powersaving", scroll=True) if p.by("powersaving") else (p.top(), p.tap("^Sleep between packets$")); p.press("review"); p.press("write"); t.watch.until("Written and read back", 30); check(n.powersaving == "off", "sleep can be turned off")
    p.top(); p.tap("^Sleep between packets$"); p.press("review"); p.press("write"); text = t.watch.until("Worth knowing", 30); check("within 5 minutes" in text, "and turning it on says that USB goes to sleep too")


def receiver_sleep_by_level_and_by_time(t):
    n = PowerSaverNode(); EspBoard(t.bus, "ESP32-S3", 16, "cp210x", n).plug(); t.watch.until("ESP32 board"); connect(t); p.tap("^Power$")
    p.press("radio.rxps", scroll=True); time.sleep(0.5); p.tap("^By level", scroll=False); p.tap("Catches preambles of: 16 symbols"); time.sleep(0.4); p.tap("^32 symbols$", scroll=False); time.sleep(0.4); p.swipe(500); p.wait_for("32 symbols sleeps longer, but misses nodes")
    p.press("review"); p.press("write"); t.watch.until("Written and read back", 30); check((n.rx["level"], n.rx["preamble"]) == (6, 32), "a level and a preamble")
    p.press("radio.rxps", scroll=True); time.sleep(0.5); p.tap("^Exact times", scroll=False); retype("rx.listen", "20"); retype("rx.sleep", "150.5")
    p.press("review"); check("Listens 20 ms, sleeps 150.5 ms" in p.wait_for("Write to the node"), "in milliseconds"); p.press("write"); t.watch.until("Written and read back", 30); check((n.rx["listen"], n.rx["sleep"]) == (20000, 150500), "exact times")


def plain_firmware_shows_no_power_extras(t):
    n, b = node(t); t.watch.until("ESP32 board"); connect(t); p.tap("^Power$"); text = p.wait_for("Sleep between packets"); check("Receiver sleep" not in text.split("Not offered by this firmware")[0] and "Low-battery cutoff" not in text.split("Not offered by this firmware")[0], "only what it has")


def a_key_that_starts_as_wished(t):
    n, b = node(t); t.watch.until("ESP32 board"); connect(t); before = n.fixed["public.key"]; p.tap("^Identity key$"); p.tap("^Make one that starts as you like$", scroll=False)
    p.press("keyWish"); p.adb("shell", "input text hello"); text = p.wait_for("only 0-9 and A-F"); check(not p.by("startSearch").enabled, "letters that cannot be are refused")
    p.adb("shell", "input keyevent " + " ".join(["67"] * 6)); p.adb("shell", "input text c0de"); p.wait_for("on this phone", 20); p.press("startSearch"); text = p.wait_for("Found one", 90)
    found = p.by("foundKey").text; check(found.startswith("C0DE") and len(found) == 64, "it starts as asked: " + found)
    p.press("useKey"); p.wait_for("Change the identity key"); p.tap("^Change it$", scroll=False); t.watch.until("Identity key changed", 20)
    key = n.private_key; check(len(key) == 128 and int(key[:2], 16) & 7 == 0 and int(key[62:64], 16) & 0xC0 == 0x40, "the node has a key of the form MeshCore uses"); check(n.fixed["public.key"] != before, "and a new identity")
    check(public_key(key) == found, "whose public key is the one that was shown")


def public_key(private):
    """The Ed25519 public key of an expanded private key, worked out here from the curve's definition alone."""
    q = 2 ** 255 - 19; d = -121665 * pow(121666, q - 2, q) % q
    def add(a, b):
        k = d * a[0] * b[0] * a[1] * b[1] % q
        return (a[0] * b[1] + b[0] * a[1]) * pow(1 + k, q - 2, q) % q, (a[1] * b[1] + a[0] * b[0]) * pow(1 - k, q - 2, q) % q
    point = (15112221349535400772501151409588531511454012693041857206046113283949847762202, 4 * pow(5, q - 2, q) % q); total = (0, 1)
    n = int.from_bytes(bytes.fromhex(private)[:32], "little")
    while n:
        if n & 1: total = add(total, point)
        point = add(point, point); n >>= 1
    return (total[1] | (total[0] & 1) << 255).to_bytes(32, "little").hex().upper()


def stopping_a_long_search(t):
    p.tap("^Node settings$"); p.tap("^Make a key$"); p.press("keyWish"); p.adb("shell", "input text 123456789a"); text = p.wait_for("on this phone, on average", 20); check("day" in text, "it says that would take days")
    p.press("startSearch"); p.wait_for("Looking for 123456789A"); time.sleep(3); text = p.words(); check("a second" in text and "on average" in text, "it shows how it is going"); p.press("stopSearch"); p.wait_for("Choose how the key starts"); p.back(); p.wait_for("Connect to a node")


# ---- going online ----

def nothing_goes_online_unasked(t):
    text = p.words(); check("Use at your own risk" in text, "the main screen")
    p.press("download", scroll=True); text = p.wait_for("Let the app use the internet"); check("GitHub" in text and "OpenStreetMap" in text and "Conduit's public key" in text and "Nothing else about you" in text, "it says what for, and with whom"); p.tap("^Not now$", scroll=False)
    check("STEP 1" in p.words() or "STEP 2" in p.words(), "no is no"); p.press("online", scroll=True); p.wait_for("Let the app use the internet"); p.press("allowOnline"); p.wait_for("For firmware, the map, and what you ask or send")
    p.press("online", scroll=True); p.wait_for("Off. Only firmware"); p.top(); p.press("download", scroll=True); p.wait_for("Let the app use the internet")          # taken back, so it asks again


def a_place_is_picked_on_the_map(t):
    """Typed coordinates and dragging work with no internet; the pictures need it, and are not looked at here."""
    n, b = node(t); t.watch.until("ESP32 board"); connect(t); p.press("pickOnMap", scroll=True); p.wait_for("Let the app use the internet"); p.press("allowOnline"); p.wait_for("Pick a place")
    p.press("findPlace"); p.adb("shell", "input text 48.85837,%s2.29448"); p.adb("shell", "input keyevent 66"); p.wait_for("48.85837, 2.29448"); p.press("usePlace"); text = p.wait_for("Review 2 changes"); check("48.85837" in text and "2.29448" in text, "the form has it")
    p.press("pickOnMap", scroll=True); p.wait_for("48.85837, 2.29448"); m = p.by("map"); x, y = m.middle; p.ask(f"swipe {x} {y} {x - 200} {y} 400"); time.sleep(1.5)
    east = re.search(r"([\d.]+), ([\d.]+)", p.words())[2]; check(float(east) > 2.2945, "dragging the map moves the pin: " + east); p.press("usePlace"); p.press("review"); p.press("write"); t.watch.until("Written and read back", 20)
    check(n.settings["lat"] == "48.85837" and n.settings["lon"] == str(float(east)), "and the node is told")


def where_i_am_now_asks_first(t):
    granted = lambda: "ACCESS_FINE_LOCATION: granted=true" in p.adb("shell", "dumpsys package " + p.APP) or "ACCESS_COARSE_LOCATION: granted=true" in p.adb("shell", "dumpsys package " + p.APP)
    asks = lambda: p.find("access this device.s location")
    p.adb("shell", "cmd location set-location-enabled true"); n, b = node(t); t.watch.until("ESP32 board"); connect(t); p.press("pickOnMap", scroll=True); p.wait_for("Let the app use the internet"); p.press("allowOnline"); p.wait_for("Pin is at"); time.sleep(3)
    check(not asks() and not granted(), "opening the map asks for nothing")
    p.press("whereNow"); p.wait_for("access this device.s location"); p.tap("Don.t allow", scroll=False); p.wait_for("nothing was looked up"); check(not granted(), "no is no, and the map goes on working")
    p.press("whereNow"); p.wait_for("access this device.s location"); p.tap("^While using the app$", scroll=False)
    spot = lambda: [float(v) for v in re.search(r"(-?[\d.]+), (-?[\d.]+)", p.words()).groups()]
    end = time.time() + 60                                       # a public landmark, sent as satellites would; the emulator first gives a place of its own
    while time.time() < end and max(abs(spot()[0] - 48.85837), abs(spot()[1] - 2.29448)) > 0.0005:
        for _ in range(3): p.adb("emu", "geo", "fix", "2.29448", "48.85837"); time.sleep(0.5)
        if p.by("whereNow") and "Finding out" not in p.words(): p.press("whereNow")
    text = p.wait_for("This is where you are, to within about"); check(max(abs(spot()[0] - 48.85837), abs(spot()[1] - 2.29448)) < 0.0005, f"the pin is there: {spot()}")
    if SHOTS: p.shot(os.path.join(SHOTS, "where.png"))
    m = p.by("map"); x, y = m.middle; p.ask(f"swipe {x} {y} {x - 200} {y} 400"); time.sleep(1); check("This is where you are" not in p.words(), "moved by hand, it no longer says so")
    p.adb("shell", "cmd location set-location-enabled false"); time.sleep(2)
    if p.find("Turn on location"): p.tap("^Close$", scroll=False)          # Android's own remark on that
    p.press("whereNow"); p.wait_for("Location is switched off"); p.adb("shell", "cmd location set-location-enabled true")


def observers_can_be_found(t):
    p.tap("^Node settings$"); text = p.wait_for("Connect to a node"); check("Flash observer firmware on an ESP32 board" in text, "how to get one is said before connecting"); p.back(); p.wait_for("STEP 1")
    n, b = node(t); t.watch.until("ESP32 board"); connect(t); p.press("getObserver", scroll=True); p.wait_for("Let the app use the internet"); p.press("allowOnline"); text = p.wait_for("Get the latest firmware"); check("report what they hear to MQTT brokers" in text, "it leads to the observer firmware")


# ---- a Meshtastic node that reports ----

def a_meshtastic_node_reports_to_a_map(t):
    n = ReportingNode(); EspBoard(t.bus, "ESP32-S3", 8, "cp210x", n).plug(); t.watch.until("ESP32 board"); p.tap("^Node settings$"); p.tap("^Connect$"); t.watch.until("Have it report to a map", 60); check("Meshtastic" in p.words(), "node settings says what the node is"); p.press("reportThis")
    text = t.watch.until("Test Node One", 30); check("2.7.26" in text and "Heltec V3" in text, "the node is read"); check(not p.by("review"), "nothing has changed yet")
    p.press("wifi", scroll=True); time.sleep(0.4); retype("ssid", "Barn"); retype("psk", "correct horse"); p.press("mqtt", scroll=True); time.sleep(0.4); p.press("server", scroll=True); time.sleep(0.4); p.tap("^Another server$", scroll=False); time.sleep(0.4)
    retype("address", "mqtt.example.org"); retype("user", "hill"); retype("password", "s3cret"); p.press("review"); text = p.wait_for("Something needs fixing first"); check("Choose a channel" in text, "a node that would report nothing is not written"); p.tap("^Back to the form$", scroll=False)
    p.press("channel0", scroll=True); time.sleep(0.3); p.press("onMap", scroll=True); time.sleep(0.3); p.shot(os.path.join(SHOTS, "report-form.png")); p.press("review"); text = p.wait_for("Write to the node"); p.shot(os.path.join(SHOTS, "report-review.png"))
    check("Its Bluetooth goes off" in text, "what Wi-Fi costs is said"); check("horse" not in text and "s3cret" not in text, "no password is shown"); p.press("write"); t.watch.until("Written and read back", 60)
    net, mqtt = n.setting(5, 4), n.setting(9, 1); check([pb_get(net, i) for i in (1, 3, 4)] == [1, b"Barn", b"correct horse"], "the node has its network"); check([pb_get(mqtt, i) for i in (1, 2, 3, 4, 10)] == [1, b"mqtt.example.org", b"hill", b"s3cret", 1] and pb_get(mqtt, 11, 3) == 1, "its server, and a place on the map")
    check(pb_get(n.channel(0), 2, 5) == 1 and not pb_get(n.channel(1), 2, 5), "and reports the one channel"); check(pb_get(net, 5) == b"ntp.example.org" and pb_get(mqtt, 11, 2) == 13 and pb_get(n.channel(0), 2, 2) == b"\x01", "what the app does not show is as it was"); check(n.saves == 1 and not n.wrong, "saved once")
    p.top(); time.sleep(1.5); p.tap("Check its connection again"); text = p.wait_for("reports are getting out", 20); check("192.168.1.23" in text, "and it gets out"); p.shot(os.path.join(SHOTS, "report-done.png"))
    p.tap("^Log$"); time.sleep(0.6); text = p.words(); check("Barn" not in text.split("Log")[-1] and "example.org" not in text.split("Log")[-1], "the log names neither network nor server")


def a_meshtastic_board_without_wifi_uses_a_phone(t):
    n = ReportingNode(wifi=False); NrfBoard(t.bus, n).plug(); t.watch.until("RAK4631 or RAK3401"); p.tap("^RAK4631$", scroll=False); p.tap("^Node settings$"); p.press("reporting", scroll=True); text = t.watch.until("Test Node One", 40); check("has no Wi-Fi" in text and not p.by("wifi"), "it says so, and offers none")
    p.press("mqtt", scroll=True); time.sleep(0.4); p.press("channel0", scroll=True); p.press("review"); text = p.wait_for("Write to the node"); check("Through a phone" in text, "the phone does it"); p.press("write"); t.watch.until("Written and read back", 60); check(pb_get(n.setting(9, 1), 9) == 1, "the node is set to")


def a_managed_meshtastic_node_is_left_alone(t):
    n = ReportingNode(managed=True); EspBoard(t.bus, "ESP32-S3", 8, "cp210x", n).plug(); t.watch.until("ESP32 board"); p.tap("^Node settings$"); p.press("reporting", scroll=True); text = t.watch.until("Test Node One", 40); check("Managed node" in text, "it says who is in charge"); p.press("wifi", scroll=True); time.sleep(0.4); check(not p.by("review"), "and nothing can be changed")


# ---- a MeshOMatic Conduit ----

def a_conduit_is_set_up_and_ready_to_claim(t):
    n = ConduitSim(stalls={"time ": 10}); b = EspBoard(t.bus, "ESP32-S3", 16, "native", n).plug(); t.watch.until("ESP32 board"); p.tap("^Node settings$"); p.tap("^Connect$"); text = t.watch.until("Set up this Conduit", 60); check("yet to be set up" in text, "node settings knows a new Conduit"); n.told = False; b.press_reset(); p.press("setUpConduit")
    t.watch.until("New: fill in", 90); p.press("write"); text = p.wait_for("Something needs filling in"); check("region" in text.lower() or "radio" in text.lower(), "an empty form is not written"); p.tap("^Back to the form$", scroll=False); check(not [c for c in n.commands if c.startswith("set ")], "and nothing has been sent"); p.shot(os.path.join(SHOTS, "conduit-form.png"))
    p.press("preset", scroll=True); time.sleep(0.6); p.tap("^(USA / Canada.*|Canada)$", scroll=True); time.sleep(0.4); retype("region", "den"); retype("name", "Garage"); retype("password", "hill7top"); retype("lat", "48.8584"); retype("lon", "2.2945"); retype("ssid", "Bran"); retype("psk", "wrong horse")
    p.press("write"); text = t.watch.until("cannot find that Wi-Fi", 120); check("Everything else is written" in text and n.settings["mqtt.iata"] == "DEN", "it is slow to answer and the network is mistyped: only the network is complained of"); retype("ssid", "Barn")
    p.press("write"); text = t.watch.until("did not let it in", 90); check("Everything else is written" in text, "a wrong Wi-Fi password is told apart"); check("horse" not in text.split("Wi-Fi password")[0], "and not repeated")
    retype("psk", "correct horse"); p.press("write"); text = t.watch.until("Last step: make it yours", 120); p.shot(os.path.join(SHOTS, "conduit-claim.png")); check("K7Q 2ZP" in text, "its code was caught while it started, and is shown"); check("192.168.1.57" in text and "Garage is online" in text, "it is online")
    check((n.settings["radio"], n.settings["mqtt.iata"], n.settings["name"], n.password, n.settings["mqtt.tx"]) == ("910.525,62.5,7,5", "DEN", "Garage", "hill7top", "on"), "it has everything"); check("reboot" in n.commands and not [c for c in n.commands if c.startswith("!!")], "it was restarted, and no secret was asked for")
    p.tap("^Log$"); time.sleep(0.6); text = p.words(); check("Written and read back: region code, radio settings" in text, "the log says what was written"); check(not any(x in text.split("Log")[-1] for x in ("Barn", "Bran", "horse", "hill7top", "48.8", "2.29", "K7Q")), "the log names no network, password, place or code")
    p.back(); p.wait_for("ESP32 board"); p.tap("^Node settings$"); p.tap("^Connect$"); t.watch.until("Load a file", 60); p.press("setUpConduit", scroll=True); t.watch.until("Write it and go online", 90); n.told = True; n.commands.clear(); p.press("write"); text = t.watch.until("Last step: make it yours", 150); check("K7Q 2ZP" in text, "the code is still known, though the board said it only once"); check("been on your account before" in text, "and it may have an owner already")
    p.top(); page = p.words(); p.swipe(700); page += p.words(); check("tap it to copy" in page and "Copy the code and open the site" in page, "it says that the code can be tapped, and that the button copies it as well"); p.shot(os.path.join(SHOTS, "conduit-claim-end.png"))
    p.top(); p.press("code", scroll=True); time.sleep(0.6); p.tap("^Back to its settings$"); time.sleep(0.6); p.press("name", scroll=True); time.sleep(0.6); p.adb("shell", "input", "keyevent", "279"); time.sleep(0.8); check("K7Q2ZP" in p.words(), "tapped, the code can be pasted")
    check(not [c for c in n.commands if c.startswith(("set ", "password ", "reboot", "wifi.reconnect"))], "with nothing changed, nothing was sent and it was not restarted")


def in_use(**more):
    """A Conduit that has been set up."""
    n = ConduitSim(**more); n.told = True; n.wifi_password = "correct horse"; n.settings |= {"mqtt.iata": "DEN", "wifi.ssid": "Barn", "name": "Garage", "radio": "910.525,62.5,7,5"}
    return n


def a_conduit_is_changed_as_a_repeater(t):
    n = in_use(); EspBoard(t.bus, "ESP32-S3", 16, "native", n).plug(); t.watch.until("ESP32 board"); p.tap("^Node settings$"); p.tap("^Connect$"); text = t.watch.until("Load a file", 60)
    check("MeshOMatic Conduit" in text and "Garage" in text, "it is named for what it is"); check("1-byte path hash" not in text and "First, its radio" not in text, "it is not taken for a new node, nor advised on what the site decides"); p.shot(os.path.join(SHOTS, "conduit-repeater.png"))
    scroll_to("^Routing"); p.tap("^Routing", scroll=True); time.sleep(0.6); page = p.words(); p.swipe(500); page += p.words(); check("Let MeshOMatic choose the path hash size" in page and "Path hash size" not in page.replace("path hash size", ""), "the site chooses its path hash size"); p.press("repeat", scroll=True); time.sleep(0.4)
    retype("flood.max", "12"); whole = p.words(); check("Broker" not in whole, "its brokers are not here"); p.tap("Review 2 changes", scroll=False); p.wait_for("Write to the node"); p.press("write"); t.watch.until("Written and read back", 40)
    check((n.settings["repeat"], n.settings["flood.max"]) == ("off", "12"), "the node has both"); check(not [c for c in n.commands if c.startswith(("set mqtt", "set wifi", "!!"))], "and nothing of its reporting was touched")
    p.top(); p.press("setUpConduit", scroll=True); t.watch.until("Write it and go online", 90); p.press("asRepeater", scroll=True); t.watch.until("Load a file", 60)


def a_conduit_that_falls_over_is_waited_for(t):
    """On a real board that was online, writing its settings again ended in the board leaving USB."""
    n = in_use(boot=2.0); b = EspBoard(t.bus, "ESP32-S3", 16, "firmware", n, usb_name="heltec_wifi_lora_32 v4 (16 MB FLASH, 2 MB PSRAM) - TinyUSB CDC").plug(); n.crash = lambda: b._replug("off"); n.falls_over = ["set mqtt.iata"]
    t.watch.until("ESP32 board"); p.tap("^Node settings$"); p.tap("^Connect$"); t.watch.until("Load a file", 60); p.press("setUpConduit", scroll=True); t.watch.until("Write it and go online", 90); retype("region", "co-east"); retype("name", "Barn roof")
    p.press("write"); text = t.watch.until("Barn roof is online", 120, never="connection was lost"); check((n.settings["mqtt.iata"], n.settings["name"]) == ("CO-EAST", "Barn roof"), "it has everything, though it went away part-way")
    p.tap("^Log$", scroll=True); time.sleep(0.6); text = p.words(); check("left USB, or restarted" in text and "Reset: Brownout" in text, "the log says what happened, and the board's reason"); check("CO-EAST" not in text and "Barn roof" not in text.split("Log")[-1], "and names nothing private")


def a_conduits_log_can_be_sent(t):
    """As far as the sending itself, for which it takes a code from someone's account on the site."""
    n = in_use(); EspBoard(t.bus, "ESP32-S3", 16, "native", n).plug(); t.watch.until("ESP32 board"); p.tap("^Node settings$"); p.tap("^Connect$"); t.watch.until("Load a file", 60); p.press("setUpConduit", scroll=True); t.watch.until("Write it and go online", 90); n.commands.clear()
    p.tap("^Log$", scroll=True); time.sleep(0.6); p.press("sendLog", scroll=True); text = p.wait_for("Let the app use the internet"); check("if you choose to send it" in text, "going online is asked first, and says so"); p.tap("^Not now$", scroll=False); time.sleep(0.6); check(p.by("sendNow") is None, "no is no")
    p.press("sendLog", scroll=True); p.wait_for("Let the app use the internet"); p.press("allowOnline"); text = p.wait_for("Send this log to MeshOMatic"); check("log of setting it up" in text and "Conduit's public key" in text, "it says what goes"); p.shot(os.path.join(SHOTS, "send-log.png"))
    p.press("sendNow"); p.wait_for("Fill in the upload code")
    def typed(what): p.press("uploadCode"); time.sleep(0.4); p.adb("shell", f"input keycombination 113 29; input keyevent 67; input text {what}"); time.sleep(0.4)
    typed("K7Q2ZP"); p.press("sendNow"); p.wait_for("eight letters and digits"); p.adb("shell", "input keycombination 113 29; input keycombination 113 31"); time.sleep(0.4); p.press("pasteCode"); p.wait_for("not an upload code")
    typed("k7qx2pmd"); p.adb("shell", "input keycombination 113 29; input keycombination 113 31; input keyevent 67"); time.sleep(0.4); p.press("pasteCode"); p.wait_for("K7QX-2PMD"); check(not n.commands, "and the Conduit has nothing to do with it")
    p.back(); time.sleep(0.6); p.by("sendNow") and p.tap("^Cancel$", scroll=False); time.sleep(0.4); check(p.by("sendNow") is None, "it can be left")


def a_deaf_board_is_woken(t):
    n = EagerlyDeafNode(deaf=True, boot=2.0); EspBoard(t.bus, "ESP32-S3", 16, "native", n).plug(); t.watch.until("ESP32 board"); p.tap("^Node settings$"); p.tap("^Connect$"); text = t.watch.until("Load a file|uses a 1-byte path hash|takes in nothing that", 90); check("takes in nothing that" not in text, "it was brought round, and read"); check(n.went_deaf == 0, "and not set off again")


# ---- console ----

def the_console(t):
    n, b = node(t); t.watch.until("ESP32 board"); p.tap("^Console$"); p.tap("^Connect$"); t.watch.until("Type a command", 20); time.sleep(1.2)
    p.tap("^ver$", scroll=False); p.wait_for("v1.14.1")
    p.press("command"); p.adb("shell", "input text get%sname"); p.adb("shell", "input keyevent 66"); p.wait_for("> Sim Repeater")
    b.say(b"\x1b[34mINFO \x1b[0m | coloured\r\n"); p.wait_for(r"INFO  \| coloured"); check("[34m" not in p.words(), "colour codes are left out")
    b.unplug(); p.wait_for("connection was lost", 8)


# ---- identification ----

def the_guide_reads_the_chip_and_hands_over_the_board(t):
    n, b = node(t); t.watch.until("ESP32 board"); p.tap("^Identify it$"); p.tap("^Read the chip$"); text = t.watch.until("8 MB of flash", 30); check("CP210x" in text, "chip, flash and port")
    check(set(b.flash[:4096]) == {0x55}, "nothing was written"); check(b.mode == "firmware", "and the board is running again")
    fits = lambda: int(re.search(r"(\d+) boards fit", p.wait_for("boards fit"))[1])
    first = fits(); check(30 < first < 60, f"the chip alone leaves {first} boards"); p.tap(r"^Heltec \(\d+\)$"); second = fits(); check(second < first, f"the maker leaves {second}")
    p.tap("^Small, black and white$"); check(fits() == 2, "its screen leaves two"); p.press("seeFits"); time.sleep(0.8); p.tap("^This is my board$"); text = p.wait_for("From the guide"); check("Heltec v3" in text, "the flash screen has it")
    t.load("ESP32-S3__heltec_v3-merged.bin", "heltec_v4_repeater-v1.19.0-a292187-merged.bin", "Heltec v4 repeater"); check("you said this board is a Heltec v3" in p.wait_for("Check this"), "and holds the file against it")


def the_board_the_firmware_names_comes_first(t):
    n = MeshCoreNode(board="Heltec V4.3 OLED"); EspBoard(t.bus, "ESP32-S3", 16, "native", n).plug(); t.watch.until("ESP32 board"); p.tap("^Pick from list$"); p.press("askFirmware"); text = t.watch.until("The firmware on it says Heltec V4.3 OLED", 40)
    at = lambda words: text.index(words); check(at("Heltec v4\n") < at("All of them"), "it is at the top of the list"); p.shot(os.path.join(SHOTS, "pick.png")); p.back()
    text = p.wait_for("STEP 1"); check("It is a Heltec v4" in text and "Heltec V4.3 OLED" in text, "the main screen offers to confirm it"); p.shot(os.path.join(SHOTS, "confirm.png"))
    p.tap("^Identify it$"); p.tap("^Ask firmware$"); text = t.watch.until("Is it this one", 40); p.tap("^Read the chip$"); text = t.watch.until("16 MB of flash", 40); check("Is it this one" in text, "and so does the guide, above the boards the chip leaves"); p.shot(os.path.join(SHOTS, "identify.png"))
    p.press("yes.heltec-v4", scroll=True); text = p.wait_for("STEP 1"); check("Heltec v4" in text and "From the guide" in text, "one tap settles it")


def the_guide_asks_the_firmware(t):
    b = EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshtasticNode()).plug(); t.watch.until("ESP32 board"); p.tap("^Identify it$"); p.tap("^Ask firmware$"); text = t.watch.until("running Meshtastic", 40)
    check("Heltec V3" in text, "Meshtastic names its build"); b.unplug(); time.sleep(1)
    f.replug(t.watch, EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshCoreCompanion("Heltec V3", "v1.19.0")).plug); p.top(); p.tap("^Ask firmware$"); t.watch.until("MeshCore companion firmware v1.19.0", 40)


# ---- Meshtastic release zips ----

def a_release_zip_for_an_esp32_board(t):
    b = EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshtasticNode()).plug(); t.watch.until("ESP32 board")
    zip_name = "firmware-esp32s3-2.7.26.54e0d8d.zip"
    f.give(f.put(os.path.join(t.files, zip_name)), "application/zip"); text = t.watch.until("Which board is it for", 60); check("58 boards" in text, "every board in the zip is offered")
    p.press("search"); p.adb("shell", "input text heltec%sv3"); time.sleep(0.4); p.tap("^heltec-v3$", scroll=False)
    text = p.wait_for("Pick another board from this zip", 20); check("Heltec v3" in text and "mt-esp32s3-ota.bin" in text and "littlefs-heltec-v3" in text, "all three files are there")
    f.flash(t.watch, 90)
    with zipfile.ZipFile(os.path.join(t.files, zip_name)) as z:
        manifest = json.loads(z.read("firmware-heltec-v3-2.7.26.54e0d8d.mt.json")); main = z.read("firmware-heltec-v3-2.7.26.54e0d8d.factory.bin")
        places = {part["subtype"]: int(part["offset"], 16) for part in manifest["part"]}
        check(bytes(b.flash[:len(main)]) == main, "the firmware is at 0x0")
        for file, slot in (("mt-esp32s3-ota.bin", "ota_1"), ("littlefs-heltec-v3-2.7.26.54e0d8d.bin", "spiffs")):
            data = z.read(file); check(bytes(b.flash[places[slot]:places[slot] + len(data)]) == data, f"{file} is where Meshtastic's own manifest puts it, 0x{places[slot]:X}")


def a_release_zip_for_an_nrf52_board(t):
    b = NrfBoard(t.bus).plug(); t.watch.until("RAK4631 or RAK3401"); p.tap("^RAK4631$", scroll=False); t.watch.until("Recognised from USB")
    f.give(f.put(os.path.join(t.files, "firmware-nrf52840-2.7.26.54e0d8d.zip")), "application/zip"); text = t.watch.until("Which board is it for", 60)
    check(0 <= text.find("Matches the board on the cable") < text.find("RAK WisBlock 4631") < text.find("All of them"), "the boards it could be come first")
    p.tap("^RAK WisBlock 4631$"); p.wait_for("Pick another board from this zip", 20); check("Check this" not in p.words(), "and its file is not questioned")
    p.tap("Pick another board from this zip"); p.wait_for("Which board is it for"); p.back(); check("RAK WisBlock" in p.words(), "backing out keeps the first choice")


# ---- a board's drive ----

def copying_to_a_pico(t):
    """
    Android's own virtual disk stands in for the drive a Pico shows. Android counts it as a memory card, whose top
    folder it keeps apps out of (a USB drive's it does not), so here the board's drive is a folder on it.
    """
    pico = PicoBoard(t.bus).plug(); t.watch.until("Raspberry Pi Pico board"); name = "firmware-pico-2.8.3.65961e2.uf2"; fw = t.load(name, name, "Copy to the board's drive")
    p.press("flash"); p.wait_for("Watching for the drive"); p.tap("^Restart it into its bootloader$"); t.watch.until("The Pico is in its bootloader", 20); check("asked for the bootloader" in pico.log, "the app sent it there")
    DISK = r"disk:\S+"
    def use():
        p.wait_for("Show roots", 10)
        for _ in range(8):                       # the chooser goes on loading for a while after it shows
            time.sleep(1.2)
            if p.find("^Files (in|on) RPI-RP2"): break
            if p.find("^RPI-RP2$"): p.tap("^RPI-RP2$", scroll=False)
            else: p.tap("Show roots", scroll=False); time.sleep(0.8); p.tap("Virtual SD card", scroll=False)
        p.tap("Use this folder", scroll=False); p.tap("^Allow$", scroll=False)
    def soon(command, pattern):
        for _ in range(60):
            found = re.search(pattern, p.adb("shell", command))
            if found: return found
            time.sleep(0.25)
        raise AssertionError(f"{command} never said {pattern}")
    p.adb("shell", "sm set-virtual-disk true")
    try:
        p.adb("shell", f"sm partition {soon('sm list-disks', DISK)[0]} public")
        volume = soon("sm list-volumes public", r"(public:\S+) mounted (\S+)"); drive = f"/mnt/media_rw/{volume[2]}/RPI-RP2"; p.adb("shell", "mkdir -p " + drive)
        p.wait_for("Android has found the drive"); p.press("openDrive"); p.wait_for("Files on Virtual SD card|RPI-RP2", 10); use()
        text = p.wait_for("Not copied"); check("INFO_UF2.TXT" in text, "a folder that is not a board's drive is refused"); p.tap("^OK$")
        p.adb("shell", f"printf 'UF2 Bootloader v3.0\\nModel: Raspberry Pi RP2\\nBoard-ID: RPI-RP2\\n' > {drive}/INFO_UF2.TXT")
        p.press("flash"); p.press("openDrive"); use()
        text = p.wait_for("Are you sure"); check("Raspberry Pi RP2" in text and "v3.0" in text, "the drive says what it is"); p.press("confirm")
        there = soon(f"find {drive} -size {len(fw)}c", r"\S+")[0]; check(there.endswith("/" + name), "it has its own name: " + there)
        copy = os.path.join(tempfile.gettempdir(), "copied.uf2"); p.adb("pull", there, copy)
        pico.unplug(); p.adb("shell", f"sm unmount {volume[1]}")                # a board restarts once it has the whole file, and its drive goes with it
        t.watch.until(r"(^|\n)Done\n", 30)
        with open(copy, "rb") as h: check(h.read() == fw, "the drive has the whole file")
        os.remove(copy)
    finally:
        p.adb("shell", "sm set-virtual-disk false")


# ---- leaving the app part-way ----

def flashing_goes_on_with_the_app_away_and_the_screen_off(t):
    b = EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshCoreNode()).plug(); t.watch.until("ESP32 board")
    fw = t.load("ESP32-S3__heltec_v3-merged.bin", "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater")
    def away():
        p.wait_for("writing, ", 20); services = p.adb("shell", "dumpsys activity services " + p.APP); check("isForeground=true" in services, "Android is told a flash is under way")
        p.back(); time.sleep(0.5); check(p.APP not in {n.package for n in p.screen()}, "back leaves the app"); p.adb("shell", "input keyevent 223"); time.sleep(5)
        p.adb("shell", "input keyevent 224; input keyevent 82"); p.adb("shell", f"am start -n {p.APP}/.MainActivity"); time.sleep(0.5)
    f.flash(t.watch, during=away); check(bytes(b.flash[:len(fw)]) == fw, "the flash holds the file")
    check("isForeground=true" not in p.adb("shell", "dumpsys activity services " + p.APP), "and the service has gone")


def _swipe_away():
    """What swiping the app off the list of recent apps does: Android removes its task, and later its process."""
    p.adb("shell", "input keyevent 3"); time.sleep(0.8)
    task = re.search(r"taskId=(\d+): " + re.escape(p.APP), p.adb("shell", "am stack list")); check(task, "the app has a task"); p.adb("shell", "am stack remove " + task[1])


def _heltec_with_a_file(t):
    b = EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshCoreNode()).plug(); t.watch.until("ESP32 board")
    return b, t.load("ESP32-S3__heltec_v3-merged.bin", "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater")


def swiped_away_while_flashing(t):
    p.adb("shell", f"pm grant {p.APP} android.permission.POST_NOTIFICATIONS"); b, fw = _heltec_with_a_file(t)
    p.press("flash"); p.press("confirm"); t.watch.until("writing, ", 30); _swipe_away()
    for _ in range(80):
        if "Flashing is done" in p.adb("shell", "dumpsys notification --noredact"): break
        time.sleep(0.5)
    else: raise AssertionError("no notification that it is done")
    check(bytes(b.flash[:len(fw)]) == fw, "the flash went on and holds the file"); time.sleep(1)
    for _ in range(20):                                     # Android closes an app like this at once or a little later
        if not p.adb("shell", "pidof " + p.APP).strip(): break
        p.adb("shell", "am kill " + p.APP); time.sleep(0.5)
    else: raise AssertionError("the app is still running")
    p.adb("shell", f"am start -n {p.APP}/.MainActivity"); text = p.wait_for("ended while the app was closed", 15); check(re.search(r"(^|\n)Done\n", text) and "Set up this node" in text, "the result was kept")
    check("Flashing is done" not in p.adb("shell", "dumpsys notification --noredact | grep -i 'flashing is done'"), "the notification goes once the app is open"); check("I understand" not in text, "with nothing over it"); p.press("done"); p.wait_for("STEP 1|I understand")


def cut_off_while_flashing(t):
    b, fw = _heltec_with_a_file(t); p.press("flash"); p.press("confirm"); t.watch.until("writing, ", 30); p.adb("shell", "am force-stop " + p.APP); time.sleep(1)
    p.adb("shell", f"am start -n {p.APP}/.MainActivity"); text = p.wait_for("closed while it was flashing", 15); check("It did not work" in text and "Try again" not in text, "it says what happened, and does not offer what it cannot do")
    p.press("done"); p.wait_for("STEP 1|I understand"); p.adb("shell", "am force-stop " + p.APP); time.sleep(1); p.adb("shell", f"am start -n {p.APP}/.MainActivity"); text = p.wait_for("STEP 1|I understand", 15); check("closed while" not in text, "and says it once")


def stopping_part_way(t):
    b = EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshCoreNode()).plug(); b.block_seconds = 0.5; t.watch.until("ESP32 board")
    t.load("ESP32-S3__heltec_v3-merged.bin", "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater")
    def stop(): p.wait_for("writing, ", 20); p.press("stop"); p.wait_for("Stop flashing"); p.tap("^Stop$", scroll=False)
    text, _ = f.flash(t.watch, during=stop, expect="It did not work"); check("Stopped part-way" in text and "flashed again" in text, "it says how things stand")


if __name__ == "__main__": run(globals(), "settings_are_read_changed_and_read_back a_radio_preset_and_a_restart the_path_hash_is_advised_and_changed_with_one_tap a_refused_setting_stays_in_the_form turning_the_phone_keeps_what_was_typed a_board_pulled_out_is_noticed other_firmware_is_named a_board_that_only_talks_when_asked_to a_mesh_on_spreading_factor_ten a_new_node_is_taken_through_its_first_steps a_node_in_use_is_not_taken_for_a_new_one an_nrf52_node an_observer_that_starts_slowly a_broker_is_looked_into_and_changed an_observer_is_set_up a_text_setting_can_be_cleared power_saving_is_set_up receiver_sleep_by_level_and_by_time plain_firmware_shows_no_power_extras a_key_that_starts_as_wished stopping_a_long_search nothing_goes_online_unasked a_place_is_picked_on_the_map where_i_am_now_asks_first observers_can_be_found a_meshtastic_node_reports_to_a_map a_meshtastic_board_without_wifi_uses_a_phone a_managed_meshtastic_node_is_left_alone a_conduit_is_set_up_and_ready_to_claim a_conduit_is_changed_as_a_repeater a_conduit_that_falls_over_is_waited_for a_conduits_log_can_be_sent a_deaf_board_is_woken the_console the_guide_reads_the_chip_and_hands_over_the_board the_board_the_firmware_names_comes_first the_guide_asks_the_firmware a_release_zip_for_an_esp32_board a_release_zip_for_an_nrf52_board copying_to_a_pico flashing_goes_on_with_the_app_away_and_the_screen_off swiped_away_while_flashing cut_off_while_flashing stopping_part_way")
