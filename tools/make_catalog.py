"""Builds core/.../BoardCatalog.kt, the list of boards the app offers, from the projects that define them.

Nothing here comes from memory of what a board is. Each fact is read from a published source:

  MeshCore's web flasher config   board names, makers, chip type (esp32 / nrf52), and for nRF52 boards
  (flasher.meshcore.io/config.json) the SoftDevice version and the bootloader files offered for them
  MeshCore firmware repository    boards/*.json: USB ids, SoftDevice linker script, largest firmware size
  OTAFIX bootloader repository    src/boards/*/board.h: the Board-ID and USB id each bootloader carries
  Meshtastic's web flasher        public/data/hardware-list.json: its device names, chip architecture and,
                                  for nRF52 boards, the SoftDevice version
  Meshtastic firmware repository  boards/*.json: the name each nRF52 board's firmware announces on USB

The two projects list much of the same hardware under slightly different names. Entries are merged into one
when the app would treat them identically (same chip family and layout) and their names are the same once
maker names and filler words are set aside. Because merged entries are flashed the same way, a wrong merge
could only ever mislabel a row, never change what is written.

Usage:
  python tools/make_catalog.py <config.json> <MeshCore checkout> <OTAFIX bootloader checkout> <hardware-list.json> <Meshtastic firmware checkout>
"""
import json, os, re, sys, glob, collections

config_path, meshcore, otafix, meshtastic_list, meshtastic_fw = sys.argv[1:6]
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
APP_START = {"6": 0x26000, "7": 0x27000}        # SoftDevice S140 major version -> where the application begins
APP_END = 0xED000                               # the bootloader keeps everything from here up

rows, notes = [], []
for d in cfg["device"]:
    slug = re.sub(r"[^a-z0-9]+", "-", d["name"].lower()).strip("-")
    maker = makers.get(d.get("maker"), d.get("maker") or "")
    row = {"id": slug, "label": d["name"], "maker": maker, "source": "MeshCore", "family": {"esp32": "ESP32", "nrf52": "NRF52840"}.get(d["type"], "RP2")}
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

mt_rows, skipped = [], []
for d in json.load(open(meshtastic_list, encoding="utf-8")):
    arch = d["architecture"]
    row = {"id": "meshtastic-" + re.sub(r"[^a-z0-9]+", "-", d["platformioTarget"].lower()).strip("-"), "label": d["displayName"],
           "maker": (d.get("tags") or [""])[0], "source": "Meshtastic"}
    if arch.startswith("esp32"):
        row["family"] = "ESP32"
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
    if first is None:
        by_name[(layout(r), name)] = r
        if bare and bare != name: by_bare[(layout(r), bare)] = r
        r["aliases"] = []; r["sources"] = [r["source"]]; merged.append(r); continue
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
         'package org.mobilemeshflasher.core', '', 'internal val generatedBoards: List<Board> = listOf(']
for r in rows:
    args = [f"id = {kt(r['id'])}", f"label = {kt(r['label'])}", f"maker = {kt(r['maker'])}", f"family = ChipFamily.{r['family']}", f"source = {kt(', '.join(r['sources']))}"]
    if r["aliases"]: args.append("aliases = listOf(" + ", ".join(kt(a) for a in r["aliases"]) + ")")
    if r["family"] == "NRF52840":
        args += [f"appStart = 0x{r['appStart']:X}", f"maxAppSize = {r['maxAppSize']}"]
        if r["bootloaders"]:
            args.append("bootloaders = listOf(" + ", ".join(f"BootloaderIdentity({kt(b)}, 0x{u:08X}, 0x{c:04X}, {kt(m)})" for b, u, c, m in r["bootloaders"]) + ")")
        if r.get("usbNames"): args.append("usbNames = listOf(" + ", ".join(kt(n) for n in r["usbNames"]) + ")")
    if r.get("uf2Families"): args.append("uf2Families = listOf(" + ", ".join(f"0x{f:08X}" for f in r["uf2Families"]) + ")")
    lines.append("    Board(" + ", ".join(args) + "),")
lines += [")", "",
          "/** Meshtastic's name for each firmware target, for showing the boards inside one of its release zips. */",
          "internal val meshtasticTargetNames: Map<String, String> = mapOf("]
for d in sorted(json.load(open(meshtastic_list, encoding="utf-8")), key=lambda d: d["platformioTarget"].lower()):
    line = f"    {kt(d['platformioTarget'])} to {kt(d['displayName'])},"
    if line not in lines: lines.append(line)
lines += [")", ""]
out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "core", "src", "main", "kotlin", "org", "mobilemeshflasher", "core", "BoardCatalog.kt")
open(out, "w", encoding="utf-8", newline="\n").write("\n".join(lines))

fam = collections.Counter(r["family"] for r in rows)
print(f"listed by the two projects: {dict(listed)}")
print(f"{len(rows)} entries after merging: {dict(fam)}")
print("Meshtastic devices left out (nothing to flash):", skipped)
print("Meshtastic nRF52 firmware starts:", dict(collections.Counter(hex(r["appStart"]) for r in mt_rows if r["family"] == "NRF52840")))
print("nRF52 boards with a known firmware start:", sum(1 for r in rows if r.get('appStart')), "| with a bootloader identity:", sum(1 for r in rows if r.get('bootloaders')))
for r in rows:
    if r["family"] == "NRF52840" and r["source"] == "MeshCore":
        print(f"  {r['label'][:42]:42s} start 0x{r['appStart']:05X} max {r['maxAppSize']:7d} bl {'; '.join('%s %04X:%04X/%04X' % (b, u >> 16, u & 0xFFFF, c) for b, u, c, _m in r['bootloaders']) or '-'}")
for n in notes: print("NOTE", n)
