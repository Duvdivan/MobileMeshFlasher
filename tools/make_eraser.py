"""Builds the nRF52 flash-erase program and proves, in a CPU emulator, exactly what it erases.

Usage:
  python tools/make_eraser.py <folder holding arm-none-eabi-as, -ld, -objcopy, -objdump>

Needs the `unicorn` package. Writes core/src/main/resources/nrf52_erase_page.bin (one 4096-byte page; the
app sends it twice, see tools/eraser/erase.S) only if every emulated run behaves.
"""
import os, struct, subprocess, sys, tempfile, hashlib
from unicorn import Uc, UC_ARCH_ARM, UC_MODE_THUMB, UC_MODE_MCLASS, UC_HOOK_MEM_WRITE, UC_HOOK_MEM_READ, UcError
from unicorn.arm_const import UC_ARM_REG_SP, UC_ARM_REG_PC

here = os.path.dirname(os.path.abspath(__file__))
tools = sys.argv[1]
def tool(name, *args):
    exe = os.path.join(tools, "arm-none-eabi-" + name + (".exe" if os.name == "nt" else ""))
    return subprocess.run([exe, *args], check=True, capture_output=True, text=True).stdout

LINKED_AT, PAGE = 0x27000, 0x1000
with tempfile.TemporaryDirectory() as tmp:
    obj, elf, raw = (os.path.join(tmp, n) for n in ("erase.o", "erase.elf", "erase.bin"))
    tool("as", "-mcpu=cortex-m4", "-mthumb", "-o", obj, os.path.join(here, "eraser", "erase.S"))
    tool("ld", "-Ttext", hex(LINKED_AT), "-e", "start", "-o", elf, obj)
    tool("objcopy", "-O", "binary", "-j", ".text", elf, raw)
    listing = tool("objdump", "-d", "-j", ".text", "--start-address", hex(LINKED_AT + 0x100), elf)
    code = open(raw, "rb").read()
assert len(code) <= PAGE, "the program must fit one page"
page = code + b"\xff" * (PAGE - len(code))
image = page + page                                     # what the app sends

NVMC, POWER, UICR_BOOT, AIRCR = 0x4001E000, 0x40000000, 0x10001014, 0xE000ED0C

def run(load_at, bootloader_at, entry_vector=1, ready_after=3):
    """Runs the image as the bootloader would start it. Returns (pages erased, register writes in order)."""
    uc = Uc(UC_ARCH_ARM, UC_MODE_THUMB | UC_MODE_MCLASS)
    uc.mem_map(0x00000000, 0x100000); uc.mem_write(0, b"\xff" * 0x100000)       # 1 MB flash, blank
    uc.mem_map(0x20000000, 0x40000)                                             # RAM
    uc.mem_map(0x10001000, 0x1000); uc.mem_write(0x10001000, b"\xff" * 0x1000)  # UICR
    uc.mem_map(0x40000000, 0x20000)                                             # peripherals
    uc.mem_map(0xE000E000, 0x1000)                                              # system control block
    uc.mem_write(load_at, image)
    uc.mem_write(UICR_BOOT, struct.pack("<I", bootloader_at))
    writes, polls = [], [0]
    def on_write(u, access, address, size, value, data):
        writes.append((address, value & 0xFFFFFFFF))
        if address == NVMC + 0x508:                                             # a real chip blanks the page
            u.mem_write(value & 0xFFFFF000, b"\xff" * PAGE)
            polls[0] = 0
        if address == NVMC + 0x504: polls[0] = 0
        if address == AIRCR: u.emu_stop()
    def on_read(u, access, address, size, value, data):
        if address == NVMC + 0x400:                                             # READY: busy for a few polls
            polls[0] += 1
            u.mem_write(address, struct.pack("<I", 1 if polls[0] > ready_after else 0))
    uc.hook_add(UC_HOOK_MEM_WRITE, on_write)
    uc.hook_add(UC_HOOK_MEM_READ, on_read)
    sp, _ = struct.unpack("<II", image[:8])
    pc = struct.unpack("<I", image[4 * entry_vector: 4 * entry_vector + 4])[0]
    uc.reg_write(UC_ARM_REG_SP, sp)
    try:
        uc.emu_start(pc, 0xFFFFFFFE, count=200000)
    except UcError as e:
        raise SystemExit(f"emulation failed at load {load_at:#x}, bootloader {bootloader_at:#x}: {e}")
    assert writes and writes[-1] == (AIRCR, 0x05FA0004), "must end by requesting a reset"
    assert writes[-2] == (POWER + 0x51C, 0x4E), "must ask for the serial-only bootloader before resetting"
    assert uc.mem_read(0x27000, PAGE) == page, "the running copy must survive"
    other = [w for w in writes[:-2] if w[0] not in (NVMC + 0x504, NVMC + 0x508)]
    assert not other, f"unexpected register writes: {other}"
    return [v for a, v in writes if a == NVMC + 0x508], writes

report = []
for load_at in (0x26000, 0x27000):
    for top in (0xF4000, 0xED000, 0xFE000, 0x29000):
        pages, writes = run(load_at, top)
        assert pages == list(range(0x28000, top, PAGE)), f"wrong pages at load {load_at:#x}, top {top:#x}"
        config = [v for a, v in writes if a == NVMC + 0x504]
        assert config == [2, 0], "erase must be enabled once and switched off afterwards"
        assert writes[0] == (NVMC + 0x504, 2) and writes[-3] == (NVMC + 0x504, 0)
        report.append(f"load {load_at:#x}, bootloader {top:#x}: erased {len(pages)} pages {pages[0]:#x}..{pages[-1]:#x}")
    for bad in (0xFFFFFFFF, 0x00000000, 0xF4800, 0x28000, 0x27000, 0xFF000, 0x100000, 0xF4001):
        pages, writes = run(load_at, bad)
        assert pages == [] and len(writes) == 2, f"implausible bootloader address {bad:#x} must erase nothing"
    for vector in (2, 3, 4, 5, 6):                      # a fault of any kind goes straight to the bootloader
        pages, writes = run(load_at, 0xF4000, entry_vector=vector)
        assert pages == [] and len(writes) == 2
    report.append(f"load {load_at:#x}: 8 implausible bootloader addresses and 5 fault entries erased nothing")

out = os.path.join(here, "..", "core", "src", "main", "resources", "nrf52_erase_page.bin")
open(out, "wb").write(page)
print(listing.split("\n\n", 1)[-1].strip())
print("\n".join(report))
print(f"program {len(code)} bytes, sha256 of the page {hashlib.sha256(page).hexdigest()}")
