"""nRF52 boards: entering the bootloader, erasing, flashing, and bootloader updates.

usage: python test_nrf52.py <folder of real firmware files> [name of one test]
"""
import re
import struct
import time

import flows as f
import phone as p
from boards import MeshCoreNode, MeshtasticNode, NrfBoard
from harness import check, run

ZIP = "firmware-rak4631-2.8.3.65961e2-ota.zip"
RAK = "RAK_4631_repeater-v1.19.0-a292187.zip"
SMALL = "app.zip"                 # from the golden folder: a few kilobytes, for the tests where size does not matter


def rak(t, **more): return NrfBoard(t.bus, **more)


def its_a_4631(t):
    """Answers the app's question about which of two look-alike boards this is."""
    t.watch.until("RAK4631 or RAK3401"); p.tap("^RAK4631$", scroll=False); t.watch.until("Recognised from USB")


def firmware_package(t):
    b = rak(t).plug(); its_a_4631(t)
    t.load(ZIP, RAK, "RAK WisBlock")
    text, took = f.flash(t.watch, 80)
    check("new firmware installed" in b.log and b.mode == "app", "the board runs the new firmware"); check("asked for the bootloader" in b.log, "it was asked into its bootloader")
    check(t.watch.stacked == 0, "Android's questions never piled up"); check("Set up this node" in text, "and setting it up is offered next")
    return f"{took:.0f} s"


def erase_then_flash(t):
    b = rak(t, erase_seconds=3).plug(); its_a_4631(t)
    t.load(ZIP, RAK, "RAK WisBlock")
    def during():
        text = t.watch.until("off USB for about 20 seconds", 40); check("Erase everything" in text, "the wait is explained")
    f.flash(t.watch, 90, erase=True, during=during)
    check("erase program ran" in b.log and not b.settings_present, "everything was erased first"); check(b.app_valid and b.mode == "app", "then the firmware flashed")
    check(t.watch.stacked == 0, "Android's questions never piled up"); check(len(t.watch.asked) <= 4, f"one question for each time it came back ({len(t.watch.asked)})")


def always_open_means_no_questions(t):
    t.watch.always = True
    b = rak(t, erase_seconds=2, serial="ALWAYS").plug(); its_a_4631(t)        # Android remembers the answer by serial number
    t.load(SMALL, RAK, "RAK WisBlock")
    f.flash(t.watch, 90); time.sleep(1.5); t.watch.until("Done")
    p.press("done"); first = len(t.watch.asked)
    f.flash(t.watch, 90, erase=True)
    check(len(t.watch.asked) == first, f"nothing asked the second time (first {first}, then {len(t.watch.asked)})")


def firmware_as_uf2(t):
    b = rak(t).plug("serial"); its_a_4631(t)
    t.load("firmware-rak4631-2.8.3.65961e2.uf2", "firmware-rak4631-2.8.3.65961e2.uf2", "RAK WisBlock")
    f.flash(t.watch, 80)
    check("asked for the bootloader" not in b.log, "a board already in its bootloader is used as it is"); check(b.mode == "app", "it runs the new firmware")


def firmware_that_ignores_the_request(t):
    b = rak(t, ignores_touch=True, app_name="My own build", ids=(0x1667, 0x0029, 0x002A), vid=0x2886).plug(); t.watch.until("My own build")
    t.load(SMALL, "firmware.zip", "firmware.zip")
    text, _ = f.flash(t.watch, 60, expect="It did not work")
    check("Double-tap its RESET" in text and "nothing was written" in text, "it says how to do it by hand: " + text)


def a_lost_answer(t):
    b = rak(t).plug("serial"); its_a_4631(t); b.lost_acks = 2
    t.load(SMALL, RAK, "RAK WisBlock"); f.flash(t.watch, 80)
    check(b.log.count("lost an acknowledgement") == 2 and b.mode == "app", "it asks again and carries on")


def firmware_the_board_turns_down(t):
    b = rak(t).plug("serial"); its_a_4631(t); b.reject = True
    t.load(SMALL, RAK, "RAK WisBlock")
    text, _ = f.flash(t.watch, 80, expect="It did not work")
    check("turned it down" in text and "still in its bootloader" in text, "it says so, and that it can be flashed again")


def firmware_that_keeps_usb_off(t):
    b = rak(t).plug("serial"); its_a_4631(t); b.silent_app = True
    t.load(SMALL, RAK, "RAK WisBlock")
    text, _ = f.flash(t.watch, 80, expect="Sent, but not confirmed"); check("low-power firmware keeps USB off" in text, "it says what that may mean")


def firmware_for_another_board(t):
    rak(t).plug(); its_a_4631(t)
    t.load(SMALL, "Heltec_t114_repeater-v1.19.0-a292187.zip", "Heltec T114")
    text = p.wait_for("Check this"); check("WisCore RAK4631 Board" in text, "the clash is pointed out on the page")
    p.tap("^flash$", scroll=False); text = p.wait_for("Are you sure"); check("Check this" in text and "Heltec T114" in text, "and again before flashing"); p.tap("^Cancel$")


