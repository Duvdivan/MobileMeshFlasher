"""Simulated radio boards for boardsim: what is on the far end of the virtual cable.

Each board behaves as the real one does where it matters to a flasher: how it is reset, how it leaves and
rejoins USB, what its bootloader accepts, and what ends up in its flash, which a test can then compare with
the file that was flashed. Written from Espressif's serial protocol documentation, Adafruit's nRF52
bootloader source and MeshCore's firmware source.
"""
import hashlib
import pathlib
import struct
import threading
import time
import zlib

from usbip import CdcSerial, Ch340Serial, Cp210xSerial, _endpoint, _interface

ERASE_PROGRAM = pathlib.Path(__file__).parents[2] / "core/src/main/resources/nrf52_erase_page.bin"


def later(seconds, work):
    t = threading.Timer(seconds, work)
    t.daemon = True
    t.start()
    return t


# ---- firmware: what answers on the serial port while a board is running --------------------------------

class Firmware:
    """Firmware that prints nothing and ignores what it is sent."""
    needs_dtr = False

    def start(self, say):
        self.say = say

    def heard(self, data):
        pass


class MeshCoreNode(Firmware):
    """The text command line of a MeshCore repeater, room server or sensor (examples/simple_repeater/main.cpp)."""

    def __init__(self, role="repeater", board="Heltec V3", version="v1.14.1 (Build: 01-Dec-2026)", name="Sim Repeater", boot=1.0, chatter=False, keeps=False):
        """[boot] is how long it takes to start. With [keeps] what it is sent before then is kept and dealt with afterwards, as the chip's own USB port does."""
        self.keeps, self.waiting = keeps, b""
        self.role, self.board, self.version, self.boot, self.chatter = role, board, version, boot, chatter
        self.settings = {
            "name": name, "lat": "0.0", "lon": "0.0", "owner.info": "", "radio": "910.5250244,62.5,7,5", "tx": "22",
            "radio.rxgain": "on", "guest.password": "", "repeat": "on", "path.hash.mode": "0", "loop.detect": "off",
            "txdelay": "0.5", "direct.txdelay": "0.3", "rxdelay": "0.0", "af": "1.0", "int.thresh": "0.0", "cad": "off",
            "agc.reset.interval": "0", "multi.acks": "0", "flood.max": "64", "flood.max.advert": "8", "flood.max.unscoped": "64",
            "flood.advert.interval": "47", "advert.interval": "0", "advert.loc": "prefs"}
        self.fixed = {"role": role, "public.key": "A1" * 32}
        self.password = "password"
        self.powersaving = "off"
        self.private_key = "70" * 64
        self.line = ""
        self.commands = []
        self.restart = lambda: None

    def start(self, say):
        super().start(say)
        self.awake = time.time() + self.boot
        self.line, self.waiting = "", b""
        def up():
            say(f"Repeater ID: {self.fixed['public.key']}\r\n".encode()); kept, self.waiting = self.waiting, b""
            if kept: self.heard(kept)
        later(self.boot, up)

    def heard(self, data):
        if time.time() < self.awake:
            if self.keeps: self.waiting += data
            return
        out = b""
        for c in data.decode("latin-1"):                 # byte for byte, as the firmware echoes it
            if c != "\n":
                self.line += c; out += c.encode("latin-1")
            if c == "\r":
                command, self.line = self.line[:-1].encode("latin-1").decode("utf-8", "replace"), ""
                self.commands.append(command)
                reply = self.answer(command)
                if self.chatter:
                    out += b"\n12:00:01 - 24/12/2026 U: RX, len=54 (type=4, route=F, payload_len=40)\r"
                out += b"\n" + (f"  -> {reply}\r\n".encode() if reply else b"")
        self.say(out)

    def answer(self, c):
        word, _, rest = c.partition(" ")
        if c == "ver": return self.version
        if c == "board": return self.board
        if c == "clock": return "12:00 - 27/12/2026 UTC"
        if c == "advert": return "OK - Advert sent"
        if c == "neighbors": return "AABBCCDD:120:44\n11223344:300:-12"
        if c == "reboot": later(0.2, self.restart); return ""
        if word == "time": return "OK - clock set: 12:00 - 27/12/2026 UTC"
        if word == "password": self.password = rest; return "password now: " + rest
        if c == "powersaving": return self.powersaving
        if word == "powersaving": self.powersaving = rest; return "on - After 2 minutes" if rest == "on" else "off"
        if c == "get prv.key": return "> " + self.private_key
        if word == "get":
            v = self.fixed.get(rest, self.settings.get(rest))
            return f"> {v}" if v is not None else f"unknown config: {rest}"
        if word == "set":
            key, space, value = rest.partition(" ")
            if not space and key != "ro.password": return f"unknown config: {key}"       # the firmware compares "key ", space included
            if key == "prv.key":
                if len(value) != 128 or value.startswith("00"): return "Error, bad key"
                self.private_key = value; self.fixed["public.key"] = hashlib.sha256(value.encode()).hexdigest().upper()
                return "OK, reboot to apply! New pubkey: " + self.fixed["public.key"]
            if key not in self.settings: return f"unknown config: {key}"
            if key == "flood.advert.interval" and value not in ("0",) and not 3 <= float(value) <= 168: return "Error: interval range is 3-168 hours"
            self.settings[key] = value
            return "OK - reboot to apply" if key == "radio" else "OK"
        return "Unknown command"


class EagerlyDeafNode(MeshCoreNode):
    """ZephCore up to 1.19.1 on the chip's own USB port: sent anything while it starts, it takes in nothing more, and a restart does not
    help, until the chip's bootloader has emptied the port (its pull request 136)."""

    def __init__(self, deaf=False, **more): super().__init__(**{"board": "Heltec V4", "version": "v1.19.1-zephcore (Build: 16-Dec-2026)", "boot": 5.0, **more}); self.deaf, self.went_deaf = deaf, 0

    def heard(self, data):
        if self.deaf: return
        if time.time() < self.awake: self.deaf = True; self.went_deaf += 1; return
        super().heard(data)


