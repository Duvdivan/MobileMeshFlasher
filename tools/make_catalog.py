"""Builds core/.../BoardCatalog.kt, the list of boards the app offers, from the projects that define them.

Nothing here comes from memory of what a board is. Each fact is read from a published source:

  MeshCore's web flasher config   board names, makers, chip type (esp32 / nrf52), and for nRF52 boards
  (flasher.meshcore.io/config.json) the SoftDevice version and the bootloader files offered for them
  MeshCore firmware repository    boards/*.json: USB ids, SoftDevice linker script, largest firmware size
  OTAFIX bootloader repository    src/boards/*/board.h: the Board-ID and USB id each bootloader carries
  Meshtastic's web flasher        public/data/hardware-list.json: its device names, chip architecture and,
                                  for nRF52 boards, the SoftDevice version
  Meshtastic firmware repository  boards/*.json: the name each nRF52 board's firmware announces on USB
  both firmware repositories      what each board's firmware drives: screen, radio chip, GPS (board_features.py)
  MeshCore firmware repository    variants/*: what each board's firmware calls the board, and the names nodes start with

The two projects list much of the same hardware under slightly different names. Entries are merged into one
when the app would treat them identically (same chip family and layout) and their names are the same once
maker names and filler words are set aside. Because merged entries are flashed the same way, a wrong merge
could only ever mislabel a row, never change what is written.

Usage:
  python tools/make_catalog.py <config.json> <MeshCore checkout> <OTAFIX bootloader checkout> <hardware-list.json> <Meshtastic firmware checkout> [<checkout of a MeshCore fork>...]

A fork, such as the observer firmware's agessaman/MeshCore, is only read for the names its nodes start with.
"""
import json, os, re, sys, glob, collections
import board_features as bf

config_path, meshcore, otafix, meshtastic_list, meshtastic_fw = sys.argv[1:6]
forks = sys.argv[6:]
cfg = json.load(open(config_path, encoding="utf-8"))
makers = {k: (v.get("name") if isinstance(v, dict) else v) for k, v in (cfg.get("maker") or {}).items()}

# ---- MeshCore build environments: which board definition each firmware name is built for -----------
sections = {}
for ini in [os.path.join(meshcore, "platformio.ini")] + sorted(glob.glob(os.path.join(meshcore, "variants", "*", "platformio.ini"))):
    cur = None
    for line in open(ini, encoding="utf-8", errors="replace"):
        m = re.match(r"\[(.+?)\]", line)
        if m:
            cur = m.group(1); sections[cur] = {}; continue
        m = re.match(r"(\w+)\s*=\s*(.*)", line)
        if m and cur: sections[cur][m.group(1)] = m.group(2).strip()

def resolve(name, key, depth=0):
    s = sections.get(name)
    if s is None or depth > 8: return None
    if s.get(key): return s[key]
    for parent in (s.get("extends") or "").split(","):
        v = resolve(parent.strip(), key, depth + 1)
        if v: return v
    return None

envs = {k[4:]: k for k in sections if k.startswith("env:")}
mc_sections = bf.parse_inis([os.path.join(meshcore, "platformio.ini")] + sorted(glob.glob(os.path.join(meshcore, "variants", "*", "platformio.ini"))))

def device_envs(device):
    """Every build environment a device's firmware files are built from.

    A file is named <environment>-<version>-<commit>.bin and the flasher gives a pattern for it, so an
    environment belongs to the device when the pattern's opening (up to its first wildcard) matches the
    environment's name. That keeps "heltec_v4_tft_repeater" out of the plain Heltec v4's list.
    """
    found = []
    for fw in device["firmware"]:
        for key, src in fw.items():
            if not key.startswith("github") or not isinstance(src, dict): continue
            for pattern in src.get("files", {}).values():
                try:
                    head = re.compile(pattern.split(".*")[0])
                except re.error:
                    continue
                for env in envs:
                    if head.match(env) and env not in found: found.append(env)
    return found

