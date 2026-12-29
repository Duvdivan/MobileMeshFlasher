"""A virtual USB cable: devices written in Python, plugged into an Android emulator over USB/IP.

The emulator side is agent.c, which hands each connection made here to the emulator's kernel. From then on
the kernel sends USB requests over the connection (USB/IP protocol, Documentation/usb/usbip_protocol.rst in
the Linux source) and this answers them. Closing the connection unplugs the device.
"""
import collections
import queue
import socket
import struct
import threading
import time
import traceback

CMD_SUBMIT, CMD_UNLINK, RET_SUBMIT, RET_UNLINK = 1, 2, 3, 4
EPIPE, ECONNRESET = -32, -104
FULL_SPEED = 2


def string_descriptor(text):
    raw = text.encode("utf-16-le")
    return bytes([len(raw) + 2, 3]) + raw


class UsbDevice:
    """One USB device. Subclasses describe interfaces and answer class or vendor requests."""

    vid = pid = 0
    manufacturer = product = serial = ""
    device_class = (0, 0, 0)

    def __init__(self):
        self.lock = threading.RLock()
        self.sock = None
        self.waiting = collections.defaultdict(collections.deque)      # endpoint -> IN requests not yet answered
        self.ready = collections.defaultdict(bytearray)                 # endpoint -> data for the host
        self.seen = threading.Event()
        # What the board does with what it is sent happens on a thread of its own, in order. A chip busy
        # erasing must not stop the cable from answering, any more than a real one does.
        self.held = []                       # packets it has not accepted yet
        self.todo = queue.Queue()
        threading.Thread(target=self._work, daemon=True).start()

    def _work(self):
        while True:
            job = self.todo.get()
            try:
                job()
            except Exception:
                traceback.print_exc()

    # -- what subclasses provide ----------------------------------------------------------------------
    def interfaces(self):
        """The configuration's descriptors after the 9-byte header, and how many interfaces they describe."""
        raise NotImplementedError

    def request(self, kind, code, value, index, length, data):
        """A class or vendor request. Returns the reply bytes (b"" for none), or None to refuse it."""
        return None

    def received(self, endpoint, data):
        """Data the host sent to a bulk OUT endpoint."""

    def unplugged(self):
        """The connection has gone."""

    def takes_in(self, endpoint):
        """Whether it accepts a packet on this bulk OUT endpoint now. One it does not is kept waiting, as real hardware does."""
        return True

    # -- plumbing -------------------------------------------------------------------------------------
    def send(self, endpoint, data):
        """Queues data for the host to read from a bulk IN endpoint."""
        with self.lock:
            self.ready[endpoint] += data
            self._deliver(endpoint)

    def take_in_held(self):
        """Accepts what was kept waiting, now that it can."""
        with self.lock: held, self.held = self.held, []
        for seq, endpoint, data in held:
            self._answer(seq, 0, b"", len(data)); self.todo.put(lambda endpoint=endpoint, data=data: self.received(endpoint, data))

    def discard(self, endpoint):
        with self.lock:
            self.ready[endpoint].clear()

    def _deliver(self, endpoint):
        while self.waiting[endpoint] and self.ready[endpoint]:
            seq, limit = self.waiting[endpoint].popleft()
            chunk = bytes(self.ready[endpoint][:limit])
            del self.ready[endpoint][:limit]
            self._answer(seq, 0, chunk, len(chunk))

    def _answer(self, seq, status, data=b"", actual=0):
        head = struct.pack(">IIIII", RET_SUBMIT, seq, 0, 0, 0) + struct.pack(">iiiii8x", status, actual, 0, 0, 0)
        with self.lock:
            try:
                if self.sock:
                    self.sock.sendall(head + data)
            except OSError:
                pass

    def _descriptor(self, kind, index, length):
        if kind == 1:
            return struct.pack("<BBHBBBBHHHBBBB", 18, 1, 0x0200, *self.device_class, 64, self.vid, self.pid, 0x0100, 1, 2, 3, 1)
        if kind == 2:
            body, count = self.interfaces()
            return struct.pack("<BBHBBBBB", 9, 2, 9 + len(body), count, 1, 0, 0x80, 250) + body
        if kind == 3:
            if index == 0:
                return bytes([4, 3, 0x09, 0x04])
            text = {1: self.manufacturer, 2: self.product, 3: self.serial}.get(index, "")
            return string_descriptor(text) if text else None
        return None

    def _control(self, setup, data):
        kind, code, value, index, length = struct.unpack("<BBHHH", setup)
        if kind & 0x60 == 0:                                                      # a standard request
            if code == 6:
                got = self._descriptor(value >> 8, value & 0xFF, length)
                return None if got is None else got[:length]
            if code == 0:
                return b"\0\0"
            if code == 8:
                return b"\1"
            if code in (1, 3, 5, 9, 11):
                return b""
            if code == 10:
                return b"\0"
            return None
        return self.request(kind, code, value, index, length, data)

    def _serve(self):
        sock = self.sock
        def exactly(n):
            out = bytearray()
            while len(out) < n:
                got = sock.recv(n - len(out))
                if not got:
                    raise ConnectionError
                out += got
            return bytes(out)
        try:
            while True:
                head = exactly(48)
                command, seq, _dev, direction, endpoint = struct.unpack(">IIIII", head[:20])
                if command == CMD_UNLINK:
                    victim = struct.unpack(">I", head[20:24])[0]
                    with self.lock:
                        found = any(h[0] == victim for h in self.held)
                        self.held = [h for h in self.held if h[0] != victim]
                        for pending in self.waiting.values():
                            for item in list(pending):
                                if item[0] == victim:
                                    pending.remove(item); found = True
                        sock.sendall(struct.pack(">IIIII", RET_UNLINK, seq, 0, 0, 0) + struct.pack(">i24x", ECONNRESET if found else 0))
                    continue
                _flags, length = struct.unpack(">Ii", head[20:28])
                setup = head[40:48]
                data = exactly(length) if direction == 0 and length > 0 else b""
                self.seen.set()
                if endpoint == 0:
                    reply = self._control(setup, data)
                    if reply is None:
                        self._answer(seq, EPIPE)
                    elif direction == 1:
                        self._answer(seq, 0, reply, len(reply))
                    else:
                        self._answer(seq, 0, b"", len(data))
                elif direction == 0 and (self.held or not self.takes_in(endpoint)):
                    with self.lock: self.held.append((seq, endpoint, data))
                elif direction == 0:
                    # answered first, as a real device acknowledges a packet before acting on it
                    self._answer(seq, 0, b"", len(data))
                    self.todo.put(lambda endpoint=endpoint, data=data: self.received(endpoint, data))
                else:
                    with self.lock:
                        self.waiting[endpoint].append((seq, length))
                        self._deliver(endpoint)
        except (ConnectionError, OSError):
            pass
        finally:
            with self.lock:
                self.sock = None
                self.waiting.clear(); self.ready.clear(); self.held = []
            try:
                sock.close()
            except OSError:
                pass
            self.unplugged()

    def unplug(self):
        with self.lock:
            sock = self.sock
        if sock:
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass


class Bus:
    """Waits for the emulator's agent and plugs devices in."""

    def __init__(self, port=3240, log=print):
        self.log = log
        self.listener = socket.socket()
        self.listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.listener.bind(("127.0.0.1", port))
        self.listener.listen(4)
        self.spare = queue.Queue()
        self.next_port = 0
        self.plugged = []
        self.on_plug = lambda: None
        threading.Thread(target=self._accept, daemon=True).start()

    def _accept(self):
        while True:
            try:
                conn, _ = self.listener.accept()
            except OSError:
                return
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            self.spare.put(conn)

    def plug(self, device, timeout=20):
        """Plugs in [device] and returns once the emulator has started talking to it."""
        end = time.time() + timeout
        while True:
            conn = self.spare.get(timeout=max(0.1, end - time.time()))
            port, self.next_port = self.next_port, (self.next_port + 1) % 8
            device.seen.clear()
            device.sock = conn
            try:
                conn.sendall(struct.pack(">II", port, FULL_SPEED))
            except OSError:
                continue                                      # a connection left from an earlier agent
            threading.Thread(target=device._serve, daemon=True).start()
            if device.seen.wait(3):
                self.plugged = [d for d in self.plugged if d.sock] + [device]
                self.on_plug()
                self.log(f"plugged in {device.vid:04X}:{device.pid:04X} \"{device.product}\"")
                return device
            device.unplug()


# ---- serial ports --------------------------------------------------------------------------------------

def _interface(number, endpoints, cls, sub=0, proto=0):
    return struct.pack("<BBBBBBBBB", 9, 4, number, 0, endpoints, cls, sub, proto, 0)


def _endpoint(address, kind, size=64, interval=0):
    return struct.pack("<BBBBHB", 7, 5, address, kind, size, interval)


class SerialDevice(UsbDevice):
    """A device with one serial port. [port] is told what the host does with it."""

    def __init__(self, port):
        super().__init__()
        self.port = port
        self.dtr = self.rts = False
        self.baud = 9600
        port.attach(self)

    def write(self, data):
        self.send(self.data_in, data)

    def lines(self, dtr, rts):
        if (dtr, rts) != (self.dtr, self.rts):
            self.dtr, self.rts = dtr, rts
            self.todo.put(lambda: self.port.lines(dtr, rts))

    def speed(self, baud):
        self.baud = baud
        self.todo.put(lambda: self.port.speed(baud))

    def takes_in(self, endpoint):
        return endpoint != self.data_out or not getattr(self.port, "deaf", False)

    def received(self, endpoint, data):
        if endpoint == self.data_out:
            self.port.received(data)

    def unplugged(self):
        self.port.unplugged()