class PowerSaverNode(MeshCoreNode):
    """A PowerSaving build (IoTThinks/MeshCore, PowerSaving-v19): the commands it adds, worded as its source words them."""

    LEVELS = {"on": 3, "conservative": 3, "balanced": 6, "max": 8, "overdrive": 9, "riskyWorkingMax": 10}

    def __init__(self, serial_sleeps=False, **more):
        super().__init__(**{"version": "v1.19.0-PowerSaving19 (Build: 19-Dec-2026)", **more})
        self.powersaving, self.serial_sleeps = "on", serial_sleeps
        self.rx = dict(on=True, level=6, preamble=16, listen=33600, sleep=94900)
        self.gps, self.period, self.battery, self.hours = "off", 86400, None, 0
        self.settings["radio.fem.rxgain"] = "off"

    def answer(self, c):
        reply = self._own(c)
        return super().answer(c) if reply is None else reply

    def _own(self, c):
        word, _, rest = c.partition(" ")
        r = self.rx
        if c == "get cad": return f"> {self.settings['cad']}; channel busy: 5"
        if c == "powersaving on" and self.serial_sleeps: self.powersaving = "on"; return "on - After 5 minutes. Serial console will be off."
        if c == "powersaving on": self.powersaving = "on"; return "on - Immediate effect"
        if c == "get radio.rxps":
            return (f"> desired={'on' if r['on'] else 'off'},effective={'armed' if r['on'] else 'continuous'},supported=yes,err=0,fail=0,level={r['level']},catch=10.2,"
                    f"preamble={r['preamble']},rx={r['listen']},sleep={r['sleep']},erx=34000,eslp=96000")
        if c.startswith("set radio.rxps "):
            v = c[15:].split()
            if v == ["off"]: r["on"] = False
            elif v[0] in self.LEVELS: r.update(on=True, level=self.LEVELS[v[0]], preamble=16)
            elif v[0] == "level": r.update(on=True, level=int(v[1]), preamble=int(v[3]) if len(v) > 3 else 0)
            elif len(v) == 2: r.update(on=True, level=0, preamble=0, listen=int(v[0]), sleep=int(v[1]))
            else: return "ERROR: use off|on|conservative|balanced|max|overdrive|riskyWorkingMax|level <1-10>|<rx_us> <sleep_us>"
            return f"OK - on,level={r['level']}"
        if c == "get radio.fem.rxps": return "> on, inactive (LNA off), 0 gated sleeps"
        if c in ("gps on", "gps off"): self.gps = rest; return "OK"
        if c == "gps": return f"> on, waiting, 9 sats 40m ago, periodic ({self.period}s), wake in 23h 10m" if self.gps == "on" else f"> off, periodic ({self.period}s)"
        if c == "gps period": return f"> {self.period}"
        if c.startswith("gps period "): self.period = int(c.split()[-1]); self.gps = "on"; return "OK"
        if c == "gps firstfix": return "> 3600"
        if c == "batcontrol": return "batt:4012 mV, fwd control: off" if not self.battery else "batt:4012 mV, fwd:on (suspend <%d, resume >=%d mV)" % self.battery
        if c == "batcontrol off": self.battery = None; return "OK - battery fwd control off"
        if word == "batcontrol": self.battery = tuple(map(int, rest.split())); return "OK - suspend <%d, resume >=%d mV (now 4012 mV, fwd:on)" % self.battery
        if c == "get reboot.interval": return f"> {self.hours}" if self.hours else "disabled"
        if c.startswith("set reboot.interval "): self.hours = int(c.split()[-1]); return f"OK - reboot.interval set to {self.hours}" if self.hours else "reboot.interval disabled"
        return None