def build_env(device):
    """The build environment most of a device's firmware files are named after, or None."""
    names = collections.Counter()
    for fw in device["firmware"]:
        for key, src in fw.items():
            if not key.startswith("github") or not isinstance(src, dict): continue
            for pattern in src.get("files", {}).values():
                literal = re.match(r"[A-Za-z0-9_\-]+", pattern)
                if not literal: continue
                for env in envs:
                    if env == literal.group(0) or env.startswith(literal.group(0)): names[env] += 1
    return names.most_common(1)[0][0] if names else None

def board_json(device):
    names = collections.Counter()
    for fw in device["firmware"]:
        for key, src in fw.items():
            if not key.startswith("github") or not isinstance(src, dict): continue
            for pattern in src.get("files", {}).values():
                literal = re.match(r"[A-Za-z0-9_\-]+", pattern)
                if not literal: continue
                for env in envs:
                    if env == literal.group(0) or env.startswith(literal.group(0)): names[env] += 1
    for env, _ in names.most_common():
        board = resolve(envs[env], "board")
        path = os.path.join(meshcore, "boards", f"{board}.json") if board else None
        if path and os.path.exists(path): return json.load(open(path, encoding="utf-8"))
    return None

# ---- OTAFIX bootloader boards --------------------------------------------------------------------
bootloaders = {}
for header in glob.glob(os.path.join(otafix, "src", "boards", "*", "board.h")):
    text = open(header, encoding="utf-8", errors="replace").read()
    def macro(name):
        m = re.search(rf"#define\s+{name}\s+(\S.*?)\s*$", text, re.M)
        return m.group(1).strip().strip('"') if m else None
    vid, pid, cdc = macro("USB_DESC_VID"), macro("USB_DESC_UF2_PID"), macro("USB_DESC_CDC_ONLY_PID")
    if macro("UF2_BOARD_ID") and vid and pid:
        # BLEDIS_MODEL is the product name the bootloader shows on USB (src/usb/usb_desc.c)
        bootloaders[os.path.basename(os.path.dirname(header))] = (
            macro("UF2_BOARD_ID"), (int(vid, 16) << 16) | int(pid, 16), int(cdc, 16) if cdc else 0, macro("BLEDIS_MODEL") or "")

def bootloader_identities(device):
    out = []
    for name in device.get("bootloader", []):
        prefix = re.split(r"[-_]bootloader", name)[0]
        for directory in (prefix, prefix.removesuffix("_board")):
            if directory in bootloaders and bootloaders[directory] not in out: out.append(bootloaders[directory])
    return out

# UF2 family ids from microsoft/uf2's uf2families.json: what each Pico boot ROM will accept.
RP2_FAMILIES = {
    "rp2040": [0xE48BFF56],
    "rp2350": [0xE48BFF59, 0xE48BFF5A, 0xE48BFF5B, 0xE48BFF57],     # secure Arm, RISC-V, non-secure Arm, absolute
}
CHIPS = {"esp32": "ESP32", "esp32s2": "ESP32_S2", "esp32s3": "ESP32_S3", "esp32c3": "ESP32_C3", "esp32c2": "ESP32_C2",
         "esp32c6": "ESP32_C6", "esp32h2": "ESP32_H2"}

def usb_ids(board_json):
    """The USB ids a board definition lists, as vendor << 16 | product. Several are copied between boards."""
    out = []
    for pair in (board_json or {}).get("build", {}).get("hwids", []):
        try:
            v = (int(pair[0], 16) << 16) | int(pair[1], 16)
        except (ValueError, IndexError, TypeError):
            continue
        if v not in out: out.append(v)
    return out