class CdcSerial(SerialDevice):
    """A USB CDC-ACM port, as chips with their own USB present; [drive] adds a mass-storage interface."""

    device_class = (0xEF, 2, 1)
    data_out, data_in = 1, 1

    def __init__(self, port, vid, pid, manufacturer, product, serial="SIM0001", drive=False, jtag=False):
        self.vid, self.pid, self.manufacturer, self.product, self.serial = vid, pid, manufacturer, product, serial
        self.drive, self.jtag = drive, jtag
        super().__init__(port)

    def interfaces(self):
        body = bytes([8, 0x0B, 0, 2, 2, 2, 0, 0])                                 # the two CDC interfaces belong together
        body += _interface(0, 1, 2, 2, 1) + bytes([5, 0x24, 0, 0x20, 1, 5, 0x24, 1, 0, 1, 4, 0x24, 2, 2, 5, 0x24, 6, 0, 1])
        body += _endpoint(0x82, 3, 64, 16)
        body += _interface(1, 2, 0x0A) + _endpoint(0x01, 2) + _endpoint(0x81, 2)
        count = 2
        if self.jtag:
            body += _interface(2, 2, 0xFF, 0xFF, 1) + _endpoint(0x02, 2) + _endpoint(0x83, 2); count = 3
        if self.drive:
            body += _interface(2, 2, 8, 6, 0x50) + _endpoint(0x03, 2) + _endpoint(0x83, 2); count = 3
        return body, count

    def request(self, kind, code, value, index, length, data):
        if kind == 0x21 and code == 0x20:                                         # SET_LINE_CODING
            self.speed(struct.unpack("<I", data[:4])[0]); return b""
        if kind == 0x21 and code == 0x22:                                         # SET_CONTROL_LINE_STATE
            self.lines(bool(value & 1), bool(value & 2)); return b""
        if kind == 0xA1 and code == 0x21:
            return struct.pack("<IBBB", self.baud, 0, 0, 8)
        if kind == 0xA1 and code == 0xFE:                                         # mass storage: highest unit number
            return b"\0"
        return None


class Cp210xSerial(SerialDevice):
    """A Silicon Labs CP210x bridge, as on a Heltec V3. Requests are those the CP210x data sheet lists."""

    vid, pid = 0x10C4, 0xEA60
    manufacturer, product, serial = "Silicon Labs", "CP2102 USB to UART Bridge Controller", "0001"
    data_out, data_in = 1, 2

    def interfaces(self):
        return _interface(0, 2, 0xFF) + _endpoint(0x82, 2) + _endpoint(0x01, 2), 1

    def request(self, kind, code, value, index, length, data):
        if kind == 0x41 and code == 0x1E:
            self.speed(struct.unpack("<I", data[:4])[0]); return b""
        if kind == 0x41 and code == 0x07:                                         # SET_MHS: a mask in the high byte
            dtr = bool(value & 1) if value & 0x100 else self.dtr
            rts = bool(value & 2) if value & 0x200 else self.rts
            self.lines(dtr, rts); return b""
        if kind == 0x41:
            return b""
        if kind == 0xC1:
            return bytes(length)
        return None


class Ch340Serial(SerialDevice):
    """A WCH CH340 bridge, as on many LilyGo boards."""

    vid, pid = 0x1A86, 0x7523
    manufacturer, product, serial = "", "USB Serial", ""
    data_out, data_in = 2, 2
    device_class = (0xFF, 0, 0)

    def interfaces(self):
        return _interface(0, 3, 0xFF, 1, 2) + _endpoint(0x82, 2, 32) + _endpoint(0x02, 2, 32) + _endpoint(0x81, 3, 8, 1), 1

    def request(self, kind, code, value, index, length, data):
        if kind == 0x40 and code == 0xA4:                                         # modem lines, active low
            self.lines(not value & 0x20, not value & 0x40); return b""
        if kind == 0x40 and code == 0x9A and value == 0x1312:
            factor, divisor = index & 0xFF00, index & 0x7F
            self.speed(921600 if (factor, divisor) == (0xF300, 7) else round(1532620800 / (0x10000 - factor) / (8 ** (3 - divisor))))
            return b""
        if kind == 0x40:
            return b""
        if kind == 0xC0:
            return {0x5F: b"\x30\x00", 0x95: b"\xFF\xEE" if value == 0x0706 else b"\xC3\x00"}.get(code, bytes(length))[:length]
        return None
