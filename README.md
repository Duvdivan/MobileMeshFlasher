# Mobile Mesh Flasher

Flash and set up mesh radios over USB with an Android phone. No computer required.

For [MeshCore](https://meshcore.io) and [Meshtastic](https://meshtastic.org) firmware, on ESP32, nRF52 and
Raspberry Pi Pico boards.

> Flashing has run on a range of real boards, and setting up an observer and a MeshOMatic Conduit on one each. Some of the
> newer features have only run on simulated boards so far: [what has run on real ones](docs/HOW_IT_WORKS.md#what-has-run-on-real-boards).

<p>
<img src="docs/images/main.jpg" width="24%" alt="The main screen, with a Heltec V3 plugged in and a repeater file loaded">
<img src="docs/images/flashing.jpg" width="24%" alt="A flash under way: a network of radios lighting up from left to right, with the steps listed below">
<img src="docs/images/node-settings.jpg" width="24%" alt="The settings of a MeshCore repeater that is also an observer, with the state of its connections">
<img src="docs/images/identify.jpg" width="24%" alt="The guide to identifying a board">
</p>
<p>
<img src="docs/images/download.jpg" width="24%" alt="The latest firmware of each publisher, the board on the cable first">
<img src="docs/images/map.jpg" width="24%" alt="Picking a node's place on a map, under a pin that stays in the middle">
<img src="docs/images/power.jpg" width="24%" alt="Power saving settings, with how much the receiver is asleep at the moment">
<img src="docs/images/vanity-key.jpg" width="24%" alt="A new key whose public key starts with C0FFEE">
</p>

- **Flash** a companion, repeater, room server or observer, with a check of the file before and of the board after.
- **Download the latest firmware** for your board in the app: MeshCore, Meshtastic, observers, MeshOMatic Conduits,
  ZephCore and OTAFIX bootloaders. Off until you allow it.
- **Give it a whole Meshtastic release zip** and it finds the files for your board.
- **Start fresh** with a complete erase, on ESP32 and nRF52 alike.
- **Update nRF52 bootloaders** over the cable.
- **Set up MeshCore repeaters, room servers and sensors**: every setting in one form, saved to a file to load onto the next one.
- **Set up observers** too: their Wi-Fi, region code and brokers, whether the reports are getting out, and if not, why.
- **Install and set up a MeshOMatic Conduit**, up to the code that makes it yours on the site, and change its settings as a repeater.
  When something goes wrong, send MeshOMatic the log.
- **Have a Meshtastic node report to a map**: its Wi-Fi, the MQTT server, and which channels it passes on.
- **Tune power saving** on EasySkyMesh builds: receiver and GPS sleep, the receive amplifier, a low-battery cutoff.
- **Pick a node's place on a map**, and **make a key that starts as you like**, such as `C0FFEE…`.
- **Find out which board you have**, when USB does not say.
- **Talk to a board** through a serial console.

It works offline, and has no access to your files. Downloading firmware, the map, and asking or sending MeshOMatic something
about a Conduit need the internet; the app asks
before it first goes online, and [says with whom it talks](docs/HOW_IT_WORKS.md#going-online). It asks for your location
only if you tap *Where I am now* on the map. No advertising, no tracking.

## Use at your own risk

This app writes firmware and bootloaders to radio boards. That can go wrong, and when it does the app cannot
always put it right.

- Firmware made for a different board can leave yours not working, or driving its radio wrongly, until the
  right firmware is flashed.
- A bootloader for the wrong board, or a cable pulled during a bootloader update, can leave a board that only
  a debug probe can recover.
- The app checks what it can. It often cannot tell exactly which board you have, and it cannot know whether a
  file is right for it.
- Erasing a board removes its settings, identity and contacts for good.

You are responsible for choosing the right file for your exact board. The software is provided as it is, with
no warranty of any kind (see [`LICENSE`](LICENSE)); its authors are not liable for damaged boards or lost data.

## Install

On the phone, download `MobileMeshFlasher-<version>.apk` from the
[latest release](https://github.com/Duvdivan/MobileMeshFlasher/releases/latest) and open it. Android asks once
to allow installs from the browser or file manager you used.

You need Android 8.0 or later, a phone that can act as a USB host (nearly all can), and a USB-C **data** cable
or an OTG adapter.

<details>
<summary>Checking that a download is genuine</summary>

Releases are signed with one key, so each new version installs over the last. The certificate's SHA-256 is

`79:19:EC:AA:77:97:3A:CA:33:2E:62:63:BA:1C:F2:36:7C:A1:35:34:D5:CA:69:7C:30:56:B7:A4:D3:BF:5D:DF`

A build made from source is signed differently, and has to be uninstalled before a release can be installed,
and the other way round.
</details>

## Use

1. **Plug in the board.** The app says what it found. If Android asks to open the app for the board, tick
   *Always open*: a board that restarts counts as a new one, and Android otherwise asks each time.
2. **Choose the firmware.** Tap *Download the latest*, pick a file from the phone, or open a download with the app.
3. **Flash.** The app shows each step and checks the result. You can turn the screen off or use another app
   meanwhile, and be told when it is done; just leave the cable alone.
4. **Set it up.** For a MeshCore repeater, room server or sensor, tap *Set up this node*. On a new one the app asks
   for your region's radio preset and a longer path hash, and marks the admin password until you have set one.
   Companions are set up from the MeshCore app, and Meshtastic nodes from the Meshtastic app; what this app can do for
   a Meshtastic node is have it report to a map.

**For an observer**, take *MeshCore*, *Observer* under *Download the latest*. After flashing, *Set up this node*
shows its Wi-Fi, region code and brokers.

**For a MeshOMatic Conduit**, take *MeshCore*, *Conduit*. It is installed on an erased board. *Set up this Conduit* asks for
the radio preset, region code, name and a 2.4 GHz Wi-Fi network, and waits until it is online. Then the app shows its code,
which you enter on [MeshOMatic](https://map.meshomatic.net) with an account of your own. A Conduit is a repeater too: whether
it repeats, its flood limits, adverts and passwords are in *Node settings*, as for any other.

### If the board does not show up

- Try another cable. Many only charge.
- ESP32 boards: hold BOOT, tap RESET, let go of BOOT.
- nRF52 boards: tap RESET twice, quickly.
- Some phones need "OTG" switched on in their settings.

## What it flashes

| Boards | Chip | File |
| --- | --- | --- |
| ESP32 family: Heltec, LilyGo, Seeed Xiao, Elecrow, Station G2 and others | ESP32, S2, S3, C3, C2, C6, H2 | `.bin`: a full image (`-merged.bin`, `.factory.bin`) or an app-only update |
| nRF52840: RAK, Heltec T114, T-Echo, Seeed T1000-E and Wio Tracker, Xiao nRF52 and others | nRF52840 with a UF2 bootloader | `.zip` update package or `.uf2`; a bootloader update `.uf2` for 21 of them |
| Raspberry Pi Pico boards | RP2040, RP2350 | `.uf2`, copied onto the board's drive |

The app knows 156 boards, from the lists behind MeshCore's and Meshtastic's own web flashers. A board that is
on neither list can usually be flashed too.

## What it checks for you

Before anything is written:

- **The chip.** Firmware built for another chip is refused, whatever board you said it is.
- **The flash size**, read from the board. Firmware laid out for more than the board has is refused.
- **The name on the file** against the board on the cable, where the board can be recognised. If they
  disagree, the app says so and asks.
- **That the board will start afterwards.** An app-only update is refused on a board with nothing to update,
  or with too little room for it, and cannot be combined with an erase. A board that was last updated over
  Wi-Fi is switched back to the slot being written; otherwise it would go on running its old firmware.
- **Bootloader updates**, strictly: the file must be a published build for a board that takes it.

After writing, an ESP32 board reports a checksum of what it holds, which must equal the file's; an nRF52
bootloader checks the firmware itself before it will start it.

What it cannot check is that an ESP32 file is for your *exact* board. USB says which chip talks to the phone,
not which board it is on, so a Heltec V3 looks like any other board with the same USB chip. That is what
*Identify it* is for.

## Where firmware comes from

*Download the latest* fetches the newest stable release from all of these but EasySkyMesh, whose site builds each file
when you ask for it. A file from any of them can also be downloaded in a browser and opened with the app.

| Source | What it is |
| --- | --- |
| [MeshCore's flasher](https://flasher.meshcore.io) | official firmware: pick board and role, then use its Download button |
| [MeshCore releases](https://github.com/meshcore-dev/MeshCore/releases) | every release, as separate files |
| [Meshtastic releases](https://github.com/meshtastic/firmware/releases) | official firmware: give the app the zip for your board's chip |
| [MeshCore observers](https://observer.gessaman.com) | community repeaters and room servers that also report to MQTT brokers over Wi-Fi, by [agessaman](https://github.com/agessaman/MeshCore) |
| [MeshOMatic Conduit](https://map.meshomatic.net) | a repeater that also connects its mesh to the MeshOMatic site over Wi-Fi; needs a free account there to claim it |
| [EasySkyMesh](https://easyskymesh.com) | community low-power builds of MeshCore |
| [ZephCore](https://github.com/liquidraver/ZephCore/releases) | community port of MeshCore to Zephyr; settings do not carry over |
| [OTAFIX bootloaders](https://github.com/oltaco/Adafruit_nRF52_Bootloader_OTAFIX/releases) | nRF52 bootloader updates |

The community entries were asked for by users. Listing a project is not an endorsement of it.

## More

- [How it works](docs/HOW_IT_WORKS.md): how each kind of board is flashed, how boards are recognised, where the
  board list comes from, and what has been run on real hardware.
- [Building and testing](docs/BUILDING.md): building the app, the engine's tests, and the simulated boards that
  plug into the Android emulator.
- [Third-party material](THIRD_PARTY.md).

Mobile Mesh Flasher is an independent project under the MIT licence. It is not affiliated with the MeshCore or
Meshtastic projects. Its look follows meshcore.io.