class ObserverNode(MeshCoreNode):
    """Observer firmware: a repeater that also reports to MQTT brokers over Wi-Fi (agessaman/MeshCore, src/helpers/CommonCLI_Observer.cpp).

    [network] is the name and password of the Wi-Fi around it. It joins two seconds after a start, if it has been told both.
    """
    BROKERS = "analyzer-us analyzer-eu nz-analyzer meshmapper meshrank waev meshomatic cascadiamesh tennmesh inwmesh bostonmesh corecomms meshtexas custom none".split()

    def __init__(self, network=("Barn", "correct horse"), **more):
        super().__init__(**{"version": "v1.19.0.3 (Build: 20-Dec-2026)", **more})
        self.network = network
        self.trouble = {}                      # what it says of a broker that will not have it, by the broker's name
        self.own = {"wifi.ssid": "", "wifi.pwd": "", "mqtt.iata": "", "mqtt.rx": "on", "mqtt.tx": "advert", "mqtt.owner": "", "mqtt.email": "", "timezone": ""}
        for i in range(1, 7):
            self.own |= {f"mqtt{i}.preset": {1: "analyzer-us", 2: "analyzer-eu"}.get(i, "none"), f"mqtt{i}.server": "", f"mqtt{i}.port": "0", f"mqtt{i}.username": "", f"mqtt{i}.password": "", f"mqtt{i}.token": "", f"mqtt{i}.audience": "", f"mqtt{i}.iata": "", f"mqtt{i}.topic": ""}
        self.at_start = dict(self.own)

    def start(self, say):
        super().start(say); self.at_start = dict(self.own)

    def online(self): return time.time() > self.awake + 2 and (self.at_start["wifi.ssid"], self.at_start["wifi.pwd"]) == self.network

    def answer(self, c):
        reply = self._own(c)
        return super().answer(c) if reply is None else reply

    def _own(self, c):
        o = self.own
        if c.startswith("get mqtt.presets"):
            names, used, page, i = self.BROKERS, 0, [], int(c[16:].strip() or 0)
            while i < len(names) and used + len(names[i]) + 1 < 160 - 18 - 80: page.append(names[i]); used += len(names[i]) + 1; i += 1       # shorter pages than the firmware's, so that there are several
            return ",".join(page) + (f"... next:{i}" if i < len(names) else "")
        if c == "get link.status": return "> wifi: connected, IP: 192.168.1.23, RSSI: -57 dBm, uptime: 12s" if self.online() else "> wifi: disconnected"
        if c == "get mqtt.status":
            def state(i): return "wait" if o[f"mqtt{i}.preset"] != "meshrank" and not o["mqtt.iata"] else "inactive" if i > 3 else "ok" if self.online() and o[f"mqtt{i}.preset"] not in self.trouble else "disc"
            return "> msgs: on" + "".join(f", {i}: {o[f'mqtt{i}.preset']} ({state(i)})" for i in range(1, 7) if o[f"mqtt{i}.preset"] != "none") + ", q:0"
        word, _, rest = c.partition(" ")
        if word == "get" and rest.endswith(".diag"): return f"> {rest[:5]}: " + self.trouble.get(o[f"{rest[:5]}.preset"], "disc, no error info")
        if word == "get" and rest in o:
            part = rest.split(".")[-1]
            unset = {"owner": "(not set)", "email": "(not set)", "token": "(not set)", "audience": "(not set - custom slots use username/password auth)", "topic": "(default: meshcore/{iata}/{device}/{type})"}.get(part, "")
            if part == "iata" and rest != "mqtt.iata": unset = f"(not set - using mqtt.iata: {o['mqtt.iata'] or 'not set'})"
            return "> " + (o[rest] or unset)
        key, space, value = rest.partition(" ")
        if word != "set" or not space or key not in o: return None
        if key.endswith(".preset"):
            if value not in self.BROKERS: return "Error: unknown preset. Use 'get mqtt.presets'"
            taken = [i for i in range(1, 7) if f"mqtt{i}.preset" != key and o[f"mqtt{i}.preset"] == value]
            if taken and value not in ("none", "custom"): return f"Error: preset '{value}' is already assigned to slot {taken[0]}"
        if key.endswith(".topic") and o[f"mqtt{key[4]}.preset"] != "custom": return "Error: topic template only applies to custom preset slots"
        if key.endswith("iata") and value and not (len(value) == 3 and value.isalnum()): return "Error: IATA code must be exactly 3 letters/digits (e.g. DEN)"
        o[key] = value
        return f"OK - slot {key[4]} preset: {value}" + (" (slot inactive on this hardware)" if int(key[4]) > 3 and value != "none" else "") if key.endswith(".preset") else "OK"


class ConduitSim(MeshCoreNode):
    """MeshOMatic's Conduit: MeshCore's command line with what that firmware adds (its CommonCLI.cpp). A new one lays out its storage
    first, says its code once, and stays off Wi-Fi until it is told of a network that is there: [network]."""
    CODE = "K7Q2ZP"

    def __init__(self, network=("Barn", "correct horse"), hardware="heltec-v4-s3", boot=6.0, stalls=(), **more):
        """[stalls] is what it is busy with, once each: ("time ", 10) has it answer that command, and whatever follows, ten seconds late.
        [falls_over] are commands that, once each, it takes on board and then leaves USB over, by way of [crash]."""
        self.stalls, self.falls_over, self.crash = dict(stalls), [], None
        super().__init__(**{"version": "v1.14.1 (Build: 26-Dec-2026)", "name": "MeshOMatic Conduit", "board": "Heltec V4", "boot": boot, "keeps": True, **more})
        self.hardware, self.network, self.wifi_password, self.joined, self.password, self.told = hardware, network, "", 0, "changeme", False
        self.settings |= {"radio": "869.6179810,62.5,8,8", "tx": "-7", "mqtt.iata": "XXX", "mqtt.tx": "advert", "wifi.ssid": "", "dutycycle": "10.0%", "path.hash.auto": "on"}

    def start(self, say):
        super().start(say); self.joined = 0
        def up():
            if not self.told: self.told = True; say(f"[FS] formatted\r\n[claim] new pairing code: {self.CODE}\r\n".encode())
            self._join()
        later(self.boot + 0.05, up)

    def heard(self, data):
        busy = next((c for c in self.stalls if data.decode("latin-1").startswith(c)), None)
        if busy is None or time.time() < self.awake: return super().heard(data)
        seconds = self.stalls.pop(busy); self.waiting += data; self.awake = time.time() + seconds             # what comes meanwhile waits its turn
        def go(): kept, self.waiting = self.waiting, b""; self.heard(kept)
        later(seconds + 0.02, go)

    def _join(self): self.joined = time.time() + 2.5 if (self.settings["wifi.ssid"], self.wifi_password) == self.network else 0

    def answer(self, c):
        for f in [f for f in self.falls_over if c.startswith(f)]: self.falls_over.remove(f); super().answer(c); self.crash(); return ""
        if c == "get pwrmgt.bootreason": return "> Reset: Brownout; Shutdown: Unknown"
        if c == "set advert.loc share": return "Error, must be: none or prefs"
        if c.startswith("set path.hash.mode "): self.settings["path.hash.auto"] = "off"
        if c == "info":
            self.say(('{"hw_tag":"%s","mac":"020000000001","fw_version":"2026-12-26.6967d397","fw_channel":"conduit-heltec-v4","build_id":"6967d397","radio_chip":"SX1262","radio_range_mhz":[150.0,960.0],"radio_tx":"on","fs":"ok"}\r\n' % self.hardware).encode())
            return "(OK - info)"
        if c == "wifi.reconnect": self._join(); return f"OK - WiFi.begin() called with SSID '{self.settings['wifi.ssid']}' (watch wifi.status)"
        if c == "get wifi.status":
            if self.joined and time.time() > self.joined: return "> connected, IP: 192.168.1.57, RSSI: -61 dBm, uptime: 3s"
            if self.joined or not self.settings["wifi.ssid"]: return "> disconnected (code: 6)"
            return "> no_ssid: SSID not found (reason: 201)" if self.settings["wifi.ssid"] != self.network[0] else "> disconnected: auth failed (check password) (reason: 202)"
        if c.startswith("set wifi.pwd "): self.wifi_password = c[13:]; return "OK"
        if c.startswith("set dutycycle "): self.settings["dutycycle"] = c.split()[-1] + ".0%"; return "OK - " + self.settings["dutycycle"]
        if c.startswith("set radio "): self.settings["radio"] = c[10:]; return "OK - applying now"
        if c.startswith("set prv.key") or c == "get prv.key" or "tx.unlock" in c: self.commands.append("!! " + c); return "Error"
        return super().answer(c)