def firmware_usb_name(sections, section, board_json):
    """The name an ESP32 board announces on USB while its firmware runs the USB port itself, or None.

    Arduino's "USB mode 0" gives the port to the firmware, which then announces ARDUINO_BOARD: the board
    definition's own name. In the usual mode 1 the chip's built-in port answers, and says the same for every
    board. Checked against the strings in MeshCore 1.19.0's release files for five boards.
    """
    text, _ = bf.build_flags(sections, section)
    removed = set()
    name = section
    for _ in range(8):
        s = sections.get(name, {})
        removed |= set(re.findall(r"-D\s*(ARDUINO_USB_\w+=\d)", s.get("build_unflags", "")))
        name = (s.get("extends") or "").split(",")[0].strip()
        if not name: break
    build = board_json.get("build", {})
    extra = build.get("extra_flags", "")
    stated = {}
    for flag in re.findall(r"-D\s*(ARDUINO_USB_\w+=\d)", extra if isinstance(extra, str) else " ".join(extra)) :
        if flag not in removed: stated.update([flag.split("=")])
    for flag in re.findall(r"-D\s*(ARDUINO_USB_\w+=\d)", text): stated.update([flag.split("=")])
    if build.get("mcu") not in ("esp32s2", "esp32s3"): return None                 # the others have no such port
    if stated.get("ARDUINO_USB_MODE") != "0" or stated.get("ARDUINO_USB_CDC_ON_BOOT") != "1": return None
    return (board_json.get("name") or "").replace('"', "") or None

def megabytes(text):
    m = re.match(r"\s*(\d+)\s*MB", str(text or ""), re.I)
    return int(m.group(1)) if m else 0

APP_START = {"6": 0x26000, "7": 0x27000}        # SoftDevice S140 major version -> where the application begins
APP_END = 0xED000                               # the bootloader keeps everything from here up

ROLE_WORDS = re.compile(r"_(companion_radio.*|(?:logging_)?repeater.*|repeatr.*|room_server.*|kiss_modem.*|terminal_chat.*|secure_chat.*|sensor.*)$", re.I)

def build_names(device):
    """The opening of the device's firmware file names, up to the role: "heltec_v4_r8" for heltec_v4_r8_repeater-v1.19.0-….bin."""
    return sorted({ROLE_WORDS.sub("", e).lower() for e in device_envs(device) if ROLE_WORDS.search(e)})

def said_names():
    """What the firmware of each build environment answers to `board`: the strings its getManufacturerName can return.

    A variant that is built for a board with and without a colour screen chooses between names that end in TFT and OLED
    when it is compiled, so each environment keeps the names for its own screen.
    """
    out = {}
    for ini in glob.glob(os.path.join(meshcore, "variants", "*", "platformio.ini")):
        names = []
        for path in sorted(glob.glob(os.path.join(os.path.dirname(ini), "*.h")) + glob.glob(os.path.join(os.path.dirname(ini), "*.cpp"))):
            text = open(path, encoding="utf-8", errors="replace").read()
            for m in re.finditer(r"getManufacturerName\s*\(\s*\)\s*const[^{;]*\{", text):
                depth, at = 1, m.end()
                while depth and at < len(text): depth += {"{": 1, "}": -1}.get(text[at], 0); at += 1
                names += [n for r in re.findall(r"return\b([^;]*);", text[m.end():at]) for n in re.findall(r'"([^"]+)"', r) if n not in names]
        for env in re.findall(r"^\[env:([^\]]+)\]", open(ini, encoding="utf-8", errors="replace").read(), re.M):
            colour = "tft" in env.lower()
            out[env] = [n for n in names if not (n.endswith(" OLED") and colour) and not (n.endswith(" TFT") and not colour)]
    return out

SAID = said_names()

