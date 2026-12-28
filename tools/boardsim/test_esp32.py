"""ESP32 boards, from plugging in to a verified flash, and what happens when things go wrong.

usage: python test_esp32.py <folder of real firmware files> [name of one test]
"""
import re
import sys
import time

import flows as f
import phone as p
from boards import EspBoard, MeshCoreNode
from harness import check, run


def heltec_v3(t, **more): return EspBoard(t.bus, "ESP32-S3", 8, "cp210x", MeshCoreNode(), **more)
def heltec_v4(t, **more): return EspBoard(t.bus, "ESP32-S3", 16, "native", MeshCoreNode(board="Heltec V4 OLED"), **more)


def same(board, image, at=0): return bytes(board.flash[at:at + len(image)]) == image


def full_image_over_a_bridge(t):
    b = heltec_v3(t).plug(); t.watch.until("ESP32 board")
    fw = t.load("ESP32-S3__heltec_v3-merged.bin", "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater")
    text, took = f.flash(t.watch)
    check(same(b, fw), "the flash holds the file"); check("baud 921600" in b.log, "it went at full speed")
    check(b.mode == "firmware", "the board is running again"); check("Set up this node" in text, "and setting it up is offered next")
    check(b.flash[len(fw) + 4096] == 0x55, "nothing beyond the file was touched")
    return f"{took:.0f} s"


def erase_first_on_the_chips_own_port(t):
    b = heltec_v4(t).plug(); t.watch.until("ESP32 board")
    fw = t.load("ESP32-S3__heltec_v3-merged.bin", "firmware-merged.bin", "firmware-merged.bin")
    f.flash(t.watch, erase=True)
    check(same(b, fw), "the flash holds the file"); check(set(b.flash[len(fw) + 4096:]) == {0xFF}, "the rest of the chip is blank")
    check("baud 921600" not in b.log, "the chip's own port has no speed to change")


def app_only_update(t):
    full = t.real("ESP32-S3__heltec_v3-merged.bin")
    b = heltec_v4(t).install(full).plug(); t.watch.until("ESP32 board")
    fw = t.load("ESP32-S3__heltec_v4-app.bin", "heltec_v4_repeater-v1.19.0-a292187.bin", "Heltec v4 repeater")
    f.flash(t.watch)
    check(same(b, fw, 0x10000), "written at 0x10000"); check(same(b, full[:0xE000]), "bootloader and partition table kept")


def app_only_update_after_a_wifi_update(t):
    b = heltec_v4(t).install(t.real("ESP32-S3__heltec_v3-merged.bin"), slot_note=2).plug(); t.watch.until("ESP32 board")
    fw = t.load("ESP32-S3__heltec_v4-app.bin", "heltec_v4_repeater-v1.19.0-a292187.bin", "Heltec v4 repeater")
    f.flash(t.watch)
    check(same(b, fw, 0x10000), "written to the first slot"); check(set(b.flash[0xE000:0x10000]) == {0xFF}, "and the board told to start it")


def app_only_update_on_an_empty_board(t):
    b = heltec_v4(t); b.flash[:] = b"\xff" * len(b.flash); b.plug(); t.watch.until("ESP32 board")
    t.load("ESP32-S3__heltec_v4-app.bin", "heltec_v4_repeater-v1.19.0-a292187.bin", "Heltec v4 repeater")
    text, _ = f.flash(t.watch, expect="It did not work")
    check("no partition table" in text and "-merged.bin" in text, "it says why and what to use"); check(set(b.flash) == {0xFF}, "nothing was written")
    p.tap("^Close$")
    p.tap("Erase everything first"); p.wait_for("app-only update. Erasing"); p.top()
    check(not p.by("flash").enabled, "erasing first is refused too, before it starts")


def a_board_whose_firmware_runs_the_port(t):
    b = EspBoard(t.bus, "ESP32-S3", 16, "firmware", MeshCoreNode(board="Station G2")).plug()
    text = t.watch.until("Station G2"); check("Recognised from USB" in text, "it is recognised by the name its firmware gives")
    t.load("ESP32-S3__heltec_v3-merged.bin", "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater")
    text = p.wait_for("Check this"); check("Station G2" in text, "a file for another board is questioned")
    fw = t.load("ESP32-S3__heltec_v3-merged.bin", "Station_G2_repeater-v1.19.0-a292187-merged.bin", "Station G2 repeater"); check("Check this" not in p.words(), "its own is not")
    f.flash(t.watch)
    check("asked for the bootloader" in b.log, "it was asked to restart into its bootloader"); check(same(b, fw), "the flash holds the file")
    time.sleep(1.5); check(b.mode == "firmware", f"it left the bootloader afterwards ({b.log[-4:]})")