class MeshCoreCompanion(Firmware):
    """USB companion firmware: binary frames, no text command line (examples/companion_radio/MyMesh.cpp)."""

    def __init__(self, board="Heltec V3", version="v1.14.1"):
        self.board, self.version, self.buffer, self.frames = board, version, bytearray(), []

    def heard(self, data):
        self.buffer += data
        while True:
            at = self.buffer.find(b"<")
            if at < 0: self.buffer.clear(); return
            del self.buffer[:at]
            if len(self.buffer) < 3: return
            size = self.buffer[1] | self.buffer[2] << 8
            if size == 0: del self.buffer[:3]; continue
            if len(self.buffer) < 3 + size: return
            frame = bytes(self.buffer[3:3 + size]); del self.buffer[:3 + size]
            self.frames.append(frame)
            if frame[0] == 22 and len(frame) >= 2:
                reply = bytes([13, 14, 50, 8]) + bytes(4) + b"01-Dec-2026".ljust(12, b"\0") + self.board.encode().ljust(40, b"\0") + self.version.encode().ljust(20, b"\0") + bytes([0, 0])
                self.say(b">" + struct.pack("<H", len(reply)) + reply)


class MeshtasticNode(Firmware):
    """Answers a Meshtastic app's first request with replies recorded from Meshtastic's own library."""

    def __init__(self, reply=None):
        golden = pathlib.Path(__file__).parents[2] / "core/src/test/resources/golden/meshtastic_reply_new.bin"
        self.reply = reply or golden.read_bytes()
        self.got = b""

    @classmethod
    def built_for(cls, env, model, version="2.7.26.54e0d8d"):
        """One that says it was built as [env], for hardware model number [model]: my_info, metadata and the end of its answer (mesh.proto)."""
        def number(v):
            out = b""
            while True:
                v, low = v >> 7, v & 0x7F
                out += bytes([low | (0x80 if v else 0)])
                if not v: return out
        def field(n, v): return number(n << 3) + number(v) if isinstance(v, int) else number(n << 3 | 2) + number(len(v)) + v
        def frame(m): return b"\x94\xc3" + struct.pack(">H", len(m)) + m
        return cls(frame(field(3, field(1, 1234) + field(13, env.encode()))) + frame(field(13, field(1, version.encode()) + field(9, model))) + frame(field(7, 69420)))

    def heard(self, data):
        self.got += data
        if b"\x94\xc3" in data and b"\x18" in data:
            self.say(b"INFO  | 12:00:01 5 [SerialConsole] hello\r\n" + self.reply)


def pb_read(data):
    """The fields of a protobuf message as (number, wire type, value) in order; a value of wire type 2 or 5 is bytes."""
    out, at = [], 0
    def number():
        nonlocal at
        v = shift = 0
        while True:
            b = data[at]; at += 1; v |= (b & 0x7F) << shift; shift += 7
            if not b & 0x80: return v
    while at < len(data):
        tag = number(); wire = tag & 7
        if wire == 0: out.append((tag >> 3, 0, number())); continue
        size = number() if wire == 2 else {1: 8, 5: 4}[wire]
        out.append((tag >> 3, wire, data[at:at + size])); at += size
    return out


def pb(*fields):
    """A protobuf message of (number, value) pairs, where a value is a whole number or bytes; four bytes in a list are a fixed32."""
    def number(v):
        out = b""
        while True:
            v, low = v >> 7, v & 0x7F
            out += bytes([low | (0x80 if v else 0)])
            if not v: return out
    return b"".join(number(n << 3) + number(v) if isinstance(v, int) else number(n << 3 | 5) + bytes(v) if isinstance(v, list) else number(n << 3 | 2) + number(len(v)) + v for n, v in fields)


def pb_get(data, *path):
    """What is at the end of [path] in nested messages; None if it is not there."""
    for n in path:
        data = next((v for k, _, v in reversed(pb_read(data)) if k == n), None)
        if data is None: return None
    return data