rows, notes = [], []
for d in cfg["device"]:
    slug = re.sub(r"[^a-z0-9]+", "-", d["name"].lower()).strip("-")
    maker = makers.get(d.get("maker"), d.get("maker") or "")
    # one name in the flasher's list repeats its first word ("Heltec Heltec Wireless Paper")
    label = re.sub(r"^(\S+) \1 ", r"\1 ", d["name"])
    row = {"id": slug, "label": label, "maker": maker, "source": "MeshCore", "family": {"esp32": "ESP32", "nrf52": "NRF52840"}.get(d["type"], "RP2")}
    *row["features"], strange = bf.meshcore_features(mc_sections, ["env:" + e for e in device_envs(d)])
    if strange: notes.append(f"{d['name']}: screen driver(s) not classified: {', '.join(strange)}")
    row["builds"] = build_names(d)
    row["said"] = sorted({n for e in device_envs(d) for n in SAID.get(e, [])})
    if d["type"] == "nrf52":
        bj = board_json(d) or {}
        build = bj.get("build", {})
        from_linker = (re.search(r"s140_v(\d)", build.get("arduino", {}).get("ldscript", "")) or [None, None])[1]
        from_erase = (re.search(r"softdevice_v(\d)", d.get("erase") or "") or [None, None])[1]
        if from_linker and from_erase and from_linker != from_erase:
            raise SystemExit(f"{d['name']}: firmware links for SoftDevice v{from_linker} but the flasher erases v{from_erase}")
        sd = from_linker or from_erase
        if build and build.get("mcu") != "nrf52840": raise SystemExit(f"{d['name']}: not an nRF52840 ({build.get('mcu')})")
        row["appStart"] = APP_START.get(sd, 0)
        room = APP_END - (row["appStart"] or 0x26000)
        row["maxAppSize"] = min(bj.get("upload", {}).get("maximum_size") or room, room)
        # boards/*.json also lists USB ids, but several are copied between boards, so they are not used.
        # The product name is copied between related boards too; it is used only to learn the layout, and
        # only when every board announcing that name has the same one.
        row["usbNames"] = [build["usb_product"]] if build.get("usb_product") else []
        row["bootloaders"] = bootloader_identities(d)
        if not sd: notes.append(f"{d['name']}: SoftDevice version not published; a .uf2 must name its own start address")
        if d.get("bootloader") and not row["bootloaders"]: notes.append(f"{d['name']}: bootloader files offered but no matching OTAFIX board")
    elif d["type"] == "esp32":
        # What helps tell one ESP32 board from another: its chip, its flash size and its USB ids.
        bj = board_json(d) or {}
        env = build_env(d)
        board_name = (resolve(envs[env], "board") if env else "") or ""
        # MeshCore builds many boards on PlatformIO's stock definitions, which are not in its repository;
        # there the chip is taken from the definition's name where the name states it (esp32-s3-devkitc-1).
        named = re.search(r"esp32-?(s2|s3|c2|c3|c6|h2)", board_name.lower())
        row["chip"] = CHIPS.get((bj.get("build", {}).get("mcu") or "").replace("-", ""), "") or (CHIPS["esp32" + named.group(1)] if named else "")
        stated = (resolve(envs[env], "board_upload.flash_size") if env else None) or bj.get("upload", {}).get("flash_size")
        from_table = re.search(r"(\d+)MB", (resolve(envs[env], "board_build.partitions") if env else "") or "")
        row["flashMb"] = megabytes(stated) or (int(from_table.group(1)) if from_table else 0)
        row["usbIds"] = usb_ids(bj)
        row["usbNames"] = []
        for e in device_envs(d):
            path = os.path.join(meshcore, "boards", f"{resolve(envs[e], 'board')}.json")
            said = firmware_usb_name(mc_sections, "env:" + e, json.load(open(path, encoding="utf-8"))) if os.path.exists(path) else None
            if said and said not in row["usbNames"]: row["usbNames"].append(said)
    elif d["type"] != "esp32":
        # The flasher marks these "noflash": download only, because a Pico takes a .uf2 copied onto its drive.
        chip = re.search(r"rp2\d{3}", d["name"].lower())
        if not chip or chip.group(0) not in RP2_FAMILIES: raise SystemExit(f"{d['name']}: a download-only board that is not a known Pico")
        row["uf2Families"] = RP2_FAMILIES[chip.group(0)]
    rows.append(row)