def the_cable_comes_out(t):
    b = rak(t).plug("serial"); its_a_4631(t); b.unplug_at_packet = 5
    t.load(SMALL, RAK, "RAK WisBlock")
    text, _ = f.flash(t.watch, 80, expect="It did not work"); check("plug it back in" in text or "Check the cable" in text or "bootloader" in text, "it says what to do")
    f.replug(t.watch, lambda: b.plug("serial")); p.tap("^Try again$"); t.watch.until(r"(^|\n)Done\n", 80); check(b.mode == "app", "a second try works")


def bootloader_update(t):
    # as it happened: a RAK3401 that arrived carrying the RAK4631's bootloader
    b = rak(t).plug(); b.new_boot_name = "WisBlock RAK3401"
    t.watch.until("RAK4631 or RAK3401"); p.tap("^RAK3401$", scroll=False); t.watch.until("You confirmed this")
    t.load("bootloader_rak3401_otafix2.3.uf2", "update-wiscore_rak3401_bootloader-0.9.2-OTAFIX2.3-BP1.4_nosd.uf2", "Bootloader update")
    def during():
        t.watch.until("tap the board's RESET button twice", 90); check("Your turn" in p.words(), "the double-tap is asked for"); check(not p.by("stop").enabled, "and it cannot be stopped now")
        check("new bootloader installed" in b.log, "the bootloader was swapped in"); b.double_tap()
    text, _ = f.flash(t.watch, 120, during=during)
    check("Confirmed" in text and "WisBlock RAK3401" in text, "the new name confirms it"); check("Choose firmware" in text, "flashing firmware is next")


def a_board_known_by_its_bootloader(t):
    """As it happened: a RAK3401 with its own bootloader, running firmware that calls it a RAK4631. It is asked about once at most."""
    b = rak(t, boot_name="WisBlock RAK3401").plug(); text = t.watch.until("RAK4631 or RAK3401"); check("firmware on this board calls it" in text, "it says whose word that is")
    p.tap("^RAK3401$", scroll=False); text = t.watch.until("You confirmed this"); check("comes from the firmware that is on it now" in text, "and explains the name on the card")
    t.load(SMALL, "RAK_3401_repeater-v1.19.0-a292187.zip", "RAK3401|3401")
    f.flash(t.watch, 80); p.press("done"); p.tap("^Log$"); check("Its bootloader says so too" in p.wait_for("SUCCESS"), "the bootloader bore it out")
    b.unplug(); time.sleep(7); f.replug(t.watch, lambda: b.plug("app")); t.watch.until("RAK4631 name above", 20); p.top(); text = t.watch.until("Known from its bootloader", 20); check("RAK4631 or RAK3401" not in text, "the next time it is not asked about")


def an_answer_is_remembered(t):
    b = rak(t).plug(); its_a_4631(t); b.unplug(); time.sleep(7); f.replug(t.watch, lambda: b.plug("app")); time.sleep(4)
    text = t.watch.until("Recognised from USB", 20); check("RAK4631 or RAK3401" not in text, "the same board is not asked about again")
    b.unplug(); time.sleep(7); f.replug(t.watch, rak(t, serial="ANOTHER").plug); t.watch.until("RAK4631 or RAK3401", 20)       # a different one is


def a_wrong_answer_is_caught(t):
    b = rak(t, boot_name="WisBlock RAK3401").plug(); its_a_4631(t)
    t.load(SMALL, RAK, "RAK WisBlock")
    text, _ = f.flash(t.watch, 60, expect="It did not work"); check("its bootloader says" in text and "Nothing was sent" in text, "the bootloader's word stops it"); check("update mode" not in " ".join(b.log), "and nothing was sent")
    p.press("done"); t.watch.until("3401", 20)


def the_firmware_answers_for_the_board(t):
    """Meshtastic's firmware for the RAK3401 has the RAK4631's name on USB, but knows what it was built for."""
    rak(t, firmware=MeshtasticNode.built_for("rak3401-1watt", 117)).plug(); t.watch.until("RAK4631 or RAK3401"); text = t.watch.until("was built for the RAK3401", 25); check("so that is what it is" in text, "its firmware settles it")
    p.tap("^RAK3401$", scroll=False); t.watch.until("You confirmed this")


def the_wrong_bootloader(t):
    b = rak(t, boot_name="WisBlock RAK3401", app_name="WisCore RAK3401 Board").plug(); t.watch.until("Recognised from USB")
    t.load("bootloader_rak4631_otafix2.2.uf2", "update.uf2", "Bootloader update")
    p.wait_for("Check this")
    text, _ = f.flash(t.watch, 60, expect="It did not work"); check("Nothing was sent" in text, "refused by the installed bootloader's name"); check("update mode" not in " ".join(b.log), "and nothing was")


if __name__ == "__main__": run(globals(), "firmware_package erase_then_flash always_open_means_no_questions firmware_as_uf2 firmware_that_ignores_the_request a_lost_answer firmware_the_board_turns_down firmware_that_keeps_usb_off firmware_for_another_board the_cable_comes_out bootloader_update a_board_known_by_its_bootloader an_answer_is_remembered a_wrong_answer_is_caught the_firmware_answers_for_the_board the_wrong_bootloader")