class ReportingNode(Firmware):
    """A Meshtastic node that keeps its settings, takes new ones as admin messages, and restarts after a transaction, as
    AdminModule.cpp has it. It starts from settings recorded from Meshtastic's own library. [network] and [server] are what is
    really out there: it is online when it has been told those."""

    def __init__(self, network=(b"Barn", b"correct horse"), server=b"mqtt.example.org", wifi=True, managed=False, restart_seconds=2.0):
        golden = pathlib.Path(__file__).parents[2] / "core/src/test/resources/golden/meshtastic_reply_settings.bin"
        self.network_there, self.server_there, self.restart_seconds = network, server, restart_seconds
        self.sent, data, at = [], golden.read_bytes(), 0
        while (at := data.find(b"\x94\xc3", at)) >= 0:
            size = struct.unpack(">H", data[at + 2:at + 4])[0]
            if size > 512: at += 2; continue
            self.sent.append(data[at + 4:at + 4 + size]); at += 4 + size
        if not wifi: self.sent = [pb((13, pb((1, b"2.7.26.abc1234"), (5, 1), (9, 9)))) if pb_get(m, 13) else m for m in self.sent]
        if managed: self.sent = [pb((5, pb((8, pb((4, 1), (5, 1)))))) if pb_get(m, 5, 8) else m for m in self.sent]
        self.admin, self.open, self.saves, self.wrong, self.buffer, self.awake = [], False, 0, [], b"", 0
        self.restart = lambda: None

    def start(self, say): super().start(say); self.awake = time.time() + 1.0; self.buffer = b""; self.open = False

    def setting(self, *path):
        """What is held at [path], counted from FromRadio: 5, 4 is the network's settings, 9, 1 the MQTT ones."""
        return next((v for v in (pb_get(m, *path) for m in self.sent) if v is not None), None)

    def channel(self, index): return next(c for c in (pb_get(m, 10) for m in self.sent) if c is not None and (pb_get(c, 1) or 0) == index)

    def heard(self, data):
        if time.time() < self.awake: return
        self.buffer += data
        while (at := self.buffer.find(b"\x94\xc3")) >= 0 and len(self.buffer) >= at + 4:
            size = struct.unpack(">H", self.buffer[at + 2:at + 4])[0]
            if len(self.buffer) < at + 4 + size: return
            message, self.buffer = self.buffer[at + 4:at + 4 + size], self.buffer[at + 4 + size:]
            if pb_get(message, 3) == 69420: self.say(b"INFO  | 12:00:01 5 [SerialConsole] hello\r\n" + b"".join(map(self._frame, self.sent)))
            elif pb_get(message, 1): self._packet(pb_get(message, 1))

    def _frame(self, m): return b"\x94\xc3" + struct.pack(">H", len(m)) + m

    def _packet(self, packet):
        to, id, data = pb_get(packet, 2), struct.unpack("<I", pb_get(packet, 6))[0], pb_get(packet, 4)
        self.say(self._frame(pb((11, pb((2, 15), (3, 16), (4, id))))))
        if to != bytes.fromhex("d4c3b2a1") or pb_get(data, 1) != 6: self.wrong.append(packet); return
        admin = pb_get(data, 2); kind = pb_read(admin)[0][0]; self.admin.append(kind)
        if kind == 16:
            wifi, mqtt = self.setting(5, 4), self.setting(9, 1)
            joined = pb_get(wifi, 1) == 1 and (pb_get(wifi, 3), pb_get(wifi, 4)) == self.network_there and time.time() > self.awake + 1
            status = pb((1, [192, 168, 1, 23]), (2, 1), *([(3, 1)] if pb_get(mqtt, 1) == 1 and pb_get(mqtt, 2) == self.server_there else [])) if joined else b""
            said = pb((17, pb((1, pb((1, status), (2, pb_get(wifi, 3) or b""))))))
            self.say(self._frame(pb((2, pb((1, list(to)), (2, list(to)), (4, pb((1, 6), (2, said))))))))
            return
        if self.setting(5, 8) and pb_get(self.setting(5, 8), 4) == 1: return                       # managed: local admin messages are ignored
        if kind == 64: self.open = True
        elif kind == 65: self.open = False; self.saves += 1; later(self.restart_seconds, self.restart)
        elif not self.open: self.wrong.append(packet)
        elif kind == 34: self._keep(5, pb_get(admin, 34))
        elif kind == 35: self._keep(9, pb_get(admin, 35))
        elif kind == 33: new = pb_get(admin, 33); self.sent = [pb((10, new)) if pb_get(m, 10) is not None and (pb_get(m, 10, 1) or 0) == (pb_get(new, 1) or 0) else m for m in self.sent]

    def _keep(self, field, config):
        which = pb_read(config)[0][0]
        self.sent = [pb((field, config)) if pb_get(m, field) is not None and pb_read(pb_get(m, field))[0][0] == which else m for m in self.sent]


# ---- ESP32 ----------------------------------------------------------------------------------------------

CHIPS = {  # image chip id, SPI base, USR, USR2, MISO_DLEN, W0, words in a compressed-write start, identification word
    "ESP32": (0, 0x3FF42000, 0x1C, 0x24, 0x2C, 0x80, 4, 0x00F01D83),
    "ESP32-S3": (9, 0x60002000, 0x18, 0x20, 0x28, 0x58, 5, 0x9),
    "ESP32-C3": (5, 0x60002000, 0x18, 0x20, 0x28, 0x58, 5, 0x1B31506F),
    "ESP32-C6": (13, 0x60003000, 0x18, 0x20, 0x28, 0x58, 5, 0x2CE0806F),
}


def slip(data):
    return b"\xc0" + data.replace(b"\xdb", b"\xdb\xdd").replace(b"\xc0", b"\xdb\xdc") + b"\xc0"


class SlipReader:
    def __init__(self): self.buffer, self.inside = bytearray(), False

    def frames(self, data):
        out = []
        for b in data:
            if b == 0xC0:
                if self.inside and self.buffer:
                    out.append(bytes(self.buffer).replace(b"\xdb\xdc", b"\xc0").replace(b"\xdb\xdd", b"\xdb")); self.inside = False
                else:
                    self.inside = True
                self.buffer.clear()
            elif self.inside:
                self.buffer.append(b)
        return out


