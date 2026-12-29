# How it works

The front page says what the app does. This is how, and why it does it that way.

- [Recognising a board](#recognising-a-board)
- [Flashing ESP32 boards](#flashing-esp32-boards)
- [Flashing nRF52 boards](#flashing-nrf52-boards)
- [nRF52 bootloader updates](#nrf52-bootloader-updates)
- [Copying onto a board's drive](#copying-onto-a-boards-drive)
- [Erasing everything](#erasing-everything)
- [Meshtastic firmware](#meshtastic-firmware)
- [Going online](#going-online)
- [Staying alive during a flash](#staying-alive-during-a-flash)
- [Android's questions about USB](#androids-questions-about-usb)
- [Node settings](#node-settings)
- [MeshOMatic Conduits](#meshomatic-conduits)
- [Meshtastic nodes that report to a map](#meshtastic-nodes-that-report-to-a-map)
- [Telling what is running](#telling-what-is-running)
- [Identifying a board](#identifying-a-board)
- [Where the board list comes from](#where-the-board-list-comes-from)
- [What has run on real boards](#what-has-run-on-real-boards)

## Recognising a board

The app works the board out from the cable and the file, so nobody has to pick from a list.

The **board on the cable** comes first. A file left over from the last board must not decide what this one is;
an early version let it, which hid a plugged-in Heltec V4 behind an nRF52 file. The **file** decides only when
nothing is plugged in, or when the board's USB id is one that ESP32 and nRF52 boards share.

**nRF52 boards** are recognised by the name they announce, which gives the one thing that differs between them:
where firmware starts (SoftDevice v6 or v7). Related boards share a name (every RAK4631-based board says
"WisCore RAK4631 Board"), and a name is only used when every board that announces it has the same layout. A
board the app cannot recognise can still take a `.zip` update package, which the bootloader places itself.
Only a `.uf2` and the erase need the model.

**ESP32 boards** mostly cannot be named. Their USB port belongs either to a bridge chip or to the ESP32 itself,
and both say the same thing on every board. The exception is a board whose firmware runs the USB port (Arduino's
"USB mode 0"): it announces its board definition's name. In MeshCore's builds that is the Station G2 and G3,
T-Beam 1W, Vision Master E213 and E290, and Wireless Tracker v2, and the app recognises those outright.

**Pico boards** say which chip they have on their drive.

**Boards that say the same thing.** RAK3401 boards (the 1 W core) have been found shipped carrying the RAK4631's
bootloader, and Meshtastic's RAK3401 firmware announces the RAK4631's name too, so a RAK3401 can look exactly
like a RAK4631. The two need different firmware and different bootloader updates, so when a board announces
itself as a RAK4631 the app has to find out which it is:

1. **Its bootloader** settles it, if that is a RAK3401's: nothing puts that name on a RAK4631 by itself. An nRF52 board
   gives the same USB serial number in its bootloader and in firmware, so the app remembers, on the phone, what each
   board's bootloader called itself, and knows the board again whatever firmware it runs.
2. **You** are asked, once for each board; the answer is remembered the same way. Meanwhile the app asks the firmware
   on it, since Meshtastic's does know that it was built for a RAK3401.
3. **When flashing**, the board restarts into its bootloader. If that contradicts the answer, the app stops before
   anything is sent.

**Bootloader or firmware?** An nRF52 board showing a drive is in its bootloader. Otherwise the name decides,
where it is known to belong to only one of the two, and then the id, where that is reliable. The Seeed Wio
Tracker L1 uses one id for both, so when the app cannot tell, it asks the board to enter its bootloader anyway
(a bootloader ignores the request), and if nothing answers as a bootloader it asks and tries once more.

**The file's name.** Both projects name their files to a pattern (`heltec_v4_repeater-v1.19.0-a292187-merged.bin`,
`firmware-heltec-v3-2.7.26.54e0d8d.factory.bin`), so the app can say what was picked and point out a clash with
the board on the cable. A name is a label, not proof, so it never decides what is written, and a board is only
named when the file's own word for it is exactly one the app knows.

## Flashing ESP32 boards

The app talks to the bootloader built into the chip's ROM, the same one `esptool` uses: reset into it, identify
the chip, read the flash chip's size, erase, write compressed data, then have the chip checksum what it holds
and compare that with the file. A full image is written at `0x0`, an app-only update at `0x10000`.

Getting a board into its bootloader depends on what drives its USB port:

| USB port | How |
| --- | --- |
| A bridge chip (CP210x, CH34x, CH910x, FTDI), as on a Heltec V3 | the two serial control lines, wired to reset and boot |
| The chip's own (Heltec V4 and most S3, C3 and C6 boards) | the chip's USB port decodes the same two lines itself. Its watchdogs are then turned off, as `esptool` does, or a long erase can end in a surprise reset |
| The firmware's (Station G2 and the others above) | set the port to 1200 baud. The firmware restarts into the bootloader and the board comes back as a new USB device. The bit that keeps it there is cleared before the final restart, as `esptool` does |

**When data gets garbled on the way**, by a long cable or an adapter, the board says so and the app sends that block
again. If a board with a bridge chip cannot be written at full speed (921,600 baud) at all, the app starts over at
460,800 and then at 115,200, and says that it is doing so. The same fault twice running is taken for the board's own
and reported.

**A file that is refused** (the wrong chip, too little flash) is refused before anything is written, and the board is
then restarted into the firmware it had.

**App-only updates** lean on what the board already holds, so the app reads that first (a few kilobytes):

- No partition table: the board was erased or never flashed, and the update would not start. Refused.
- The table gives firmware a different address, or less room than the file needs. Refused.
- The board last took an update over Wi-Fi, and so starts from its *second* firmware slot. New firmware in the
  first would never run. The note saying which slot to start is blanked after the new firmware is verified,
  which sends the board back to the first. Doing it last means a flash cut short leaves the old firmware running.

Erasing first is refused for an app-only file: it would remove the bootloader and partition table too.

## Flashing nRF52 boards

The app asks the running firmware to restart into its bootloader (set the port to 1200 baud, drop DTR), waits
for the board to come back as a bootloader, and sends the firmware with Nordic's legacy serial DFU, the protocol
of `adafruit-nrfutil dfu serial`. A `.uf2` is unpacked and sent the same way. The bootloader checks the
firmware's CRC before it will start it.

It does not report its verdict over the cable. A board that restarts and appears as running firmware accepted
it; one that stays in, or returns to, its bootloader did not.

Application firmware never touches the bootloader: packages that replace the bootloader or SoftDevice are
refused, as is an application `.uf2` aimed at any other address.

## nRF52 bootloader updates

A bootloader update (the `update-…_nosd.uf2` files from Adafruit-style bootloader releases, including OTAFIX) is
recognised by its UF2 family, extracted, and sent with the same serial DFU in bootloader mode. Before anything
is sent, the app requires that:

- every block belongs to the bootloader family and none targets flash outside the bootloader's own area, so a
  file that bundles a SoftDevice is refused;
- the code starts at `0xF4000` with a plausible start-up table;
- the UICR words naming the bootloader's address and the MBR parameter page are unchanged, and the settings
  block names the expected USB id: the checks the bootloader itself makes when the file is copied to its drive;
- the `Board-ID` inside is one that this board takes, and the bootloader now installed does not say it belongs
  to a different board.

Serial DFU stages the new bootloader where the application starts, so the firmware is erased and has to be
flashed again. Settings live at the top of flash and are not in the erased part.

**Afterwards the board stays off USB.** With no firmware to start, a stock Adafruit bootloader shows up on USB,
but an OTAFIX one waits for a Bluetooth update instead (its `main.c` defaults to OTA when there is no valid
application and no explicit request). So the app expects the board to stay away, asks for a double-tap of RESET,
and watches for up to three minutes. The name the board then announces is compared with the new bootloader's: a
changed name confirms the update; an unchanged one proves nothing when the same bootloader was only brought up
to date.

## Copying onto a board's drive

A Pico's boot ROM has no serial update. It takes a `.uf2` copied onto the USB drive it shows when plugged in with
BOOTSEL held. A Pico already running MeshCore or Meshtastic can be sent there by the app instead: the Arduino core
both projects build on restarts into the bootloader on the same 1200-baud request the other boards take.

The app watches for the drive to appear and opens Android's folder chooser on it, so Android writes the file exactly
as a file manager would. The same route is offered for nRF52 `.uf2` files; it is the one the bootloader's authors
recommend, and for a bootloader update it leaves the board's firmware in place.

The drive's `INFO_UF2.TXT` is read first. A folder without one is refused, a Pico file only goes to a Pico, and an
nRF52 file only to an nRF52. If an nRF52 drive names a different board, the app asks, because a board can
legitimately carry another model's bootloader. A board restarts as soon as it has the whole file, so the drive
disappearing means "accepted"; one still there afterwards means the board ignored the file.

## Erasing everything

**ESP32:** the whole flash chip is erased before writing.

**nRF52:** a serial update erases only the room the new firmware needs, and cannot reach the pages where firmware
keeps settings, identity and contacts. So the app first sends a 364-byte program of its own as if it were
firmware (`tools/eraser/erase.S`). It erases every page between itself and the bootloader, then restarts the
board into its bootloader, and the app flashes the real firmware. The board is off USB for about 20 seconds
meanwhile.

- The upper limit is the bootloader address the chip itself records (UICR). If that is not a page-aligned address
  above the program and inside the chip, nothing is erased.
- The bootloader, the SoftDevice below the program, and the pages above the bootloader are never touched. Any
  fault ends in "restart into the bootloader".
- It asks for the bootloader's serial-only mode, the one without a drive: a phone mounts a drive, and Samsung
  phones then warn "A USB storage device was removed unsafely" when flashing makes it disappear.
- It does not reach a separate (QSPI) flash chip. MeshCore companion firmware keeps contacts there on the T-Echo,
  Nano G2 Ultra, ThinkNode M1, Wio Tracker L1 and Xiao nRF52; MeshCore publishes a `…_QSPIFlash_Format` package
  for each, which this app can flash like any other.

**Pico:** not offered; a Pico is wiped with Raspberry Pi's own `flash_nuke.uf2`, copied to its drive.

## Meshtastic firmware

A full Meshtastic install on an ESP32 board is three files: the `.factory.bin` at `0x0`, the update helper
(`mt-<chip>-ota.bin`, or `bleota….bin` in older releases), and the filesystem image (`littlefs-….bin`).

**From a release zip.** Meshtastic publishes one zip per chip family (`firmware-esp32s3-<version>.zip` holds 237
files for 58 boards). The app lists the boards in it, the one on the cable first when it is known, and takes out
the files for the one picked. The update helper is whichever one in the zip is built for the firmware's chip. The
zip is read by its table of contents from a copy in the app's cache, so 170 MB is never held in memory.

**By hand**, the three can be chosen one at a time, under *Advanced*.

Either way the extra files are placed from the partition table inside the firmware itself, not from a table in
the app. A helper built for another chip, a filesystem image made for another partition size, anything that does
not fit or overlaps, and a helper chosen as the main file (on its own it would replace the firmware) are refused.

## Going online

Android has no question for internet access: an app declares it at installation, or can never have it. So the app has a
question of its own. It is offline until you say yes, everything that goes online passes through one place in the code
that checks for that (`app/.../online/Web.kt`), and the switch is at the bottom of the main screen.

It talks to these servers, over https only, and only while you use the feature:

| Server | For |
| --- | --- |
| `api.github.com`, `github.com` and where that sends downloads | the release lists and files of MeshCore, Meshtastic, ZephCore and OTAFIX |
| `observer-fw.gessaman.com` | the observer project's own list and files |
| `map.meshomatic.net` | MeshOMatic's list of boards for its Conduit firmware, its radio presets, and the firmware; and, if you choose to, how your Conduit stands on the site, or a log you send |
| `tile.openstreetmap.org` | the map's pictures: the squares in view, two at a time |
| `nominatim.openstreetmap.org` | looking up a place by name, when you ask for it |

What they learn is what any website learns: the phone's internet address, its language, that this app is asking, and
which file or part of the map. Nothing else about you, your boards or your nodes is sent, with two exceptions, both for
Conduits and both only when you tap for them:

- *Ask the site how it stands*, on the page about claiming a Conduit, sends that Conduit's public key to MeshOMatic. The
  Conduit sends it there itself as well.
- *Send to MeshOMatic*, under the log of a Conduit, sends that log. You make an upload code in your account on the site and
  bring it to the app, so the app has nothing to do with the account; the code lasts 15 minutes and is good for five logs. The log
  is the one you see and could copy or share, which holds no network names, passwords, codes or places. The app's version, the
  phone's model, the kind of board and the Conduit's public key go with it. The site removes from it what looks private, shows it
  to you and to its admins, and deletes it after 90 days, or when you do. (`core/.../conduit/LogUpload.kt`)

**Downloading firmware.** Only releases their publishers call stable are offered; Meshtastic's newest is often a test
release, and is passed over. Which file is for which board is worked out from the file names, in `FirmwareFeed.kt`: for
an ESP32 board the full image, for an nRF52 one the update package, for a Pico the `.uf2`. A build for a special purpose
is listed under its own name, and so are ZephCore's two for the Heltec V4: the V4.3 has another transmit amplifier, which
MeshCore's one build finds out for itself. Files from GitHub are checked against the SHA-256 it gives for them. A Meshtastic release
zip stays on the server: the app reads its table of contents and fetches only the files for your board, some 6 MB of
170. What was downloaded stays on the phone for a while, so firmware fetched at home can be flashed where there is no
signal. After that it is a file like any other, with the same checks and the same question before flashing.

**The map** is OpenStreetMap's. The pin stays in the middle and the map moves under it, which is more exact than a
fingertip. Coordinates can also be pasted into the search box, in the forms map apps give them. The place is only put in
the form, to five decimals (about a metre); it reaches the node when you write the changes.

*Where I am now* puts the pin where the phone is. Android asks before an app may know that, and the app has it asked only
when that button is tapped, never before; until you agree it has no access at all. Each tap looks once and stops, and the
map says how exact the answer is. The place itself is not sent anywhere, but the map's server does see which squares
around it are fetched. The code is in `app/.../map/WhereNow.kt`.

## Staying alive during a flash

A flash belongs to the app, not to a screen. While one runs, a foreground service keeps Android from freezing the
app and a wake lock keeps the processor on, so the screen can be turned off and other apps used. Turning the
phone, pressing back, or swiping the app away does not stop it. Three of the app's permissions are for that; Android
grants them without asking, and none gives access to anything of yours. Another, notifications, is only for saying
that a flash has ended. From Android 13 on it stays off unless you tap *Notify me* during a flash.

Android closes an app that was swiped away as soon as its service ends, which is the moment the flash does. So if
nobody is looking when a flash ends, its result is kept in a file and shown when the app is next opened. A flash that
was itself cut off, by the phone switching off for example, is recognised the same way, and the app says that the board
may hold only part of the file.

## Android's questions about USB

Android asks for permission for each new USB connection, and a board that restarts makes a new one, so erasing
and flashing an nRF52 board needs it three times. When a board this app knows appears, Android puts up its own
question ("Open Mobile Mesh Flasher to handle …?"), and a yes there gives access too. The app watches for that one
to come and go, which shows as its own screen being covered, and only asks itself if access is still missing, so the
two do not pile up. Ticking *Always open* stops Android asking for that board at all.

## Node settings

The form is built from what the node reports. Each field maps to one command from MeshCore's
`docs/cli_commands.md`. Only fields that differ from the node are written, every value is checked before anything
is sent, the node's answer to each command is logged, and the settings are read back afterwards. A setting the
node's firmware does not have is left off the form, and one the node refuses stays in it, marked.

The **log** is made to be passed on when asking for help, so it leaves out what says where a node is or who runs it: its
coordinates, owner info, Wi-Fi name, region code and email address, as well as every password. A setting written to one of
those is logged as done, without its value.

**A new node** is one still under the name its firmware gives every node ("Heltec Repeater"); the names are read from the
source of MeshCore and of the observer firmware. For one of those the app asks about the radio settings first, then the
path hash, and marks the admin password. A node never says what its password is, so the app goes by what it has seen: the
mark stays until a password is set here, or you say there is one. What it remembers for this is kept on the phone.

A **saved settings file** is a small JSON document of names and values. It never contains a node's identity, so
each node a file is loaded onto keeps its own. Passwords and tokens are included only if you have just typed them and
agree to store them in plain text.

**Observers.** Observer firmware is a [community build](https://github.com/agessaman/MeshCore) of a repeater or room
server that also reports what it hears to MQTT brokers over Wi-Fi. The app asks each node one question (`get
wifi.ssid`) that only an observer can answer, and then adds its settings to the form: the Wi-Fi network, the region
code, up to six brokers, and what to report. The brokers offered are the ones that node's own firmware lists. What the
firmware has set for each (address, login, the audience of its token) is shown under *Details*, from a copy of the
firmware's list (`core/.../meshcore/BrokerCatalog.kt`, made by `tools/make_brokers.py`), and can be taken as the start of a
broker of your own, to change any part of it. An address or login is only asked for when the chosen broker needs one. The
Wi-Fi password, broker passwords and tokens are never read from the node; you can only type new ones. A card at the top
says whether Wi-Fi is joined and which brokers are taking its reports, and a broker that is not connected says why, in the
node's own words. On a repeater or room server that is not an observer, the end
of the form says so and leads to the firmware that makes it one. That firmware lays out the board's storage in its own
way, so a board that ran something else can lose its settings and key.

**Power.** MeshCore itself has two power settings: sleep between packets, and the GPS timer. The PowerSaving builds
(EasySkyMesh, [IoTThinks/MeshCore](https://github.com/IoTThinks/MeshCore)) add sleep for the receiver, control of the
extra receive amplifier some boards have, a battery voltage below which the node stops repeating, and a timed restart.
Each shows if the node has it, with what the node says about how it is working out: "asleep 73% of the time: listens 34
ms, sleeps 96 ms". Older firmware can answer a question about a setting it does not have with something else (`get
radio.rxps` with the frequency), so an answer is only believed if it has the right form. Setting the GPS timer also
switches the GPS on, so it is only sent when the GPS is to be on. ESP32 boards put their USB port to sleep with the
rest a few minutes after starting; the app says so when you turn sleep on.

**Path hash size.** MeshCore's default is a 1-byte path hash, the ID a node writes into packet paths. There are
only 256 of those, so in a busy area several repeaters share one and cannot be told apart. When a node is found on
1 byte the app says so, recommends 2 or 3 bytes, and switches with one tap. The node forwards 1, 2 and 3-byte
packets either way. The trade-offs MeshCore documents: a shorter longest flood path (64, 32 or 21 hops), and that
firmware 1.13.0 and older drops packets with longer hashes.

**Identity key.** A node's private key is its identity, and its public key follows from it. The app can give the
node a new random key, find one whose public key starts as you like, set one you enter (128 hex characters, MeshCore's own format), or show the key so it can be
backed up. A new key is generated the way the firmware generates one. The node checks any key itself and keeps its
old one if it refuses. The private key is never written to the log or to a saved file, and reading the settings
never asks for it.

**A key that starts as you like** is found by trying: one key in 16 starts with a given character, one in 16 million
with a given six. Keys are written in hex, so only 0-9 and A-F can be had, and MeshCore refuses keys starting `00` or
`FF`. Working out each public key by itself would allow some thousands a second. Instead each of the phone's processor
cores starts at a random private key and goes up in steps of 8, which adds one fixed point to the public key each time;
points either side of a middle one share most of the work, and the one costly step, a division, is done once for 513
keys. That gives millions a second (`core/.../ed25519/KeyWalk.kt`). What is found is worked out again from the private
key alone before it is offered, and half of the private key, the part that signatures are mixed with, is fresh random
bytes. Such a key is as strong as any other. The search works without a node on the cable too, for a companion.

The regional radio presets are a snapshot of MeshCore's community list. The app does not refresh them; check a preset
against your local mesh.

**A board that is starting is left alone.** On the chip's own USB port, the app sends nothing in the first eight seconds after
a board was plugged in, flashed or restarted; it only listens. ZephCore up to 1.19.1 needs that: sent anything while it starts,
it never listens again, not even after a restart ([its fix](https://github.com/liquidraver/ZephCore/pull/136) is in no release
yet). A board that already takes nothing in is restarted by way of its bootloader, which empties its port, and is asked again.

**Answers are matched to their questions.** A node that is busy, say with looking for a Wi-Fi network, answers late but in
order. MeshCore gives back each command before its answer, so the app takes only an answer that comes after the command it
sent. Earlier versions took the next answer that came, and one late one made every later one look wrong.

## MeshOMatic Conduits

A Conduit is a repeater that also connects its mesh to the [MeshOMatic](https://map.meshomatic.net) site. The app does what
the site's own flasher does over USB, and stops where the account begins.

- **Installing.** The site's list says which boards the firmware is for, how well tried it is on each, and which pieces make
  up an installation. Each piece is checked against the SHA-256 the site gives. They become one full image, which goes onto
  a completely erased board, as it does with a fresh installation from the site. Station G2 and G3 are left
  out: MeshOMatic wants checks made on those that this app does not do.
- **The first start.** A Conduit prints its pairing code once, when it makes it, and cannot be asked for it later. So the app
  stays on the line until the board has started, up to a minute and a half. The code changes every hour. It is kept on the
  phone for that long, and is never written to the log, since anyone who has it can claim the board.
- **Setting it up.** Radio preset with its transmit time limit, region code, power, name, admin password, place, and Wi-Fi.
  Everything but the Wi-Fi is written and read back first. Then it joins the network, and the app says whether it cannot
  find the network or was not let in. At the end it is restarted, and has to come back online by itself.
- **Changing it later.** Only what differs is written, and it is restarted only for another network. A new network is
  taken up by that restart rather than while it runs: on a real board, writing everything again to a Conduit that was online
  ended twice in the board leaving USB. If it does so all the same, the app waits for it, notes the reason the board gives for
  its last start, and writes again.
- **Claiming it** happens on the site, with the code and an account there. The app never asks for that account. The site
  takes a code only once it has heard from the Conduit, and only while the Conduit has no owner; after that, the code is
  answered as if it were wrong. That also happens to a board that has been claimed before: a fresh installation makes it a new
  node, but the site knows the board again and usually gives it back to its account without any code. So the app can ask the
  site how it stands, and says which it is.
- **When something goes wrong**, its log can be sent to MeshOMatic from the app; see [Going online](#going-online).
- **As a repeater.** *Node settings* has what a Conduit shares with any other repeater. Its region, Wi-Fi and reporting are
  left to its own setup, and its path hash size to MeshOMatic unless you choose one. With another identity key it is a new
  Conduit to the site, and may have to be claimed again.

A region code is mostly that of an airport, but an area can have its own. The app takes any 3 to 7 letters, digits and hyphens,
which is what the firmware holds. MeshOMatic takes an airport's code, or one of an area on its site, and refuses reports under
any other.

If the board says that its storage or its radio has failed, the app passes that on. The code is in
`core/.../conduit/`.

## Meshtastic nodes that report to a map

A Meshtastic node with Wi-Fi can pass on what it hears to an MQTT server, with the firmware it has. Meshtastic's own map
and many local maps and dashboards are fed that way. The app sets up that part of a node and nothing else; the rest is
the Meshtastic app's business.

Settings travel as Meshtastic's own apps send them, over USB: the node lists its settings when asked for its
configuration, and takes new ones as admin messages addressed to itself, in one transaction that it saves as a whole. It
then restarts, is read again, and what it holds is compared with what was sent. A node takes a group of settings whole, so
what the app has no name for in it (a time server, a fixed address, how exact a place on the map is) is kept byte for byte
and sent back. What the app sends is compared in the tests with what Meshtastic's own Python library sends.

Worth knowing, from the firmware's source (2.7.26):

- While Wi-Fi is on, an ESP32 node's Bluetooth is off.
- A board without Wi-Fi can only report through a phone that runs the Meshtastic app and stays connected to it. The app
  sets it to that.
- The server gets everything heard on the channels chosen, other people's messages included, and the default channel's key
  is public. Being shown on the map is a choice of its own, and takes the owner's consent, which the app sets with it.
- A node that is managed by somebody takes no settings over USB. The app says so and changes nothing.

[PotatoMesh](https://github.com/l5yth/potato-mesh) works the other way round: its own program reads a node over Wi-Fi,
Bluetooth or USB. For that a node only needs Wi-Fi, or a cable.

The code is in `core/.../meshtastic/MeshtasticNode.kt`, `MeshtasticReporting.kt` and `PbMessage.kt`.

## Telling what is running

A board is asked in the way of each kind of firmware in turn: MeshCore's command line, MeshCore's companions, Meshtastic.
A MeshCore command line gives back every character it is sent, and an observer can take over ten seconds to start and keeps
what it is sent until then. So the app does not take its own question, given back, for an answer; it asks for the command
line once more at the end; and after a restart it asks for nothing else, for up to half a minute. For the same reason a packet of
the app's own is never counted as an nRF52 bootloader's acknowledgement.

## Identifying a board

A guide for when USB does not name the board. It never writes to it. If the firmware on the board says what it was built
for, that board is put at the top of every list, to confirm with one tap. MeshCore's names for boards are not always the
ones in the lists ("Heltec V4.3 OLED" is the Heltec v4), so they are read from its source as well.

1. **Read the chip.** Its type and flash size, from the ROM bootloader. That rules out every board built on
   another chip, and those whose firmware is laid out for more flash than the board has.
2. **Ask its firmware.** Meshtastic names the exact build it is; MeshCore repeaters, room servers and sensors
   answer the `board` command; MeshCore USB companions answer the first question the MeshCore apps ask. Each is
   asked in its own way, and none of the questions changes anything. Companions built for Bluetooth or Wi-Fi do
   not listen on USB.
3. **Say what you can see:** the maker, the kind of screen, whether a GPS is built in, the radio chip's name. Each
   answer is held against what the firmware for each board is built to drive. A question is only asked when its
   answer could tell the remaining boards apart, and boards that do not fit are listed last with the reason, not
   hidden.
4. **Compare pictures** and tap *This is my board*. The flash screen then holds the file's name against it.

A Heltec V3 (ESP32-S3, 8 MB, CP2102) comes down from 96 ESP32 boards to 37 by its chip, 9 by its maker, and 2 by
its screen. The other is the Wireless Stick Lite V3, whose firmware looks for a screen that board does not carry.

What the published data can and cannot say:

- **Screen** is stated for 146 of the 156 boards. Meshtastic firmware that names no screen looks for a small one
  at start-up, so such a board fits both "small, black and white" and "none".
- **Radio chip** is stated for 148. Firmware for some boards tries several, and such a board fits any of them.
- **GPS** is stated loosely: the source names one for boards with a socket for it as well as for boards with one
  built in. So only "yes, built in" is used, and only against the 32 boards whose firmware has no GPS at all.
- Ten ESP32 boards have no chip stated and are listed as not placed, the two projects disagree about four boards'
  flash size, and USB ids are sometimes copied between board definitions, so softer facts only change the order.
- Revisions the lists do not separate (a Heltec V4 and a V4.3) cannot be told apart.

There are no photographs in the app: none are published under a licence it could include. It links to
Meshtastic's drawings and to a web picture search instead.

## Where the board list comes from

`core/.../BoardCatalog.kt` is generated by `tools/make_catalog.py`. Nothing in it is typed in from memory.

| List | ESP32 family | nRF52840 | Pico | Nothing to flash |
| --- | --- | --- | --- | --- |
| MeshCore's web flasher (71 entries) | 39 | 30 | 2 | none |
| Meshtastic's web flasher (124 entries) | 75 | 43 | 4 | 2 Linux devices |

They name much of the same hardware, so they are merged into 156 boards, each keeping the other project's name for
it. Two entries are merged when the app would treat them identically and their names are equal once case,
punctuation and a few filler words are set aside. A wrong merge could only mislabel a row, never change what is
written.

- **From MeshCore's flasher:** names, chip type, the SoftDevice version and bootloader files for nRF52 boards, and
  the firmware file names. The generator stops if the flasher and the firmware repository disagree about a
  board's SoftDevice.
- **From MeshCore's firmware repository:** what each board's firmware calls the board, and the names new nodes have.
- **From both firmware repositories:** the USB names boards announce, and what each board's firmware is built to
  drive (screen, radio chip, GPS), read with the board's own build flags by `tools/board_features.py`.
- **From OTAFIX's `board.h` files:** the Board-ID, USB id and name each bootloader carries.
- **From Meshtastic's hardware list:** names, chip, partition scheme, and hardware model numbers.

For an ESP32 board none of this decides anything about a flash: the chip and its flash are read from the hardware.

```
python tools/make_catalog.py <MeshCore flasher config.json> <MeshCore checkout> <OTAFIX checkout> \
                             <Meshtastic hardware-list.json> <Meshtastic firmware checkout> <observer firmware checkout>
```

## Flashing from a phone without this app

Both projects' web flashers can reach some boards from Chrome on Android, and for a plain flash that may be all you
need. As read from each flasher's code on 2026-12-26, not tested: **MeshCore's** uses WebUSB, with a serial
polyfill for boards whose USB port is the chip's own; it has no drivers for USB-serial bridge chips such as the
Heltec V3's. **Meshtastic's** relies on Chrome's own Web Serial, which Android gained only recently and only on
some phones.

## What has run on real boards

On the owner's phone, in December 2026. With version 2.4:

- **The same Conduit**, installed and set up afresh twice more, and online 23 seconds after its settings were written. The app
  asked the site how it stood, and was told that the board had an owner already: the site had given it back by itself.
- **Its settings as a repeater**: transmit power, three flood limits, the flood advert interval and the owner info, all
  accepted.
- **Writing its setup while it was online**: it needed no restart, and stayed on USB and on its Wi-Fi.
  Giving an online Conduit another network, which does restart it, has only run on simulated boards; so has waiting for one
  that drops off USB, and bringing round a ZephCore node that has stopped listening.

With a test build of version 2.3:

- **A MeshOMatic Conduit**, on a Heltec V4.3: downloaded in the app, erased (52 seconds), written (13 seconds), checked, set
  up, joined to Wi-Fi, restarted, and claimed on the site from the same phone. The site confirms that it works. One of its
  answers came late, which made the app say that nothing had been accepted although all of it had. That is fixed since, and
  so is the app missing the pairing code; those two fixes have only run on simulated boards.

With version 2.3:

- **The same Conduit**, installed twice more. Both times it was running firmware that has the USB port to itself, and was
  restarted into its bootloader over USB; and both times the app caught the pairing code on the first start. Changing its
  settings once it was online ended twice in the board leaving USB.
- **ZephCore 1.19.1** on the same board: erased, written and checked. It was asked about its settings two seconds later, and
  took in nothing from then on; see [above](#node-settings). It was also ZephCore's build for the V4 before the V4.3, which the
  app did not tell apart then.
- **MeshCore 1.19.0**, repeater and USB companion, on the same board: erased, written and checked.

With version 2.1:

- **An observer**, on an ESP32-S3 board with the chip's own USB: name, location, radio, power, Wi-Fi, region code, password
  and two more brokers, written in one go to observer firmware 1.19.0.3. MeshMapper and MeshOMatic both receive its
  reports. It took more than ten seconds to start again, and the app took it for a Meshtastic board meanwhile, which is
  fixed since.

With version 2.0:

- **RAK3401** with its own bootloader, running firmware that called it a RAK4631: erased, and flashed with an EasySkyMesh
  repeater.
- **Heltec V4** (the chip's own USB): three full erases and flashes, MeshCore's Bluetooth and USB companions and a
  three-file Meshtastic 2.7.26 install from the release zip. Writing ran at about 140 KB a second.

With versions 0.6 to 0.9:

- **RAK4631:** four runs of erase-then-flash (MeshCore companion, repeater, room server, and a custom repeater
  build). Each time the board came back in its bootloader about 18 seconds after the erase program was accepted.
  Node settings worked against the repeater.
- **RAK3401 that arrived carrying the RAK4631's bootloader:** a bootloader update over the cable, confirmed by the
  name on its drive afterwards, then erased and flashed. The same update was also done by copying to the drive.
- **Heltec V4 and V4.3** (ESP32-S3, 16 MB, the chip's own USB): full erase, MeshCore companion, written and
  verified; and a three-file Meshtastic 2.7.26 install from the release zip, and back again.
- **Seeed Wio Tracker L1 Pro:** companion `.uf2` and repeater package, erased and flashed.
- **Heltec V3** (CP2102), by a tester with version 1.0: flashed, and set up in node settings.

**Only run on [simulated boards](BUILDING.md#simulated-boards) so far:** app-only updates and the checks before them,
resending damaged blocks and the second go at a lower speed, changing a Conduit's settings as a repeater, waking a board that
takes nothing in, and asking companion and Meshtastic firmware what it is. The power settings, the questions asked of a new
node, changing a broker's details, and having a Meshtastic node report were tried on simulated nodes written from their
firmware's source. Keys found by the search were checked with an independent Ed25519 implementation, but not yet given to
a real node. Downloads were also made from the real servers, flashed to simulated boards, and compared with copies fetched
separately. That MeshOMatic's broker takes a login made the way the firmware makes it, at both its addresses, was checked
with a key made for the purpose. Copying to a Pico's drive, and asking a Pico to show it, have never been tried with a
real Pico.

If a flash or the erase stops part-way, both kinds of chip stay recoverable over USB: the ESP32's ROM bootloader
cannot be overwritten, and flashing firmware never touches the nRF52's. A bootloader update that goes wrong can
need a debug probe.