rows.sort(key=lambda r: r["label"].lower())

# ---- Meshtastic's device list ---------------------------------------------------------------------
# Kept as its own set of entries under Meshtastic's names: the same hardware often has a different name in
# each project, and matching them up by name would be guesswork.
mt_envs = {}
for ini in glob.glob(os.path.join(meshtastic_fw, "variants", "**", "platformio.ini"), recursive=True):
    cur = None
    for line in open(ini, encoding="utf-8", errors="replace"):
        m = re.match(r"\[env:([^\]]+)\]", line.strip())
        if m: cur = m.group(1); mt_envs[cur] = {}; continue
        if line.strip().startswith("["): cur = None; continue
        m = re.match(r"\s*(board|extends)\s*=\s*(\S+)", line)
        if cur and m: mt_envs[cur][m.group(1)] = m.group(2)

def mt_board_json(target, depth=0):
    e = mt_envs.get(target)
    if e is None or depth > 6: return {}
    if "board" in e:
        path = os.path.join(meshtastic_fw, "boards", e["board"] + ".json")
        return json.load(open(path, encoding="utf-8")) if os.path.exists(path) else {}
    ext = e.get("extends", "")
    return mt_board_json(ext[4:], depth + 1) if ext.startswith("env:") else {}

mt_sections = bf.parse_inis(glob.glob(os.path.join(meshtastic_fw, "variants", "**", "*.ini"), recursive=True) + [os.path.join(meshtastic_fw, "platformio.ini")])
mt_rows, skipped, unread = [], [], []
for d in json.load(open(meshtastic_list, encoding="utf-8")):
    arch = d["architecture"]
    row = {"id": "meshtastic-" + re.sub(r"[^a-z0-9]+", "-", d["platformioTarget"].lower()).strip("-"), "label": d["displayName"],
           "maker": (d.get("tags") or [""])[0], "source": "Meshtastic"}
    row["pictures"] = [i for i in (d.get("images") or []) if isinstance(i, str)]
    row["targets"] = [d["platformioTarget"]]
    row["features"] = list(bf.meshtastic_features(mt_sections, meshtastic_fw, d["platformioTarget"]) or ([], [], None))
    if arch.startswith("esp32"):
        row["family"] = "ESP32"
        row["chip"] = CHIPS.get(arch.replace("-", ""), "")
        # Meshtastic's flasher treats a board with no partition scheme stated as 4 MB.
        row["flashMb"] = megabytes(d.get("partitionScheme")) or 4
        row["usbIds"] = usb_ids(mt_board_json(d["platformioTarget"]))
        said = firmware_usb_name(mt_sections, "env:" + d["platformioTarget"], mt_board_json(d["platformioTarget"]))
        row["usbNames"] = [said] if said else []
    elif arch == "nrf52840":
        sd = (d.get("softDevice") or "").split(".")[0]
        row.update(family="NRF52840", appStart=APP_START.get(sd, 0), bootloaders=[])
        row["maxAppSize"] = APP_END - (row["appStart"] or 0x26000)
        product = mt_board_json(d["platformioTarget"]).get("build", {}).get("usb_product")
        row["usbNames"] = [product] if product else []
        if not row["appStart"]: notes.append(f"Meshtastic {d['displayName']}: SoftDevice version not published; a .uf2 must name its own start address")
    elif arch in RP2_FAMILIES:
        row.update(family="RP2", uf2Families=RP2_FAMILIES[arch])
    else:
        skipped.append(f"{d['displayName']} ({arch})")      # Linux-based devices: there is no firmware to flash onto them
        continue
    if not row["features"][0]: unread.append(d["displayName"])
    mt_rows.append(row)
ids = [r["id"] for r in rows + mt_rows]
# A few boards appear twice in Meshtastic's list (hardware revisions sharing one firmware target and name).
seen = set()
for r in mt_rows:
    while r["id"] in seen: r["id"] += "-b"
    seen.add(r["id"])