class EspBoard:
    """An ESP32-family board: a ROM bootloader, flash, and whatever firmware the test says it runs.

    [link] is "native" (the chip's own USB port), "cp210x", "ch340", or "firmware": a port the firmware runs
    itself and names [usb_name], which is gone while the bootloader runs. [auto_reset] False is a board whose
    reset lines are not wired, so it only enters its bootloader by hand (press_boot).
    """
    STAY = 0x6000812C                       # the register whose lowest bit keeps an S3 in its bootloader

    def __init__(self, bus, chip="ESP32-S3", flash_mb=16, link="native", firmware=None, auto_reset=True, erase_seconds_per_mb=0.02, boot_seconds=0.15, usb_name="BQ Station G2"):
        self.usb_name = usb_name
        self.baud = 0
        self.bus, self.chip, self.link, self.auto_reset = bus, chip, link, auto_reset
        self.info = CHIPS[chip]
        self.flash = bytearray(b"\x55" * (flash_mb << 20))
        self.flash_mb = flash_mb
        self.firmware = firmware or Firmware()
        self.firmware.restart = self.start_firmware
        self.firmware_after = None           # what it runs once something has been written to it, if not the same as before
        self.erase_pace, self.boot_seconds = erase_seconds_per_mb, boot_seconds
        self.mode = "off"
        self.device = None
        self.log = []
        self.fail_at_block = None            # unplug the cable at this block of the next write
        self.corrupt = False                 # the last byte of a write does not hold
        self.block_seconds = 0               # how long each block takes, for a test that has to get in while it writes
        self.noisy_above, self.noise_every = None, 1      # above this speed, one block in so many arrives garbled
        self.arrived = self.damaged = 0
        self.regs = {}
        self.boot_flag = False
        self.held = False
        self.resets = 0
        self.sent = 0

    # -- the cable --
    def plug(self):
        chip_port = lambda: CdcSerial(self, 0x303A, 0x1001, "Espressif", "USB JTAG/serial debug unit", "F0:F5:BD:00:00:01", jtag=True)
        own_port = lambda: chip_port() if self.mode == "rom" else CdcSerial(self, 0x303A, 0x1001, "Espressif Systems", self.usb_name)
        make = {"native": chip_port, "cp210x": lambda: Cp210xSerial(self), "ch340": lambda: Ch340Serial(self), "firmware": own_port}[self.link]
        if self.mode != "rom":
            self.start_firmware()
        self.baud = 0
        self.bus.plug(make())
        return self

    def _replug(self, mode):
        """Leaves USB and comes back as something else, as a board does whose firmware runs the port."""
        self.device.unplug()
        self.mode = mode
        self.slip, self.inflate = SlipReader(), None
        later(0.7, self.plug)

    def attach(self, device): self.device = device
    def unplug(self): self.device.unplug()
    def unplugged(self): self.log.append("unplugged")

    @property
    def deaf(self): return self.mode == "firmware" and getattr(self.firmware, "deaf", False)

    def speed(self, baud):
        self.log.append(f"baud {baud}"); self.baud = baud
        if baud == 1200 and self.link == "firmware" and self.mode == "firmware":        # Arduino's USBCDC::_onLineCoding
            self.log.append("asked for the bootloader"); self.regs[self.STAY] = 1
            self._replug("rom")

    def say(self, data):
        if self.link == "firmware" and self.mode == "firmware" and not (self.device and self.device.dtr): return   # tud_cdc_n_connected
        if self.device: self.device.write(data)

    def lines(self, dtr, rts):
        if not self.auto_reset or (self.link == "firmware" and self.mode == "firmware"): return
        if self.link in ("native", "firmware"):                                       # TRM, "USB Serial/JTAG: resetting the chip"
            if not dtr and not rts: self.boot_flag = False
            elif dtr and not rts: self.boot_flag = True
            elif rts and not dtr: self._reset(self.boot_flag)
        else:                                                           # the usual two-transistor circuit
            if rts and not dtr:
                self.held = True
            elif self.held and not (rts and not dtr):
                self.held = False
                later(0.004, lambda: self._reset(self.device.dtr and not self.device.rts))

    def press_boot(self):
        """Hold BOOT, tap RESET."""
        self._reset(True)

    def press_reset(self):
        self._reset(False)

    def _reset(self, download):
        self.resets += 1
        if self.regs.get(self.STAY, 0) & 1 and not download:
            self.log.append("reset, but told to stay in the bootloader"); download = True
        if self.link == "firmware" and not download:
            self.log.append("reset into firmware"); self._replug("off"); return
        self.log.append("reset into " + ("bootloader" if download else "firmware"))
        if download:
            if hasattr(self.firmware, "deaf"): self.firmware.deaf = False
            self.mode = "rom"; self.device.take_in_held(); self.slip = SlipReader(); self.inflate = None
            self.say(b"ESP-ROM:esp32s3-20210327\r\nwaiting for download\r\n")
        else:
            self.start_firmware()

    def start_firmware(self):
        if self.firmware_after and self.arrived: self.firmware, self.firmware_after = self.firmware_after, None; self.firmware.restart = self.start_firmware
        self.mode = "firmware"
        self.firmware.start(self.say)

    def received(self, data):
        if self.mode == "firmware":
            self.firmware.heard(data)
        elif self.mode == "rom":
            for frame in self.slip.frames(data): self._command(frame)

    def install(self, image, slot_note=None):
        """Puts a full image in flash, as if flashed before. [slot_note] is which firmware slot (1 or 2) it last started."""
        self.flash[0:len(image)] = image
        if slot_note:
            seal = zlib.crc32(struct.pack("<I", slot_note), 0xFFFFFFFF) & 0xFFFFFFFF
            self.flash[0xF000:0xF020] = struct.pack("<I", slot_note) + b"\xff" * 24 + struct.pack("<I", seal)
        return self

    # -- the ROM --
    def _reply(self, op, value=0, body=b"", error=0):
        data = body + bytes([1 if error else 0, error, 0, 0])
        self.say(slip(struct.pack("<BBHI", 1, op, len(data), value) + data))

    def _command(self, p):
        if len(p) < 8 or p[0] != 0: return
        op, size, check = struct.unpack("<xBHI", p[:8]); data = p[8:]
        if len(data) != size: self.log.append(f"bad length in 0x{op:02X}"); return
        chip_id, spi, usr, usr2, dlen, w0, words, magic = self.info
        if op == 0x08:
            for _ in range(8): self._reply(op, 0x20120707)
        elif op == 0x14:
            if self.chip == "ESP32": self._reply(op, error=0xFF)
            else: self._reply(op, body=struct.pack("<III", 0, 0, 0) + struct.pack("<II", chip_id, 0))
        elif op == 0x0A:
            at = struct.unpack("<I", data)[0]
            self._reply(op, magic if at == 0x40001000 else self.regs.get(at, 0))
        elif op == 0x09:
            at, value, mask, _ = struct.unpack("<IIII", data)
            self.regs[at] = self.regs.get(at, 0) & ~mask & 0xFFFFFFFF | value & mask
            if at == spi and value & 1 << 18:
                if self.regs.get(spi + usr2, 0) & 0xFF == 0x9F:
                    self.regs[spi + w0] = {4: 0x16, 8: 0x17, 16: 0x18, 32: 0x19}[self.flash_mb] << 16 | 0x4068
                self.regs[at] = 0
            self._reply(op)
        elif op in (0x0D, 0x0B): self._reply(op)
        elif op == 0x0F: self._reply(op)
        elif op == 0x0E:                                                # read up to 64 bytes of flash
            at, n = struct.unpack("<II", data[:8])
            self._reply(op, body=bytes(self.flash[at:at + n]).ljust(64, b"\0"))
        elif op == 0x10:
            if len(data) != words * 4: self._reply(op, error=0x05); return
            erase, self.blocks, block, self.at = struct.unpack("<IIII", data[:16])
            if self.at + erase > len(self.flash) + 1024 or block != 1024: self._reply(op, error=0x05); return
            self.flash[self.at:self.at + erase] = b"\xff" * min(erase, len(self.flash) - self.at)
            self.end, self.next, self.inflate = self.at + erase, 0, zlib.decompressobj()
            self.log.append(f"erase 0x{self.at:X}+0x{erase:X}")
            time.sleep(self.erase_pace * erase / (1 << 20))
            self._reply(op)
        elif op == 0x11:
            n, seq = struct.unpack("<II", data[:8]); block = data[16:]
            total = 0xEF
            for b in block: total ^= b
            if self.fail_at_block is not None and seq >= self.fail_at_block:
                self.fail_at_block = None; self.log.append("cable pulled"); self.unplug(); return
            self.arrived += 1
            if self.noisy_above and self.baud > self.noisy_above and self.arrived % self.noise_every == 0: self.damaged += 1; self._reply(op, error=0x07); return
            if n != len(block) or total != check or seq != self.next or self.inflate is None: self._reply(op, error=0x07); return
            if self.block_seconds: time.sleep(self.block_seconds)
            self.next += 1
            out = self.inflate.decompress(block)
            if self.at + len(out) > self.end: self._reply(op, error=0x06); return
            self.flash[self.at:self.at + len(out)] = out; self.at += len(out)
            self.sent += n
            if self.corrupt and self.next == self.blocks: self.flash[self.at - 1] ^= 1
            self._reply(op)
        elif op == 0x13:
            at, n = struct.unpack("<II", data[:8])
            self._reply(op, body=hashlib.md5(self.flash[at:at + n]).hexdigest().encode())
        else:
            self._reply(op, error=0xFF)