def the_wrong_chip(t):
    b = heltec_v3(t).plug(); t.watch.until("ESP32 board")
    t.load("ESP32-C3__xiao_c3-merged.bin", "Xiao_C3_repeater-v1.19.0-a292187-merged.bin", "Xiao C3 repeater")
    text, _ = f.flash(t.watch, expect="It did not work")
    check("built for ESP32-C3" in text and "has an ESP32-S3" in text, "it names both chips"); check(set(b.flash) == {0x55}, "nothing was written")
    time.sleep(1); check(b.mode == "firmware", "and the board was started again")


def the_cable_comes_out(t):
    b = heltec_v3(t).plug(); t.watch.until("ESP32 board")
    fw = t.load("ESP32-S3__heltec_v3-merged.bin", "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater")
    b.fail_at_block = 300
    text, _ = f.flash(t.watch, expect="It did not work"); check("plug it back in" in text, "it says what to do")
    b.mode = "off"; f.replug(t.watch, b.plug)
    p.tap("^Try again$"); t.watch.until(r"(^|\n)Done\n", 40); check(same(b, fw), "a second try puts it right")


def flash_that_does_not_hold(t):
    b = heltec_v3(t).plug(); t.watch.until("ESP32 board"); b.corrupt = True
    t.load("ESP32-S3__heltec_v3-merged.bin", "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater")
    text, _ = f.flash(t.watch, expect="It did not work"); check("Verification FAILED" in text, "a byte written wrong is caught")
    check([x for x in b.log if x.startswith("baud ") and x != "baud 115200"] == ["baud 921600", "baud 460800"], "tried once more, slower, and then given up as the flash's own fault")


def a_noisy_cable(t):
    b = heltec_v3(t).plug(); t.watch.until("ESP32 board"); b.noisy_above, b.noise_every = 500000, 60
    fw = t.load("ESP32-S3__heltec_v3-merged.bin", "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater")
    f.flash(t.watch); check(same(b, fw), "the flash holds the file"); check(b.damaged > 5 and "baud 460800" not in b.log, f"{b.damaged} garbled blocks were sent again")


def a_cable_too_poor_for_full_speed(t):
    b = heltec_v3(t).plug(); t.watch.until("ESP32 board"); b.noisy_above = 500000
    fw = t.load("ESP32-S3__heltec_v3-merged.bin", "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater")
    f.flash(t.watch, during=lambda: t.watch.until("sent again, slower", 40)); check(same(b, fw), "the flash holds the file"); check("baud 460800" in b.log, "a lower speed got it there")


def a_board_that_never_answers(t):
    b = heltec_v3(t, auto_reset=False).plug(); t.watch.until("ESP32 board")
    fw = t.load("ESP32-S3__heltec_v3-merged.bin", "Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "Heltec v3 repeater")
    text, _ = f.flash(t.watch, expect="It did not work"); check("hold BOOT" in text, "it says how to do it by hand")
    b.press_boot(); p.tap("^Try again$"); t.watch.until(r"(^|\n)Done\n", 40); check(same(b, fw), "and by hand it works")


def a_ch340_board(t):
    b = EspBoard(t.bus, "ESP32", 4, "ch340", MeshCoreNode()).plug(); t.watch.until("ESP32 board")
    fw = t.load("ESP32__tbeam-merged.bin", "Tbeam_SX1262_repeater-v1.19.0-a292187-merged.bin", "T-Beam")
    f.flash(t.watch); check(same(b, fw), "the flash holds the file"); check("baud 921600" in b.log, "at full speed")


if __name__ == "__main__": run(globals(), "full_image_over_a_bridge erase_first_on_the_chips_own_port app_only_update app_only_update_after_a_wifi_update app_only_update_on_an_empty_board a_board_whose_firmware_runs_the_port the_wrong_chip the_cable_comes_out flash_that_does_not_hold a_noisy_cable a_cable_too_poor_for_full_speed a_board_that_never_answers a_ch340_board")