mt_rows.sort(key=lambda r: r["label"].lower())
listed = collections.Counter((r["source"], r["family"]) for r in rows + mt_rows)

# ---- one entry per piece of hardware ---------------------------------------------------------------
FILLER = {"studio", "works", "mesh", "node", "board", "sensecap", "wisblock", "wismesh"}

def canon(label, without=()):
    """A name with case, punctuation, filler words and repeats removed; [without] also drops a maker's name."""
    words = []
    for w in re.findall(r"[a-z0-9]+", label.lower()):
        if w not in FILLER and w not in without and w not in words: words.append(w)
    return "".join(words)

def layout(r): return (r["family"], r.get("appStart"), r.get("maxAppSize"), tuple(r.get("uf2Families", [])))

# Two entries are one board when their layouts are equal and their names are equal, or equal once one of
# them drops its own maker's name ("UnitEng Nano G2 Ultra" and "Nano G2 Ultra"). Never when both must drop
# it: "DIY V1" and "Heltec V1" are different boards.
merged, by_name, by_bare = [], {}, {}
for r in rows + mt_rows:
    name = canon(r["label"])
    bare = canon(r["label"], without=re.findall(r"[a-z0-9]+", r["maker"].lower()))
    first = by_name.get((layout(r), name)) or by_bare.get((layout(r), name)) or (by_name.get((layout(r), bare)) if bare else None)
    # boards known to carry different chips are never the same board, whatever they are called
    if first is not None and first.get("chip") and r.get("chip") and first["chip"] != r["chip"]: first = None
    if first is None:
        by_name.setdefault((layout(r), name), r)
        if bare and bare != name: by_bare.setdefault((layout(r), bare), r)
        r["aliases"] = []; r["sources"] = [r["source"]]; r.setdefault("pictures", []); merged.append(r); continue
    if r.get("chip") and not first.get("chip"): first["chip"] = r["chip"]
    for pic in r.get("pictures", []):
        if pic not in first["pictures"]: first["pictures"].append(pic)
    for u in r.get("usbIds", []):
        if u not in first.setdefault("usbIds", []): first["usbIds"].append(u)
    if r.get("flashMb") and first.get("flashMb") and r["flashMb"] != first["flashMb"]:
        notes.append(f"{first['label']}: flash size {first['flashMb']} MB in one list, {r['flashMb']} MB in the other; keeping the larger")
        first["flashMb"] = max(first["flashMb"], r["flashMb"])
    elif r.get("flashMb") and not first.get("flashMb"): first["flashMb"] = r["flashMb"]
    first["features"] = list(bf.merge(first["features"], r["features"]))
    for t in r.get("targets", []):
        if t not in first.setdefault("targets", []): first["targets"].append(t)
    if r["label"] != first["label"] and r["label"] not in first["aliases"]: first["aliases"].append(r["label"])
    if r["source"] not in first["sources"]: first["sources"].append(r["source"])
    for n in r.get("usbNames", []):
        if n not in first.setdefault("usbNames", []): first["usbNames"].append(n)
    for bl in r.get("bootloaders", []):
        if bl not in first.setdefault("bootloaders", []): first["bootloaders"].append(bl)
rows = sorted(merged, key=lambda r: r["label"].lower())

def kt(s): return '"' + s.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$") + '"'
lines = ['// GENERATED by tools/make_catalog.py from MeshCore\'s flasher config, MeshCore\'s boards/*.json, the OTAFIX',
         '// bootloader\'s board.h files, Meshtastic\'s hardware list and its boards/*.json. Do not edit by hand: change the generator or',
         '// its inputs and rerun it.',
         'package org.mobilemeshflasher.core', '', 'import org.mobilemeshflasher.core.esp.EspChip', '', 'internal val generatedBoards: List<Board> = listOf(']