# ---- nRF52 ----------------------------------------------------------------------------------------------

def crc16(data):
    crc = 0xFFFF
    for b in data:
        crc = (crc >> 8 & 0xFF) | (crc << 8 & 0xFF00)
        crc ^= b
        crc ^= (crc & 0xFF) >> 4
        crc ^= crc << 12 & 0xFFFF
        crc ^= (crc & 0xFF) << 5 & 0xFFFF
    return crc & 0xFFFF


class NrfBoard:
    """An nRF52840 board with an Adafruit-style bootloader, as a RAK4631 is.

    Restarting makes a new USB device each time, as on real hardware. [ids] are the product ids for
    firmware, the bootloader with a drive, and the bootloader with a serial port only.
    """

    def __init__(self, bus, firmware=None, app_name="WisCore RAK4631 Board", boot_name="WisBlock RAK4631", maker="RAKwireless",
                 vid=0x239A, ids=(0x8029, 0x0029, 0x002A), app_start=0x26000, erase_seconds=4.0, restart_seconds=0.8, otafix=True, ignores_touch=False, serial="SIM0001"):
        self.serial = serial
        self.bus, self.app_name, self.boot_name, self.maker, self.vid, self.ids = bus, app_name, boot_name, maker, vid, ids
        self.firmware = firmware or MeshCoreNode(board="RAK 4631", name="Sim RAK")
        self.firmware.restart = lambda: self.restart("app")
        self.app_start, self.erase_seconds, self.restart_seconds = app_start, erase_seconds, restart_seconds
        self.otafix, self.ignores_touch = otafix, ignores_touch
        self.flash = bytearray(b"\x55" * 0x100000)
        self.app_valid, self.settings_present = True, True
        self.mode, self.device, self.pending = "app", None, None
        self.log, self.baud = [], 0
        self.lost_acks = 0
        self.reject = False                  # turn the next update down
        self.silent_app = False              # new firmware never turns USB on
        self.new_boot_name = None
        self.unplug_at_packet = None

    # -- the cable --
    def plug(self, mode=None):
        if mode: self.mode = mode
        self.slip, self.stage, self.image, self.packets = SlipReader(), "start", bytearray(), 0
        self.baud = 0
        if self.mode == "app":
            d = CdcSerial(self, self.vid, self.ids[0], self.maker, self.app_name, self.serial)
            self.firmware.start(self.say)
        elif self.mode == "drive":
            d = CdcSerial(self, self.vid, self.ids[1], self.maker, self.boot_name, self.serial, drive=True)
        else:
            d = CdcSerial(self, self.vid, self.ids[2], self.maker, self.boot_name, self.serial)
        self.bus.plug(d)
        self.log.append("on USB as " + self.mode)
        return self

    def attach(self, device): self.device = device
    def unplugged(self): self.log.append("off USB")

    def unplug(self):
        if self.pending: self.pending.cancel()
        self.device.unplug()

    def restart(self, mode, after=None):
        self.device.unplug()
        self.pending = later(self.restart_seconds if after is None else after, lambda: self.plug(mode))

    def double_tap(self):
        """Two quick presses of RESET."""
        self.log.append("double tap")
        if self.pending: self.pending.cancel()
        if self.device and self.device.sock: self.device.unplug()
        self.pending = later(0.8, lambda: self.plug("drive"))

    def say(self, data):
        if self.device: self.device.write(data)

    def speed(self, baud): self.baud = baud

    def lines(self, dtr, rts):
        if self.mode == "app" and self.baud == 1200 and not dtr and not self.ignores_touch:
            self.log.append("asked for the bootloader")
            self.restart("serial")

    def received(self, data):
        if self.mode == "app":
            self.firmware.heard(data)
            return
        for frame in self.slip.frames(data): self._packet(frame)

    # -- the bootloader's serial update --
    def _ack(self, seq):
        if self.lost_acks > 0: self.lost_acks -= 1; self.log.append("lost an acknowledgement"); return
        h0 = (seq + 1) % 8 << 3
        self.say(slip(bytes([h0, 0, 0, -h0 & 0xFF])))

    def _packet(self, frame):
        if len(frame) < 6 or sum(frame[:4]) & 0xFF: self.log.append("bad header"); return
        body, crc = frame[:-2], struct.unpack("<H", frame[-2:])[0]
        if crc16(body) != crc: self.log.append("bad checksum"); return
        seq, payload = frame[0] & 7, body[4:]
        if getattr(self, "last_seq", None) == seq and self.last_body == body: self._ack(seq); return    # sent again
        self.last_seq, self.last_body = seq, body
        kind = struct.unpack("<I", payload[:4])[0]
        if kind == 3:
            self.update, soft, boot, app = struct.unpack("<IIII", payload[4:20])
            self.size = boot if self.update == 2 else app
            self.log.append(f"update mode {self.update}, {self.size} bytes"); self.image.clear(); self.packets = 0
        elif kind == 1:
            self.init = payload[4:-2]
        elif kind == 4:
            self.packets += 1
            if self.unplug_at_packet == self.packets: self.unplug_at_packet = None; self.log.append("cable pulled"); self._ack(seq); self.device.unplug(); return
            self.image += payload[4:]
        elif kind == 5:
            self._ack(seq); later(0.05, self._finish); return
        self._ack(seq)

    def _finish(self):
        image, init = bytes(self.image), self.init
        good = len(image) == self.size and struct.unpack("<H", init[:2])[0] == 0x52 and crc16(image) == struct.unpack("<H", init[-2:])[0]
        if not good or self.reject:
            self.log.append("update refused"); self.reject = False
            return
        if self.update == 2:
            self.flash[0xF4000:0xF4000 + len(image)] = image
            self.app_valid = False; self.log.append("new bootloader installed")
            if self.new_boot_name: self.boot_name = self.new_boot_name
            self.device.unplug()
            if not self.otafix: self.pending = later(2, lambda: self.plug("drive"))
            return
        self.flash[self.app_start:self.app_start + len(image)] = image
        page = ERASE_PROGRAM.read_bytes()
        if image == page + page:
            self.log.append("erase program ran"); self.settings_present = self.app_valid = False
            self.flash[self.app_start:0xF4000] = b"\xff" * (0xF4000 - self.app_start)
            self.restart("serial", self.erase_seconds)
            return
        self.app_valid = True; self.log.append("new firmware installed")
        if self.silent_app: self.device.unplug(); return
        self.restart("app", 1.5)


