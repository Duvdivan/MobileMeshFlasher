"""Regenerates the reference files the Meshtastic tests compare against.

Every message is built by Meshtastic's own Python library (pip install meshtastic), from its compiled copy
of the project's protocol definition, not by this project's code:

  meshtastic_want_config.bin   the frame the library sends to ask a node for its configuration
  meshtastic_disconnect.bin    the frame that tells a node the client has gone
  meshtastic_reply_new.bin     what a current node sends back: start-up log text, then its own details
                               (the build name among them), its settings, and "complete"
  meshtastic_reply_old.bin     the same from firmware too old to send a build name or metadata, and which
                               lists another node after itself
  meshtastic_hw_models.txt     every hardware model's name and number, as the library's protocol copy has them

Run with a Python that has the library installed:  python tools/make_meshtastic_goldens.py
"""
import os
from meshtastic.protobuf import mesh_pb2, channel_pb2
from meshtastic.stream_interface import START1, START2

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "core", "src", "test", "resources", "golden")
NONCE = 69420          # SPECIAL_NONCE_ONLY_CONFIG in the firmware's PhoneAPI.h


def frame(message):
    data = message.SerializeToString()
    return bytes([START1, START2, (len(data) >> 8) & 0xFF, len(data) & 0xFF]) + data


def save(name, data):
    open(os.path.join(OUT, name), "wb").write(data)
    print(f"{name}: {len(data)} bytes")


def from_radio(**fields):
    m = mesh_pb2.FromRadio()
    for key, value in fields.items():
        if isinstance(value, (int, bool)): setattr(m, key, value)
        else: getattr(m, key).CopyFrom(value)
    return frame(m)


def node(num, name, model):
    return mesh_pb2.NodeInfo(num=num, user=mesh_pb2.User(id=f"!{num:08x}", long_name=name, short_name=name[:4], hw_model=model))


save("meshtastic_want_config.bin", frame(mesh_pb2.ToRadio(want_config_id=NONCE)))
save("meshtastic_disconnect.bin", frame(mesh_pb2.ToRadio(disconnect=True)))

# Log text as a node prints it before a client speaks, with the two frame-marker bytes inside it: once as
# a pair followed by an impossible length, once split up. A reader must not take either for a frame.
log = (b"\x1b[0mINFO  | 00:00:03 3 [Main] Booting...\r\n" + bytes([START1]) + b" stray " + bytes([START1, START2, 0xFF, 0xFF]) +
       b"DEBUG | 00:00:04 4 [Router] idle\r\n")

HELTEC_V3 = mesh_pb2.HardwareModel.Value("HELTEC_V3")
TBEAM = mesh_pb2.HardwareModel.Value("TBEAM")
RAK4631 = mesh_pb2.HardwareModel.Value("RAK4631")

new = log
new += from_radio(my_info=mesh_pb2.MyNodeInfo(my_node_num=0xA1B2C3D4, reboot_count=7, min_app_version=30200, pio_env="heltec-v3", nodedb_count=3))
new += from_radio(node_info=node(0xA1B2C3D4, "Test Node One", HELTEC_V3))
new += from_radio(metadata=mesh_pb2.DeviceMetadata(firmware_version="2.7.26.abc1234", device_state_version=24, hasWifi=True, hasBluetooth=True, hw_model=HELTEC_V3, hasPKC=True))
new += from_radio(channel=channel_pb2.Channel(index=0, role=channel_pb2.Channel.Role.PRIMARY))
new += from_radio(config_complete_id=NONCE)
save("meshtastic_reply_new.bin", new)

old = log
old += from_radio(my_info=mesh_pb2.MyNodeInfo(my_node_num=0x0BADCAFE, reboot_count=2))
old += from_radio(node_info=node(0x0BADCAFE, "Old Beam", TBEAM))
old += from_radio(node_info=node(0x12345678, "Somebody Else", RAK4631))
old += from_radio(config_complete_id=NONCE)
save("meshtastic_reply_old.bin", old)

# The hardware model numbers as the protocol defines them, to check the device list's numbers against.
models = "".join(f"{name}={number}\n" for name, number in sorted(mesh_pb2.HardwareModel.items(), key=lambda kv: kv[1]))
save("meshtastic_hw_models.txt", models.encode())