for r in rows:
    args = [f"id = {kt(r['id'])}", f"label = {kt(r['label'])}", f"maker = {kt(r['maker'])}", f"family = ChipFamily.{r['family']}", f"source = {kt(', '.join(r['sources']))}"]
    if r["aliases"]: args.append("aliases = listOf(" + ", ".join(kt(a) for a in r["aliases"]) + ")")
    if r["family"] == "NRF52840":
        args += [f"appStart = 0x{r['appStart']:X}", f"maxAppSize = {r['maxAppSize']}"]
        if r["bootloaders"]:
            args.append("bootloaders = listOf(" + ", ".join(f"BootloaderIdentity({kt(b)}, 0x{u:08X}, 0x{c:04X}, {kt(m)})" for b, u, c, m in r["bootloaders"]) + ")")
        if r.get("usbNames"): args.append("usbNames = listOf(" + ", ".join(kt(n) for n in r["usbNames"]) + ")")
    if r["family"] == "ESP32":
        if r.get("chip"): args.append(f"chip = EspChip.{r['chip']}")
        if r.get("flashMb"): args.append(f"flashMb = {r['flashMb']}")
        if r.get("usbIds"): args.append("usbIds = listOf(" + ", ".join(f"0x{u:08X}" for u in r["usbIds"]) + ")")
        if r.get("usbNames"): args.append("usbNames = listOf(" + ", ".join(kt(n) for n in r["usbNames"]) + ")")
    if r.get("pictures"): args.append("pictures = listOf(" + ", ".join(kt(x) for x in r["pictures"]) + ")")
    screens, radios, gps = r["features"]
    if screens: args.append("screens = listOf(" + ", ".join("Screen." + x for x in sorted(screens)) + ")")
    if radios: args.append("radios = listOf(" + ", ".join(kt(x) for x in radios) + ")")
    if gps is not None: args.append(f"gps = {'true' if gps else 'false'}")
    if r.get("uf2Families"): args.append("uf2Families = listOf(" + ", ".join(f"0x{f:08X}" for f in r["uf2Families"]) + ")")
    lines.append("    Board(" + ", ".join(args) + "),")
lines += [")", "",
          "/** Meshtastic's name for each firmware target, for showing the boards inside one of its release zips. */",
          "internal val meshtasticTargetNames: Map<String, String> = mapOf("]
for d in sorted(json.load(open(meshtastic_list, encoding="utf-8")), key=lambda d: d["platformioTarget"].lower()):
    line = f"    {kt(d['platformioTarget'])} to {kt(d['displayName'])},"
    if line not in lines: lines.append(line)
lines += [")", "",
          "/** Meshtastic's firmware targets: the hardware model number its firmware reports, and the board in this list. */",
          "internal val generatedMeshtasticTargets: List<MeshtasticTarget> = listOf("]
board_of = {t: r["id"] for r in rows for t in r.get("targets", [])}
for d in sorted(json.load(open(meshtastic_list, encoding="utf-8")), key=lambda d: (d["hwModel"], d["platformioTarget"].lower())):
    owner = board_of.get(d["platformioTarget"])
    line = f"    MeshtasticTarget({kt(d['platformioTarget'])}, {d['hwModel']}, {kt(d['hwModelSlug'])}, {kt(d['displayName'])}, {kt(owner) if owner else 'null'}),"
    if line not in lines: lines.append(line)
lines += [")", "",
          "/** The openings of MeshCore's firmware file names, and the board in this list each is for. */",
          "internal val generatedMeshCoreBuilds: Map<String, String> = mapOf("]
claims = collections.defaultdict(set)
for r in rows:
    for b in r.get("builds", []): claims[b].add(r["id"])
for b in sorted(claims):
    if len(claims[b]) == 1: lines.append(f"    {kt(b)} to {kt(next(iter(claims[b])))},")
    else: notes.append(f"file names opening “{b}” are offered for several boards ({', '.join(sorted(claims[b]))}), so they name none")
