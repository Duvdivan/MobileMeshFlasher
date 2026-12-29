# Building and testing

```
core/    the flashing engines, file readers, board catalogue and node command lines; plain Kotlin, no Android
app/     the Android app: USB access, the flashing runs, and the screens (Jetpack Compose)
tools/   generators for the catalogue, the erase program and the tests' reference files, and the simulated boards
docs/    how it works, and this page
```

## Build

```
./gradlew :app:assembleDebug     # needs JDK 17 and the Android SDK (local.properties: sdk.dir=...)
./gradlew :app:assembleRelease   # the release build; signed if a signing key is configured
```

A release is signed when `~/.mobilemeshflasher/keystore.properties` exists (or the file named by
`MOBILEMESHFLASHER_KEYSTORE_PROPERTIES`), with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. The
project's own key is not in this repository; without one the release build is left unsigned.

## The engine's tests

`./gradlew :core:test` runs on a PC, with no phone or board.

The protocols are compared with the tools that define them, not with this project's own idea of them. The
reference files in `core/src/test/resources/golden` are recordings of those tools, made by `tools/make_goldens.py`
and `tools/make_meshtastic_goldens.py`.

- What the nRF52 engine sends must equal, byte for byte, what `adafruit-nrfutil` sends for the same package, for
  firmware and for a bootloader update.
- Every ESP32 command must equal what `esptool` sends, and for each of seven chips so must the register
  conversations that read the flash chip's id, turn the watchdogs off, and prepare a restart.
- The Meshtastic request must equal what Meshtastic's own Python library sends, and the answers read are built
  with that library.
- The bootloader taken out of two real OTAFIX release files must equal the one in the same release's official
  serial package, except for blank padding.
- A simulated ESP32 ROM decompresses what is written and checksums it, so a whole flash, erase and verify is
  followed end to end, failures included. A simulated MeshCore node does the same for the settings.
- The key search's arithmetic is compared with whole-number arithmetic, its public keys with RFC 8032's and with a key
  pair in MeshCore's source, and a key it finds signs a message that Java's own Ed25519 accepts.
- Which file is for which board is tested on a cut of what the publishers really had on offer on one day.
- The erase program for nRF52 boards is built and run in a CPU emulator by `tools/make_eraser.py`, at both
  addresses a bootloader can place it, with implausible bootloader addresses and faults, and is only written out
  if each run erased exactly the expected pages.

Some tests also run against real files, when a folder of them is named in the environment:

| Variable | What it checks |
| --- | --- |
| `MOBILEMESHFLASHER_REAL_FIRMWARE` | MeshCore `.bin` files are read as the chips they were built for, and the layout each full image installs takes its own update |
| `MOBILEMESHFLASHER_MESHTASTIC_FILES` | the address planned for each file of an install equals the one in Meshtastic's own `.mt.json` manifest |
| `MOBILEMESHFLASHER_MESHTASTIC_ZIPS` | every board in every release zip is picked and placed as its manifest says (73 ESP32 boards in release 2.7.26) |
| `MOBILEMESHFLASHER_COMMUNITY_FIRMWARE` | community builds are in a form the app takes |
| `MOBILEMESHFLASHER_CONDUIT` | what MeshOMatic really gives is understood: `catalog.json`, `presets.json`, `parts.json`, and its files as `head.bin` and `app.bin` |

## Simulated boards

`tools/boardsim` plugs made-up boards into the Android emulator, so the whole app can be run against them:
Android's permission questions, boards leaving USB and coming back, the flashing, and what ends up in the board's
flash.

It works because the emulator's kernel has a USB/IP client. A small program in the emulator (`agent.c`) hands the
kernel a network connection, and `usbip.py` answers on the other end as a USB device would. `boards.py` has the
boards: ESP32 boards with a CP210x, a CH340, the chip's own port, or a port run by the firmware, with a ROM
bootloader and flash behind it; and nRF52 boards with an Adafruit-style bootloader. They run a MeshCore node, a
MeshCore companion, an observer, a PowerSaving build, a MeshOMatic Conduit or a Meshtastic node that keeps its settings, and
can be told to misbehave: lose an answer or give it late, go deaf when spoken to too soon, leave USB in the middle of something, corrupt a byte, turn
firmware down, or have the cable pulled part-way.

```
# once: an emulator image that allows `adb root` (Google APIs, not Google Play), started with a free port 5554
$NDK/clang --target=x86_64-linux-android26 -O2 -o /tmp/agent tools/boardsim/agent.c
tools/boardsim/prepare_emulator.sh $SDK/platform-tools/adb /tmp/agent
tools/boardsim/build_ui_server.sh $SDK /tmp/ui

export ADB=$SDK/platform-tools/adb ANDROID_SERIAL=emulator-5554
cd tools/boardsim
python test_esp32.py   <folder of real firmware files>
python test_nrf52.py   <folder of real firmware files>
python test_screens.py <folder of real firmware files>
python test_files.py   <folder of real firmware files>
```

Two emulators can share the work: start the second on port 5556, give `prepare_emulator.sh` a third argument (its own
port, such as 3241), and set `ANDROID_SERIAL`, `SIM_PORT` (that port) and `UI_PORT` (such as 9010) for its scripts.

`-PwebAgent=<text>` builds an app that introduces itself to web servers as something else, for a test build that should
not be counted as the real one.

The firmware files are real releases and are not in this repository: MeshCore images for several chips, Meshtastic's
release zips for ESP32-S3 and nRF52840, its RAK4631 and Pico files, and the OTAFIX files from the golden folder. The
name each test wants is in the test.

A simulated board proves the app does what the protocols say. It does not prove that a real board, cable and phone
agree, so [what has run on real boards](HOW_IT_WORKS.md#what-has-run-on-real-boards) is kept separately.
