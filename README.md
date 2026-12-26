# Mobile Mesh Flasher

An Android app that writes firmware to LoRa mesh boards over a USB cable, with no computer.

## Use at your own risk

This app writes firmware and bootloaders to radio boards. That can go wrong, and when it does the app
cannot always put it right.

- Firmware made for a different board can leave yours not working, or driving its radio wrongly, until
  the right firmware is flashed.
- A bootloader for the wrong board, or a cable pulled during a bootloader update, can leave a board that
  only a debug probe can recover.
- The app checks what it can: the chip, the flash size, and the board where USB reveals it. It often
  cannot tell exactly which board you have, and it cannot know whether a file is right for it.
- Erasing a board removes its settings, identity and contacts for good.

You are responsible for choosing the right file for your exact board. The software is provided as it is,
with no warranty of any kind (see `LICENSE`); its authors are not liable for damaged boards or lost data.

The app says the same: in a notice the first three times it is opened, in an amber box that stays on the
main screen, and in the question it asks before every flash, "Are you sure you have the right firmware?"

## Install

On the phone, download `MobileMeshFlasher-<version>.apk` from the
[latest release](https://github.com/Duvdivan/MobileMeshFlasher/releases/latest) and open it. Android asks
once to allow installs from the browser or file manager you used. It needs Android 8.0 or later and a
phone that can act as a USB host (nearly all can), plus a USB-C data cable or an OTG adapter.

Releases are signed with one key (certificate SHA-256
`79:19:EC:AA:77:97:3A:CA:33:2E:62:63:BA:1C:F2:36:7C:A1:35:34:D5:CA:69:7C:30:56:B7:A4:D3:BF:5D:DF`), so
each new version installs over the last. A build made from source is signed differently and has to be
uninstalled before a release can be installed, and the other way round.

## What it flashes

| Boards | Chip | Firmware file |
| --- | --- | --- |
| ESP32-family boards: Heltec, LilyGo, Seeed Xiao, Elecrow, Station G2 and others | ESP32, S2, S3, C3, C2, C6, H2 | `.bin` (full "merged" or `.factory.bin` image, or app-only update), plus Meshtastic's two extra install files |
| nRF52840 boards: RAK, Heltec T114, T-Echo, Seeed T1000-E / Wio Tracker, Xiao nRF52 and others | nRF52840 with a UF2 bootloader | `.zip` update package, or `.uf2`; bootloader update `.uf2` for 21 of them |
| Raspberry Pi Pico boards | RP2040, RP2350 | `.uf2`, copied onto the board's drive |

The boards come from two published lists:

| List | ESP32 family | nRF52840 | Pico | Not flashable from here |
| --- | --- | --- | --- | --- |
| MeshCore's web flasher (71 entries) | 39 | 30 | 2 | none |
| Meshtastic's web flasher (124 entries) | 75 | 43 | 4 | 2 Linux-native devices, which have no firmware to flash |

The two lists name much of the same hardware, so they are merged into one catalogue of 156 boards,
each keeping the other project's name for it as an alias.

## You do not choose a board

The app works the board out from the cable and the file:

- **The board on the cable** comes first: its USB identity says which chip family it is, and a file
  that is for another family is shown as not fitting it. (An earlier version let a file left over from
  the previous board decide, which hid a plugged-in Heltec V4 behind an nRF52 file.)
- **The file** says which chip family it is for (ESP32 image, nRF52 package or `.uf2`, Pico `.uf2`)
  when nothing is plugged in, or when the board's USB id is one that ESP32 and nRF52 boards share. A
  bootloader update names the board it was built for.
- **An ESP32 board's model cannot be told.** USB carries the chip maker's or the bridge chip's id, not
  the board's, so a Heltec V3 and any other ESP32 board with the same bridge chip look alike. The app
  says so and names only the chip family; it is up to you to use firmware made for your board.
- **ESP32 and Pico boards** need nothing more. An ESP32's chip and flash size are read from the chip
  when flashing starts; a Pico's drive says which chip it has.
- **nRF52 boards** are recognised by the name they announce on USB, which gives the one thing that
  differs between them: where firmware starts (SoftDevice v6 or v7). Related boards share a name
  (every RAK4631-based board says "WisCore RAK4631 Board"), so the app reports the family, for example
  "RAK WisBlock / WisMesh (RAK 4631) and 12 boards like it". A name is only used when every board
  that announces it has the same layout.
- An nRF52 board the app cannot recognise can still take a `.zip` update package, which the bootloader
  places itself. Only a `.uf2` check and the erase option need the model.

**Help me identify my board.** USB rarely names a board outright, so the app has a guide for getting
the rest of the way. It never writes to the board.

1. *Ask the board.* For an ESP32 board it reads the chip and the flash size from the chip's ROM
   bootloader and restarts the board. A board built on a different chip is ruled out, and so is one
   whose firmware is laid out for more flash than the board has. For an nRF52 board it lists the boards
   that announce the same USB name.
2. *Ask the firmware,* if the board has some. Meshtastic firmware names the exact build it is (one per
   board model) and its hardware model number; the app makes the same request every Meshtastic app makes
   on connecting, and sends nothing that changes a setting. MeshCore repeater, room server and sensor
   firmware answers the `board` command. MeshCore companion firmware has nothing to ask on USB.
3. *Who made it?* The maker's name is nearly always printed on the board, so the list can be cut to one
   maker.
4. *What can you see on it?* Its screen (none, small black-and-white, colour, e-paper), whether a GPS
   is built in, and the radio chip's name if it is printed somewhere. Each answer is set against what
   the firmware for each board is built to drive, read from the two projects' source by
   `tools/board_features.py`. A question is only asked when its answer could tell the remaining boards
   apart, and boards that do not fit are moved to a second list with the reason, not hidden.
5. *Compare.* Each remaining board links to pictures: Meshtastic's own drawing of it where there is
   one (opened from Meshtastic's site; the drawings are not copied into this app), and a web picture
   search. A short checklist says what to look for.

This shortens the list; it does not confirm a board. A Heltec V3 (ESP32-S3, 8 MB, CP2102) comes down
from 96 ESP32 boards to 37 that fit, 9 of them Heltec's, and 2 once "small black-and-white screen" is
answered: the V3 and the Wireless Stick Lite V3, whose firmware looks for a screen that board does not
carry. A board running Meshtastic names itself outright.

What the source can and cannot say:

- **Screen** is stated for 146 of the 156 boards. Meshtastic firmware that names no screen looks for a
  small one at start-up, so such a board fits both "small black-and-white" and "no screen".
- **Radio chip** is stated for 148. Firmware for some boards tries several chips, and such a board
  fits any of them, so this question cannot separate the two radio versions of a board that share one
  Meshtastic build; MeshCore lists those separately.
- **GPS** is stated loosely: the source names a GPS for boards with a socket for one as well as for
  boards with one built in. So only "yes, built in" is used, and only against the 32 boards whose
  firmware has no GPS at all. "No GPS" rules nothing out.
- Ten ESP32 boards have no chip stated and are listed as not placed, the two projects disagree about
  four boards' flash size, and USB ids are sometimes copied between board definitions, so softer facts
  only change the order and never rule a board out.
- Revisions the lists do not separate (a Heltec V4 and a V4.3) cannot be told apart at all.

There are no annotated photographs: none are published under a licence this app could include, and
drawing boards from memory would invite exactly the mistake the guide is for.

**Boards that say the same thing.** RAK3401 boards (the 1 W core) have been found shipped carrying the
RAK4631's bootloader, and Meshtastic's RAK3401 firmware announces the RAK4631's name too, so a RAK3401
can look exactly like a RAK4631. The two need different firmware and different bootloader updates. When
a board announces itself as a RAK4631 the app asks once which it is; the answer holds until the board
is unplugged. If the file's name then mentions the other model, the confirmation says so.

*Choose board by hand* is there for that last case and for overriding a wrong guess. It lists the nRF52
models; ESP32 and Pico boards appear when searched for, for anyone who wants to see their board's name.

Whether an nRF52 board is in its bootloader or running firmware is judged from what it shows on USB: a
drive means bootloader; otherwise the name, where it is known to belong to only one of the two;
otherwise the id, where that is reliable. The Seeed Wio Tracker L1 uses the same id for both, so when
the app cannot tell it asks the board to enter its bootloader anyway (a bootloader ignores the
request), and if nothing answers as a bootloader it asks and tries once more.

## Erase everything first

Ticking *Erase everything first* gives a fresh install.

**ESP32:** the whole flash chip is erased before writing.

**nRF52:** a bootloader's serial update erases only the room the new firmware needs and cannot reach
the pages where firmware keeps settings, identity and contacts. So the app first sends a 364-byte
program of its own as if it were firmware (`tools/eraser/erase.S`). It erases every page between itself
and the bootloader, then restarts the board into its bootloader, and the app flashes the real firmware.
The board is off USB for about 20 seconds while it erases. It asks for the bootloader's serial-only
mode, the one without a USB drive: a phone mounts a bootloader's drive, and Samsung phones then warn
"A USB storage device was removed unsafely" when flashing makes it disappear. (A board put in its
bootloader by double-tapping RESET does show its drive, and that harmless warning can still appear.)

- The upper limit is the bootloader address the chip itself records (UICR). If that is not a
  page-aligned address above the program and inside the chip, nothing is erased.
- The bootloader, the SoftDevice below the program, and the pages above the bootloader are never
  touched. Any fault ends in "restart into the bootloader".
- It does not reach a separate (QSPI) flash chip. MeshCore companion firmware keeps contacts there on
  the T-Echo, Nano G2 Ultra, ThinkNode M1, Wio Tracker L1 and Xiao nRF52; MeshCore publishes a
  `…_QSPIFlash_Format` package for each, which this app can flash like any other package.
- `tools/make_eraser.py` builds the program with GNU `as` and runs it in a CPU emulator (Unicorn) at
  both addresses a bootloader can place it, with eight implausible bootloader addresses and five fault
  entries, and writes the binary only if each run erased exactly the expected pages.

**Pico:** not offered; a Pico is wiped with Raspberry Pi's own `flash_nuke.uf2`, copied to its drive.

It also sets up MeshCore nodes over the same cable: a settings form for repeater, room server and
sensor firmware, saved settings files that can be loaded onto the next node, and a serial console.

It needs no permissions beyond USB access: no network, no location, no storage. Files are opened
and saved through Android's own file picker.

Mobile Mesh Flasher is an independent project under the MIT licence (`LICENSE`, `THIRD_PARTY.md`). It is not
affiliated with the MeshCore or Meshtastic projects, or with any board maker. Its look follows meshcore.io.

## Where to get firmware

The app has no network access, so it does not download firmware. *Where to get firmware*, beside
*Choose file*, lists where it is published, and each entry opens in the browser:

| Source | What it is |
| --- | --- |
| [MeshCore's flasher](https://flasher.meshcore.io) | official firmware; pick board and role, then use its Download button |
| [MeshCore releases](https://github.com/meshcore-dev/MeshCore/releases) | every release, as separate files |
| [Meshtastic releases](https://github.com/meshtastic/firmware/releases) | official firmware; give the app the zip for your board's chip |
| [EasySkyMesh](https://easyskymesh.com) | community low-power builds of MeshCore |
| [ZephCore](https://github.com/liquidraver/ZephCore/releases) | community port of MeshCore to Zephyr; settings do not carry over |
| [OTAFIX bootloaders](https://github.com/oltaco/Adafruit_nRF52_Bootloader_OTAFIX/releases) | nRF52 bootloader updates |

The community entries were asked for by users. ZephCore's nRF52 files (`.uf2` and `.zip` for the RAK4631
and Wio Tracker L1, release 1.19.1) were checked to be accepted by this app; they have not been flashed
with it. Listing a project is not an endorsement of it.

## Flashing from a phone without this app

Both projects' web flashers can reach some boards from Chrome on Android, and for a plain flash that may
be all you need. As read from each flasher's code on 2026-12-26, not tested:

- **MeshCore's web flasher** uses WebUSB on Android with a serial polyfill for boards whose USB port is
  the chip's own (USB CDC): nRF52 boards and ESP32 boards with native USB. The polyfill has no drivers
  for USB-serial bridge chips (CP210x, CH34x/CH910x, FTDI), which boards such as the Heltec V3 use.
- **Meshtastic's web flasher** relies on the browser's own Web Serial, which Chrome on Android gained
  only recently and only on phones that expose wired serial ports.

What this app adds: it works offline and with bridge-chip boards, erases an nRF52 board completely,
updates bootloaders with checks, picks the files out of a Meshtastic zip, and sets up MeshCore nodes.

## Taking a new board to a deployed node

1. **Bootloader** (optional, boards with a published OTAFIX bootloader): pick the bootloader update
   `.uf2`, check the board the app says it is for, press *Update bootloader*.
2. **Firmware**: pick the companion, repeater, room server or observer firmware, tick *Erase everything
   first* for a fresh install, and press *Flash*.
3. **Settings** (repeater, room server, sensor): open *Node settings*, connect, then either edit the
   form or load a saved settings file, and press *Write changes and restart node*.
4. **Check**: connect again. The node card shows firmware, role, public key and, on nRF52 boards,
   the bootloader version.

Companion firmware has no text command line on USB (its settings travel inside the MeshCore app's
own protocol), so companions are flashed here and set up from the MeshCore app.

## Meshtastic firmware

Meshtastic's nRF52 files (`.uf2`, `-ota.zip`) and Pico files (`.uf2`) are ordinary files of those kinds
and need nothing special. A full Meshtastic install on an ESP32 board is three files:

1. `firmware-<board>-<version>.factory.bin`, the full image, written at `0x0`. Choose this as the file.
2. the update helper (`mt-<chip>-ota.bin`, or `bleota….bin` in older releases), which lets the board
   take later updates over Bluetooth or Wi-Fi;
3. `littlefs-<board>-<version>.bin`, the filesystem image holding the board's web pages.

**The easy way: give the app the release zip.** Meshtastic publishes one zip per chip family
(`firmware-esp32s3-<version>.zip` holds 237 files for 58 boards). Choose that zip as the file: the app
lists the boards in it, by Meshtastic's own names, and takes out the files for the one you pick. The
update helper is whichever helper in the zip is built for the firmware's chip, and each extra is placed
from the firmware's partition table as below; one that does not fit is left out and reported. The zip
is read by its table of contents from a copy in the app's cache, which is deleted afterwards, so a
170 MB zip is never held in memory. The same works for the nRF52 and Pico zips, which need one file.

**By hand**, the three files can still be chosen one at a time. Add 2 and 3 with *Add extra file*. Where they go differs from board to board, so the app does not
keep a table: it reads the partition table inside the `.factory.bin` and puts the helper in the second
application slot and the filesystem in the filesystem partition. It refuses a helper built for another
chip, a filesystem image whose declared size is not that partition's size (one built for another board),
anything that does not fit or overlaps, and the helper chosen as the main file (on its own it would
replace the firmware). Extra files are optional: the `.factory.bin` alone gives a working node, without
the helper.

A plain `firmware-<board>-<version>.bin` is Meshtastic's app-only update and is written at `0x10000`,
as for MeshCore.

The node settings screen is for MeshCore's text command line. Meshtastic nodes are set up from the
Meshtastic app; the console still works as a plain serial monitor.

## Where the board list comes from

`core/.../BoardCatalog.kt` is generated by `tools/make_catalog.py`; nothing in it is typed in from
memory. Its inputs are MeshCore's flasher configuration (board names, chip type, and for nRF52 boards the
SoftDevice version and the bootloader files offered), MeshCore's `boards/*.json` (largest firmware size,
SoftDevice linker script) and the OTAFIX bootloader's `board.h` files (the Board-ID and USB id each
bootloader carries). The generator stops if the firmware repository and the flasher disagree about a
board's SoftDevice version. Meshtastic's boards come from its web flasher's `hardware-list.json` (name,
chip type and, for nRF52 boards, the SoftDevice version, which fixes where firmware starts). The USB
names come from both firmware repositories' `boards/*.json` (what running firmware announces) and from
the bootloader's `board.h` (what the bootloader announces). What each board carries (screen, radio chip,
GPS) is what its firmware is built to drive: for Meshtastic the board's `variant.h`, read with the
board's own build flags so that boards sharing a header come out right; for MeshCore the `DISPLAY_CLASS`,
`RADIO_CLASS` and GPS pins of every build the flasher offers for the board. The hardware model number
each Meshtastic build reports comes from the same hardware list.

Two entries are merged when the app would treat them identically (same chip family and layout) and
their names are equal once case, punctuation and a few filler words are set aside, or once one of them
drops its own maker's name. Because merged entries are flashed the same way, a wrong merge could only
mislabel a row, never change what is written.

```
python tools/make_catalog.py <MeshCore flasher config.json> <MeshCore checkout> <OTAFIX checkout> \
                             <Meshtastic hardware-list.json> <Meshtastic firmware checkout>
```

For an ESP32 board the catalogue holds only a name. Everything that matters is read from the hardware
when flashing starts: which chip it is, and how big its flash is. Firmware built for a different chip
is refused whatever board was chosen, as is a full image built for more flash than the board has.

## How each family is flashed

**ESP32 family.** The app talks to the bootloader built into the chip's ROM: reset into download
mode, identify the chip, read the flash chip's size, erase, write compressed data, then ask the chip
for an MD5 of what it holds and compare it with the file. A full image is written at `0x0`, an
app-only update at `0x10000`. Boards with the chip's own USB port get their watchdogs turned off
first, as esptool does. Boards whose USB goes through the chip's USB-OTG port (not its serial port)
must be put in download mode by hand: hold BOOT, tap RESET.

**nRF52840.** The app asks the running firmware to restart into its bootloader (open the
serial port at 1200 baud, drop DTR), waits for the board to come back as a bootloader device, and
sends the firmware with Nordic's legacy serial DFU: the same protocol as
`adafruit-nrfutil dfu serial`. A `.uf2` is unpacked and sent the same way. The bootloader checks a
CRC of the firmware before it will start it. If the firmware never answers the 1200-baud request,
double-tap RESET to enter the bootloader by hand.

Application firmware never touches a RAK board's bootloader: `.zip` packages that replace the
bootloader or SoftDevice are refused, as is an application `.uf2` aimed at any other address.

**nRF52840 bootloader updates.** A bootloader update `.uf2` (the `update-…_nosd.uf2` files from
Adafruit-style bootloader releases, including OTAFIX) is recognised by its UF2 family. The app
extracts the bootloader and sends it with the same serial DFU in bootloader mode. Before sending
anything it requires that:

- every block belongs to the bootloader family, and none targets flash outside the bootloader's own
  area (so a file that bundles a SoftDevice is refused);
- the code starts at `0xF4000` with a plausible start-up table;
- the UICR words naming the bootloader address and MBR parameter page are unchanged, and the
  settings block names RAK's USB id (the two checks the bootloader applies to the same file on its
  USB drive);
- the `Board-ID` inside the bootloader matches the board chosen on screen.

Differences from copying the file onto the board's USB drive: the board's serial DFU stages the new
bootloader where the application starts, so the application is erased and must be flashed again
afterwards (settings live at the top of flash and are not in the erased part). The MBR then copies
the bootloader into place, exactly as it does for the drive method.

**After the update the board stays off USB.** With no firmware to start, a stock Adafruit bootloader
shows up on USB, but an OTAFIX bootloader waits for a Bluetooth update instead (its `main.c` defaults to
OTA when there is no valid application and no explicit request). So the app expects the board to leave
USB and stay away, asks for a double-tap of RESET, and watches for up to three minutes. When the board
returns, its USB name is compared with the name the new bootloader announces: a changed name confirms
the update; an unchanged one proves nothing when the same board's bootloader was only brought up to
date. Then flash firmware.

A Board-ID may contain a space ("TRACKER L1", the Wio Tracker L1); it is read to the end of its line.

## Copying onto a board's drive

A Pico's boot ROM has no serial update: it takes a `.uf2` copied onto the USB drive it shows when plugged
in with BOOTSEL held. The app does this through Android's folder chooser, so Android writes the file
exactly as a file manager would. The same route is offered for nRF52 `.uf2` files (firmware or a
bootloader update) as an alternative to serial DFU; it is the method the bootloader's authors recommend,
and unlike serial DFU it leaves the board's firmware in place during a bootloader update.

Before copying, the app reads the drive's `INFO_UF2.TXT`. A folder without one is refused. A Pico file
only goes to a Pico's drive and an nRF52 file only to an nRF52 drive. If an nRF52 drive names a
different board from the one chosen, the app asks before copying, because a board can legitimately
carry another model's bootloader. A board restarts as soon as it has the whole file, so the drive
disappearing is taken as "accepted"; a drive that is still there afterwards means the board ignored
the file.

## Node settings and console

The settings form is built from what the node reports. Each field maps to one command from MeshCore's
`docs/cli_commands.md` (`get name`, `set radio …`, `password …`). Only fields that differ from the
node are written, every value is checked before anything is sent, the node's answer to each command
is logged, and the settings are read back afterwards. A setting the node's firmware does not have is
left off the form.

A saved settings file is a small JSON document of setting names and values. It never contains a
node's identity: the private key is not read, so each node a file is loaded onto keeps its own. The
admin password is included only if you typed one and agree to store it in plain text.

**Path hash size.** MeshCore's default is a 1-byte path hash, the ID a node writes into packet paths
to identify itself. There are only 256 of those, so in a busy area several repeaters share one and
other repeaters and maps cannot tell them apart. When a node is read and found on 1 byte, the app says
so, strongly recommends 2 or 3 bytes, and switches with one tap. It explains that the node still
forwards 1, 2 and 3-byte packets either way, and names the trade-offs MeshCore documents: a shorter
longest flood path (64, 32 or 21 hops) and that firmware 1.13.0 and older drops packets with longer
hashes. Each node is asked about once. The app does not change the setting by itself when flashing:
a setting can only be written once the firmware is running, and that should be the owner's decision.

**Identity key.** A node's private key is its identity; its public key, the address other nodes know
it by, follows from it. *Identity key* offers three things: give the node a new random key, enter a key
(128 hex characters, MeshCore's own format), and show the node's key so it can be backed up or moved to
a replacement board. A new key is generated the way the firmware generates one (SHA-512 of 32 random
bytes, clamped). The node checks any key itself, keeps its old one if it refuses, and reports the new
public key; the change takes effect at the next restart. The private key is shown on screen only when
asked for: it is never written to the log or to a saved settings file, and reading the settings never
asks the node for it.

The console is a plain serial terminal at 115200 baud: typed lines are sent, whatever the board prints
is shown. It works with anything that has a text command line, not only MeshCore.

The regional radio presets are a snapshot of MeshCore's community list. The app has no network access
and cannot refresh them; check a preset against your local mesh.

## Layout

```
core/   the flashing engines, file readers and the MeshCore command-line client; plain Kotlin, no Android
app/    the three screens (flash, node settings, console), USB discovery and permission, the USB serial adapter,
        and copying to a bootloader drive
tools/  make_goldens.py: regenerates the reference files the core tests compare against
        make_meshtastic_goldens.py: the same for the Meshtastic request, built by Meshtastic's own library
        make_catalog.py: regenerates the board catalogue from the two projects' published lists
        board_features.py: reads each board's screen, radio chip and GPS from the two firmware sources
        make_eraser.py + eraser/erase.S: builds the nRF52 erase program and checks it in a CPU emulator
```

## Tests

`./gradlew :core:test` runs on a PC with no phone or board.

- The nRF52 engine must send, byte for byte, what `adafruit-nrfutil` sends for the same package.
- For the two real OTAFIX release files in the test resources, the extracted bootloader must equal the
  one in the same release's official serial package except for blank padding, and the bytes sent
  must equal what `adafruit-nrfutil` sends for a bootloader package.
- Every ESP32 command must match, byte for byte, what `esptool` sends.
- For each of the seven chip variants, the chip's memory layout, the register conversation that reads
  the flash chip's id, and the watchdog shut-off sequence must match recordings of esptool doing the
  same against that chip's ROM class.
- The generated catalogue is checked for the counts, layouts and bootloader identities it should hold.
- Board recognition is tested with the USB names and ids two real boards reported (a Seeed Wio Tracker
  L1 Pro, whose bootloader and firmware share one id, and a RAK4631): bootloader or firmware, the
  layout a name gives, and that a name used by boards with different layouts decides nothing.
- The identification guide is tested with a Heltec V3's and a Heltec V4's readings: the right board must
  be among the best fits, a board on another chip must be gone, and every listed ESP32 board must be
  either a candidate for its chip or named as not placed. Reading a board's identity is run against the
  simulated bootloader, whose flash must be untouched afterwards.
- The erase image is checked for shape here; what the program does is proved by `tools/make_eraser.py`.
- Set `MOBILEMESHFLASHER_REAL_FIRMWARE` to a folder of real MeshCore `.bin` files to check they are read as
  the chips they were built for (done once with eight release files for ESP32, S3 and C3).
- Set `MOBILEMESHFLASHER_MESHTASTIC_FILES` to a folder of real Meshtastic release files (`.factory.bin`,
  `littlefs-*.bin`, the update helper, the `.mt.json` manifest, and nRF52/Pico files). The planned
  address of every extra file must equal the one in Meshtastic's own manifest, each filesystem image
  must be refused beside another board's firmware, and the nRF52 and Pico files must be accepted for
  their boards (done once with release 2.8.3: Heltec V3, T-Beam, RAK4631, Pico).
- A three-file install is written through the simulated ESP32 bootloader and each file is checked at
  its own address.
- Set `MOBILEMESHFLASHER_MESHTASTIC_ZIPS` to a folder of real Meshtastic release zips. Every board in
  every zip is selected, and for every ESP32 board the file chosen for each slot and the address
  planned for it must equal what that board's own `.mt.json` manifest inside the zip says. Done once
  with release 2.7.26: all 58 ESP32-S3 and 15 ESP32 boards agree (146 extra files), and the 44 nRF52
  and 4 Pico boards each yield their `.uf2`.
- A simulated ESP32 ROM bootloader decompresses what the engine writes and checksums it, so a
  whole flash, erase and verify can be followed end to end, along with the failure cases.

- A simulated MeshCore node, written from the firmware's own serial loop and command handler, checks
  the settings logic: reading, writing only what changed, refusing invalid values, and the saved-file
  round trip. Debug builds can open the settings screen and console against it
  (`am start -n org.mobilemeshflasher.app/.ConfigActivity --ez simulate true`), which is how those screens
  were exercised in an emulator.

- The Meshtastic request is checked against Meshtastic's own Python library: the two frames the app
  sends are byte-for-byte the library's, and the answers the tests read were built with the library's
  copy of the protocol, including start-up log text holding the frame marker bytes, an answer arriving
  one byte at a time, one cut short, and old firmware that sends no build name. The hardware list's
  model numbers are checked against the protocol's own numbering.

The reference files in `core/src/test/resources/golden` come from those tools themselves; see
`tools/make_goldens.py` and `tools/make_meshtastic_goldens.py`.

## Build

```
./gradlew :app:assembleDebug     # needs JDK 17 and the Android SDK (local.properties: sdk.dir=...)
./gradlew :app:assembleRelease   # the release build; signed if a signing key is configured
```

A release build is signed when `~/.mobilemeshflasher/keystore.properties` exists (or the file named by
`MOBILEMESHFLASHER_KEYSTORE_PROPERTIES`), with `storeFile`, `storePassword`, `keyAlias` and
`keyPassword`. The project's own key is not in this repository; without a key the release build is left
unsigned.

## What has run on real boards

On the owner's phone (2026-12-24):

- **RAK4631, version 0.7.0:** four runs of erase-then-flash (MeshCore 1.19 companion, repeater, room
  server, and a custom power-saving repeater build). Each time the erase program was accepted, the
  board came back in its bootloader about 18 seconds later, and the firmware then flashed and started.
  Node settings worked against the repeater.
- **RAK3401 that arrived carrying the RAK4631's bootloader, version 0.7.0:** the app refused the
  RAK3401 bootloader file until the board was chosen by hand, then sent it over the cable. The board
  left USB and stayed off it until RESET was double-tapped; its drive then reported "WisBlock RAK3401
  Board", OTAFIX 2.3. This is the first bootloader update this app has done on real hardware. The same
  file was then also copied to the drive, and RAK3401 firmware erased-and-flashed, both successfully.
- **Heltec V4.3, Meshtastic 2.7.26, version 0.9:** the first Meshtastic install on real hardware, from
  the release zip. The app took the three files for `heltec-v4` out of the 170 MB zip, erased the flash,
  and wrote and verified each: the firmware at 0x0, the update helper at 0x650000 and the filesystem
  image at 0xC90000.
- **The same Heltec V4.3, version 0.9:** flashed back to a merged MeshCore companion image with a full
  erase, written and verified, so the ESP32 route has gone both ways on one board.
- **Heltec V4 (ESP32-S3, 16 MB), version 0.7.0:** the first ESP32 flash on real hardware. Chip and
  flash size were read from the board, the whole flash erased (51 s), a merged MeshCore companion image
  written at 0x0 (12.7 s) and verified against the file.
- **Seeed Wio Tracker L1 Pro, version 0.7.0:** two erase-then-flash runs (companion `.uf2`, repeater
  package) worked, with the bootloader and firmware told apart correctly.
- **Seeed Wio Tracker L1 Pro, version 0.6.0:** a companion `.uf2` and a repeater package were both
  accepted. That version took the running firmware for the bootloader (same USB id) and so reported
  "back in its bootloader" and refused node settings; fixed in 0.7.0.
- **Found in use and fixed in 0.8.0:** the Wio Tracker L1's bootloader file was refused because its
  Board-ID, "TRACKER L1", was read only up to the space; a new RAK3401 was recognised as a RAK4631
  (see "Boards that say the same thing"); the erase step left a bootloader drive mounted, which made
  the phone warn about unsafe removal; and after a bootloader update the app reported the board as
  not having come back, when staying off USB is what an OTAFIX bootloader does.

Not yet run on a real board: everything new in 0.8.0 (including the erase program's change to the
serial-only bootloader mode, the identity key actions, and the wait-for-double-tap after a bootloader
update), ESP32 boards other than the Heltec V4 (including any with a USB-serial bridge chip), Pico drive copy on a real phone, and Meshtastic's three-file install. Meshtastic's ESP32 install was
checked against every ESP32 and ESP32-S3 board's own manifest in release 2.7.26 (73 boards), and the
real release zip was opened and a board picked from it in an emulator. One Meshtastic install has been
written to a real board (the Heltec V4.3 above); nRF52 and Pico boards have not had Meshtastic
firmware from this app.

The identification guide's two requests to a board have not run on one either: reading an ESP32's chip
and flash size (it uses the connection code that flashed the Heltec boards above, without the writing),
and asking Meshtastic firmware what it is (new in 1.2.0). The Meshtastic request is checked against
Meshtastic's own library and its firmware source, not yet against a running node.

A bootloader update that goes wrong can need a debug probe (SWD) to recover. If a flash or the erase
step stops part-way, both chip families stay recoverable: the ESP32's ROM bootloader cannot be
overwritten, and this app never touches the nRF52's bootloader (double-tap RESET to return to it).