lines += [")", "",
          "/** What MeshCore's firmware calls the board it was built for, and the boards in this list that can be. Some names stand for several. */",
          "internal val generatedMeshCoreNames: Map<String, List<String>> = mapOf("]
said = collections.defaultdict(list)
for r in rows:
    for n in r.get("said", []): said[n].append(r["id"])
for n in sorted(said, key=str.lower): lines.append(f"    {kt(n)} to listOf({', '.join(kt(i) for i in said[n])}),")
lines += [")", "",
          "/** The names MeshCore repeaters, room servers and sensors carry until they are given one. */",
          "internal val generatedFirstNames: Set<String> = setOf("]
first_names = {m for source in [meshcore] + forks for ini in glob.glob(os.path.join(source, "variants", "*", "platformio.ini")) for m in re.findall(r"""-D\s*ADVERT_NAME='"([^"]+)"'""", open(ini, encoding="utf-8", errors="replace").read())}
first_names |= {m for f in glob.glob(os.path.join(meshcore, "examples", "simple_*", "*.*")) for m in re.findall(r'#\s*define\s+ADVERT_NAME\s+"([^"]+)"', open(f, encoding="utf-8", errors="replace").read())}
first_names = sorted((n for n in first_names if "@@" not in n), key=str.lower)
for i in range(0, len(first_names), 8): lines.append("    " + " ".join(kt(n) + "," for n in first_names[i:i + 8]))
lines += [")", ""]
out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "core", "src", "main", "kotlin", "org", "mobilemeshflasher", "core", "BoardCatalog.kt")
open(out, "w", encoding="utf-8", newline="\n").write("\n".join(lines))

esp = [r for r in rows if r["family"] == "ESP32"]
print(f"ESP32 entries: {len(esp)}; chip known for {sum(1 for r in esp if r.get('chip'))}, flash size for {sum(1 for r in esp if r.get('flashMb'))}, USB ids for {sum(1 for r in esp if r.get('usbIds'))}, a picture for {sum(1 for r in rows if r.get('pictures'))} boards of any kind")
fam = collections.Counter(r["family"] for r in rows)
print(f"listed by the two projects: {dict(listed)}")
print(f"what the firmware drives: screen stated for {sum(1 for r in rows if r['features'][0])} entries, radio for {sum(1 for r in rows if r['features'][1])}, GPS for {sum(1 for r in rows if r['features'][2] is not None)} (of them 'none': {sum(1 for r in rows if r['features'][2] is False)})")
print("Meshtastic devices whose source was not found:", unread)
print("ESP32 boards whose firmware announces its own name on USB:", [(r["label"], r["usbNames"]) for r in esp if r.get("usbNames")])
print("MeshCore file name openings:", len(claims))
if os.environ.get("CATALOG_FEATURES"):
    for r in rows: print(f"  F {r['family'][:5]:5s} {r['label'][:40]:40s} {'/'.join(sorted(r['features'][0])) or '-':18s} {','.join(r['features'][1]) or '-':30s} gps={r['features'][2]}  [{', '.join(r['sources'])}]")
print(f"{len(rows)} entries after merging: {dict(fam)}")
print("Meshtastic devices left out (nothing to flash):", skipped)
print("Meshtastic nRF52 firmware starts:", dict(collections.Counter(hex(r["appStart"]) for r in mt_rows if r["family"] == "NRF52840")))
print("nRF52 boards with a known firmware start:", sum(1 for r in rows if r.get('appStart')), "| with a bootloader identity:", sum(1 for r in rows if r.get('bootloaders')))
for r in rows:
    if r["family"] == "NRF52840" and r["source"] == "MeshCore":
        print(f"  {r['label'][:42]:42s} start 0x{r['appStart']:05X} max {r['maxAppSize']:7d} bl {'; '.join('%s %04X:%04X/%04X' % (b, u >> 16, u & 0xFFFF, c) for b, u, c, _m in r['bootloaders']) or '-'}")
for n in notes: print("NOTE", n)
