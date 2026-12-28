"""Regenerates the reference files the core tests compare against.

Each file is produced by the tool that defines the protocol, not by this project's own code:
  adafruit-nrfutil  -> the DFU package, its init packet, and the exact bytes it sends over serial
  esptool           -> the exact command payloads it sends to an ESP32-S3 ROM loader

Run with a Python that has both installed:  python tools/make_goldens.py
"""
import json, os, struct, sys, subprocess, random, time, zipfile, shutil, tempfile

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "core", "src", "test", "resources", "golden")
os.makedirs(OUT, exist_ok=True)

# ---- test firmware: deterministic, an awkward length, and full of SLIP special bytes -------------
rng = random.Random(4631)
app = bytes(rng.choice([0xC0, 0xDB, 0xDC, 0xDD, rng.randrange(256)]) for _ in range(5003))
open(os.path.join(OUT, "app.bin"), "wb").write(app)

def genpkg(bin_path, zip_path):
    exe = os.path.join(os.path.dirname(sys.executable), "adafruit-nrfutil")
    subprocess.run([exe, "dfu", "genpkg", "--dev-type", "0x0052", "--application", bin_path, zip_path],
                   check=True, capture_output=True)

genpkg(os.path.join(OUT, "app.bin"), os.path.join(OUT, "app.zip"))
with zipfile.ZipFile(os.path.join(OUT, "app.zip")) as z:
    open(os.path.join(OUT, "app.dat"), "wb").write(z.read("app.dat"))
    # nrfutil pads the firmware to a 4-byte boundary when it packages it
    open(os.path.join(OUT, "app_packaged.bin"), "wb").write(z.read("app.bin"))

# ---- the same firmware as UF2 (256-byte payloads at 0x26000, nRF52840 family) --------------------
def to_uf2(data, base, family):
    blocks = [data[i:i + 256] for i in range(0, len(data), 256)]
    out = b""
    for n, chunk in enumerate(blocks):
        head = struct.pack("<IIIIIIII", 0x0A324655, 0x9E5D5157, 0x2000, base + n * 256, 256, n, len(blocks), family)
        out += head + chunk.ljust(476, b"\0") + struct.pack("<I", 0x0AB16F30)
    return out