class PicoBootRom(CdcSerial):
    """What a Pico's boot ROM shows: a drive, and Raspberry Pi's own interface."""
    device_class = (0, 0, 0)

    def interfaces(self):
        return _interface(0, 2, 8, 6, 0x50) + _endpoint(0x81, 2) + _endpoint(0x02, 2) + _interface(1, 2, 0xFF) + _endpoint(0x03, 2) + _endpoint(0x84, 2), 2


class PicoBoard:
    """A Raspberry Pi Pico with firmware built on the arduino-pico core, which restarts into the boot ROM on a 1200-baud request (its SerialUSB.cpp)."""

    def __init__(self, bus):
        self.bus, self.log, self.device, self.baud = bus, [], None, 0

    def plug(self, mode="app"):
        self.mode, self.baud = mode, 0
        self.bus.plug(CdcSerial(self, 0x2E8A, 0x000A, "Raspberry Pi", "Pico", "SIMPICO") if mode == "app" else PicoBootRom(self, 0x2E8A, 0x0003, "Raspberry Pi", "RP2 Boot", "SIMPICO"))
        self.log.append("on USB as " + mode)
        return self

    def attach(self, device): self.device = device
    def unplugged(self): self.log.append("off USB")
    def unplug(self): self.device.unplug()
    def received(self, data): pass

    def speed(self, baud): self.baud = baud; self._maybe_restart(self.device.dtr)
    def lines(self, dtr, rts): self._maybe_restart(dtr)

    def _maybe_restart(self, dtr):
        if self.mode == "app" and self.baud == 1200 and not dtr:
            self.log.append("asked for the bootloader"); self.device.unplug(); later(0.8, lambda: self.plug("boot"))