open(os.path.join(OUT, "app.uf2"), "wb").write(to_uf2(app, 0x26000, 0xADA52840))
padded = app.ljust((len(app) + 255) // 256 * 256, b"\0")
tmp = tempfile.mkdtemp()
open(os.path.join(tmp, "padded.bin"), "wb").write(padded)
genpkg(os.path.join(tmp, "padded.bin"), os.path.join(tmp, "padded.zip"))
with zipfile.ZipFile(os.path.join(tmp, "padded.zip")) as z:
    open(os.path.join(OUT, "app_uf2_expected.dat"), "wb").write(z.read("padded.dat"))
shutil.rmtree(tmp)

# ---- every byte adafruit-nrfutil writes to the serial port for that package ---------------------
import nordicsemi.dfu.dfu_transport_serial as ts
from nordicsemi.dfu.dfu import Dfu
import nordicsemi.dfu.dfu as dfu_mod

class FakeSerial:
    written = bytearray()
    def __init__(self, *a, **k): pass
    def write(self, b): FakeSerial.written += bytes(b); return len(b)
    def read(self, n): return b"\xc0\x00\x00\x00\x00\xc0"      # an acknowledgement frame
    def setDTR(self, v): pass
    def close(self): pass
    def isOpen(self): return True
ts.Serial = FakeSerial
ts.time.sleep = lambda s: None
dfu_mod.sleep = lambda s: None
ts.HciPacket.sequence_number = 0
Dfu(os.path.join(OUT, "app.zip"), ts.DfuTransportSerial("FAKE", 115200, False, False, 0)).dfu_send_images()
open(os.path.join(OUT, "nrf_serial_stream.bin"), "wb").write(FakeSerial.written)

# ---- bootloader updates ---------------------------------------------------------------------------
# The two .uf2 files are OTAFIX releases (github.com/oltaco/Adafruit_nRF52_Bootloader_OTAFIX). The zips in
# tools/fixtures are the same releases' serial-update packages; the bootloader inside each is the yardstick
# for what this project extracts from the .uf2.
FIX = os.path.join(os.path.dirname(os.path.abspath(__file__)), "fixtures")
def uf2_bootloader(path):
    d = open(path, "rb").read(); mem = {}
    for at in range(0, len(d), 512):
        addr, size = struct.unpack_from("<II", d, at + 12); mem[addr] = d[at + 32:at + 32 + size]
    keys = sorted(a for a in mem if 0xF4000 <= a < 0xFE000)
    img = bytearray(b"\xff" * (keys[-1] + len(mem[keys[-1]]) - 0xF4000))
    for a in keys: img[a - 0xF4000:a - 0xF4000 + len(mem[a])] = mem[a]
    return bytes(img)
# Those zips contain Nordic's SoftDevice, so they are not kept in this repository. To regenerate the
# bootloader goldens, download them into tools/fixtures/ from the OTAFIX releases 0.9.2-OTAFIX2.2-BP1.3
# and 0.9.2-OTAFIX2.3-BP1.4; without them this section is skipped and the existing goldens are left alone.
BOOTLOADERS = [
    ("rak4631", "bootloader_rak4631_otafix2.2.uf2", "wiscore_rak4631_board_bootloader-0.9.2-OTAFIX2.2-BP1.3_s140_6.1.1.zip"),
    ("rak3401", "bootloader_rak3401_otafix2.3.uf2", "wiscore_rak3401_bootloader-0.9.2-OTAFIX2.3-BP1.4_s140_6.1.1.zip"),
]
if not all(os.path.exists(os.path.join(FIX, z)) for _, _, z in BOOTLOADERS):
    print("bootloader goldens: fixtures not present, skipped (see the comment above)")
    BOOTLOADERS = []
for board, uf2, zipname in BOOTLOADERS:
    with zipfile.ZipFile(os.path.join(FIX, zipname)) as z:
        m = json.loads(z.read("manifest.json"))["manifest"]["softdevice_bootloader"]
        sd_bl = z.read(m["bin_file"])
        open(os.path.join(OUT, f"bootloader_{board}_official.bin"), "wb").write(sd_bl[m["sd_size"]:m["sd_size"] + m["bl_size"]])
        open(os.path.join(OUT, f"bootloader_{board}_official.dat"), "wb").write(z.read(m["dat_file"]))
    derived = uf2_bootloader(os.path.join(OUT, uf2))
    tmp = tempfile.mkdtemp()
    open(os.path.join(tmp, "bl.bin"), "wb").write(derived)
    exe = os.path.join(os.path.dirname(sys.executable), "adafruit-nrfutil")
    subprocess.run([exe, "dfu", "genpkg", "--dev-type", "0x0052", "--dev-revision", "52840", "--bootloader",
                    os.path.join(tmp, "bl.bin"), os.path.join(tmp, "bl.zip")], check=True, capture_output=True)
    with zipfile.ZipFile(os.path.join(tmp, "bl.zip")) as z:
        mb = json.loads(z.read("manifest.json"))["manifest"]["bootloader"]
        assert z.read(mb["bin_file"]) == derived, "nrfutil changed the bootloader binary"
        open(os.path.join(OUT, f"bootloader_{board}_expected.dat"), "wb").write(z.read(mb["dat_file"]))
    FakeSerial.written = bytearray(); ts.HciPacket.sequence_number = 0
    Dfu(os.path.join(tmp, "bl.zip"), ts.DfuTransportSerial("FAKE", 115200, False, False, 0)).dfu_send_images()
    open(os.path.join(OUT, f"bootloader_{board}_serial_stream.bin"), "wb").write(FakeSerial.written)
    shutil.rmtree(tmp)
    print(board, "bootloader:", len(derived), "bytes from uf2; stream", len(FakeSerial.written), "bytes")

# ---- the command payloads esptool sends to an ESP32-S3 ROM loader --------------------------------
from esptool.targets import ESP32S3ROM
import esptool.loader as el
esp = ESP32S3ROM.__new__(ESP32S3ROM)
rec = []
def fake_command(op=None, data=b"", chk=0, wait_response=True, timeout=3):
    if op is not None: rec.append({"op": op, "data": data.hex(), "chk": chk})
    return (0, b"0" * 32 + b"\0\0\0\0") if op == 0x13 else (0, b"\0\0\0\0")
esp.command = fake_command
el.log.print = lambda *a, **k: None
esp._port = type("P", (), {"baudrate": 115200, "flushInput": lambda s: None, "flush": lambda s: None})()
def grab(name, fn):
    rec.clear(); fn(); return {"name": name, "commands": [dict(r) for r in rec]}
frame = lambda op, data, chk: (b"\xc0" + (struct.pack("<BBHI", 0, op, len(data), chk) + data)
                               .replace(b"\xdb", b"\xdb\xdd").replace(b"\xc0", b"\xdb\xdc") + b"\xc0")
block = bytes([0xC0, 0xDB, 1, 2, 3, 0xFF] * 100)
def read_back(chip, offset, length):
    """esptool's own read through the ROM loader, given answers of the size the ROM sends."""
    answer = chip.command
    chip.command = lambda op=None, data=b"", chk=0, wait_response=True, timeout=3: (answer(op, data, chk), (0, bytes(64) + b"\0\0\0\0"))[1]
    chip.read_flash_slow(offset, length, None)
    chip.command = answer
cases = [
    grab("sync", lambda: esp.command(esp.ESP_CMDS["SYNC"], b"\x07\x07\x12\x20" + 32 * b"\x55")),
    grab("read_reg", lambda: esp.read_reg(0x40001000)),
    grab("write_reg", lambda: esp.write_reg(0x600080B0, 0x50D83AA1)),
    grab("spi_attach", lambda: esp.flash_spi_attach(0)),
    grab("set_params_16mb", lambda: esp.flash_set_parameters(16 * 1024 * 1024)),
    grab("defl_begin", lambda: esp.flash_defl_begin(1651278, 912345, 0x10000)),
    grab("defl_block", lambda: esp.flash_defl_block(block, 7, timeout=3)),
    grab("md5", lambda: esp.flash_md5sum(0x10000, 1651278)),
    grab("read_flash", lambda: read_back(esp, 0x8000, 100)),
    grab("change_baud", lambda: (setattr(el.time, "sleep", lambda s: None), esp.change_baud(921600))),
]
for c in cases:
    for cmd in c["commands"]:
        cmd["frame"] = frame(cmd["op"], bytes.fromhex(cmd["data"]), cmd["chk"]).hex()
consts = {k: getattr(ESP32S3ROM, k) for k in ("RTC_CNTL_WDTWPROTECT_REG", "RTC_CNTL_WDT_WKEY", "RTC_CNTL_WDTCONFIG0_REG",
          "RTC_CNTL_SWD_WPROTECT_REG", "RTC_CNTL_SWD_WKEY", "RTC_CNTL_SWD_CONF_REG", "RTC_CNTL_SWD_AUTO_FEED_EN",
          "CHIP_DETECT_MAGIC_REG_ADDR", "FLASH_WRITE_SIZE")}
consts["CHIP_DETECT_MAGIC_VALUE"] = ESP32S3ROM.MAGIC_VALUE if hasattr(ESP32S3ROM, "MAGIC_VALUE") else getattr(ESP32S3ROM, "CHIP_DETECT_MAGIC_VALUE", None)
consts["IMAGE_CHIP_ID"] = ESP32S3ROM.IMAGE_CHIP_ID
json.dump({"cases": cases, "constants": consts, "block_hex": block.hex()}, open(os.path.join(OUT, "esp_commands.json"), "w"), indent=1)
# ---- every ESP32-family chip: constants, and the register conversations esptool holds with its ROM ----
import collections
from esptool.targets import ROM_LIST
chips = {}
for cls in ROM_LIST:
    if cls.CHIP_NAME not in ("ESP32", "ESP32-S2", "ESP32-S3", "ESP32-C3", "ESP32-C2", "ESP32-C6", "ESP32-H2"): continue
    c = {k: getattr(cls, k) for k in ("IMAGE_CHIP_ID", "BOOTLOADER_FLASH_OFFSET", "SPI_REG_BASE", "SPI_USR_OFFS", "SPI_USR2_OFFS",
                                      "SPI_MISO_DLEN_OFFS", "SPI_W0_OFFS")}
    chip = cls.__new__(cls)
    ops, regs = [], {}
    def chip_command(op=None, data=b"", chk=0, wait_response=True, timeout=3, _ops=ops, _regs=regs):
        if op == 0x0A:
            addr = struct.unpack("<I", data)[0]; _ops.append(["r", addr]); return (_regs.get(addr, 0), b"\0\0\0\0")
        if op == 0x09:
            addr, val, mask, delay = struct.unpack("<IIII", data); _ops.append(["w", addr, val]); return (0, b"\0\0\0\0")
        _ops.append(["cmd", op, data.hex()]); return (0, b"\0\0\0\0")
    chip.command = chip_command
    chip.secure_download_mode = False; chip.cache = collections.defaultdict(lambda: None)
    regs[cls.SPI_REG_BASE + cls.SPI_W0_OFFS] = 0x00184068        # what the flash chip "answers"
    ops.clear(); c["flash_id"] = chip.flash_id(); c["flash_id_sequence"] = [list(o) for o in ops]
    c["watchdog_sequence"] = None
    if hasattr(chip, "disable_watchdogs"):
        chip.uses_usb_jtag_serial = lambda: True
        regs.clear(); ops.clear(); chip.disable_watchdogs(); c["watchdog_sequence"] = [list(o) for o in ops]
    ops.clear(); chip.flash_defl_begin(4096, 1024, 0x10000); c["defl_begin"] = ops[-1][2]
    # what esptool does to the chip itself before it pulls the reset line
    masked = []
    def before_reset(op=None, data=b"", chk=0, wait_response=True, timeout=3):
        if op == 0x09: masked.append(list(struct.unpack("<III", data[:12])))
        return (0, b"\0\0\0\0")
    chip.command = before_reset
    chip.uses_usb_otg = lambda: False
    pulled, el.ESPLoader.hard_reset = el.ESPLoader.hard_reset, lambda self, uses_usb=False: None
    chip.hard_reset(); el.ESPLoader.hard_reset = pulled
    c["before_reset"] = masked                                   # [register, value, mask]
    c["stay_in_bootloader_reg"] = getattr(cls, "RTC_CNTL_OPTION1_REG", None) if hasattr(cls, "RTC_CNTL_FORCE_DOWNLOAD_BOOT_MASK") else None
    chips[cls.CHIP_NAME] = c
from esptool.cmds import DETECTED_FLASH_SIZES
sizes = {str(k): v for k, v in DETECTED_FLASH_SIZES.items()}
json.dump({"chips": chips, "flash_sizes": sizes}, open(os.path.join(OUT, "esp_chips.json"), "w"), indent=1)

print("goldens written:", sorted(os.listdir(OUT)))
print("nrf stream bytes:", len(FakeSerial.written), "| app.dat:", open(os.path.join(OUT, "app.dat"), "rb").read().hex())
print("esp constants:", consts)
