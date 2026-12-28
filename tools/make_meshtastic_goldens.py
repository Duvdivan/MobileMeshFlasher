"""Regenerates the reference files the Meshtastic tests compare against.

Every message is built by Meshtastic's own Python library (pip install meshtastic), from its compiled copy
of the project's protocol definition, not by this project's code:

  meshtastic_want_config.bin   the frame the library sends to ask a node for its configuration
  meshtastic_disconnect.bin    the frame that tells a node the client has gone
  meshtastic_reply_new.bin     what a current node sends back: start-up log text, then its own details
                               (the build name among them), its settings, and "complete"
  meshtastic_reply_old.bin     the same from firmware too old to send a build name or metadata, and which
                               lists another node after itself
  meshtastic_reply_settings.bin  a node's settings in full, with fields in them that the app does not know
  meshtastic_set_reporting.bin   the admin messages that set such a node up to report to a server and be on the map
  meshtastic_connection.bin      a node's answer about its own connection, among other traffic
  meshtastic_hw_models.txt     every hardware model's name and number, as the library's protocol copy has them

Run with a Python that has the library installed:  python tools/make_meshtastic_goldens.py
"""
import os
from meshtastic.protobuf import admin_pb2, channel_pb2, config_pb2, connection_status_pb2, mesh_pb2, module_config_pb2, portnums_pb2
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

# A node's settings, and what it takes to have it report. Everything set here that the app has no name for (the time
# server, the fixed address, how exact the place on the map is, a channel's own settings) has to come through a change.
ME = 0xA1B2C3D4
network = config_pb2.Config.NetworkConfig(wifi_enabled=False, wifi_ssid="Old net", wifi_psk="old secret", ntp_server="ntp.example.org", address_mode=1, rsyslog_server="log.example.org",
                                          ipv4_config=config_pb2.Config.NetworkConfig.IpV4Config(ip=0x1701A8C0, gateway=0x0101A8C0, subnet=0x00FFFFFF, dns=0x0101A8C0))
mqtt = module_config_pb2.ModuleConfig.MQTTConfig(enabled=False, address="mqtt.meshtastic.org", username="meshdev", password="large4cats", encryption_enabled=True, root="msh/US",
                                                 map_report_settings=module_config_pb2.ModuleConfig.MapReportSettings(publish_interval_secs=7200, position_precision=13))
channels = [channel_pb2.Channel(index=0, role=1, settings=channel_pb2.ChannelSettings(psk=b"\x01", module_settings=channel_pb2.ModuleSettings(position_precision=13))),
            channel_pb2.Channel(index=1, role=2, settings=channel_pb2.ChannelSettings(psk=bytes(range(32)), name="hills", id=77, downlink_enabled=True)),
            channel_pb2.Channel(index=2, role=0)]
settings = log
settings += from_radio(my_info=mesh_pb2.MyNodeInfo(my_node_num=ME, pio_env="heltec-v3"))
settings += from_radio(node_info=node(ME, "Test Node One", HELTEC_V3))
settings += from_radio(metadata=mesh_pb2.DeviceMetadata(firmware_version="2.7.26.abc1234", hasWifi=True, hasBluetooth=True, hw_model=HELTEC_V3))
for c in channels: settings += from_radio(channel=c)
settings += from_radio(config=config_pb2.Config(lora=config_pb2.Config.LoRaConfig(use_preset=True, region=1, hop_limit=3, tx_enabled=True)))
settings += from_radio(config=config_pb2.Config(network=network))
settings += from_radio(config=config_pb2.Config(security=config_pb2.Config.SecurityConfig(serial_enabled=True)))
settings += from_radio(moduleConfig=module_config_pb2.ModuleConfig(mqtt=mqtt))
settings += from_radio(moduleConfig=module_config_pb2.ModuleConfig(telemetry=module_config_pb2.ModuleConfig.TelemetryConfig(device_update_interval=900)))
settings += from_radio(config_complete_id=NONCE)
save("meshtastic_reply_settings.bin", settings)

network.wifi_enabled, network.wifi_ssid, network.wifi_psk = True, "Barn", "correct horse"
mqtt.enabled, mqtt.address, mqtt.username, mqtt.password, mqtt.root, mqtt.map_reporting_enabled = True, "mqtt.example.org", "hill", "s3cret", "msh/US/CO", True
mqtt.map_report_settings.should_report_location = True
channels[0].settings.uplink_enabled = True
admin = [admin_pb2.AdminMessage(begin_edit_settings=True), admin_pb2.AdminMessage(set_config=config_pb2.Config(network=network)),
         admin_pb2.AdminMessage(set_module_config=module_config_pb2.ModuleConfig(mqtt=mqtt)), admin_pb2.AdminMessage(set_channel=channels[0]), admin_pb2.AdminMessage(commit_edit_settings=True)]
save("meshtastic_set_reporting.bin", b"".join(frame(mesh_pb2.ToRadio(packet=mesh_pb2.MeshPacket(to=ME, id=1001 + i, want_ack=True,
     decoded=mesh_pb2.Data(portnum=portnums_pb2.PortNum.ADMIN_APP, payload=a.SerializeToString())))) for i, a in enumerate(admin)))

said = connection_status_pb2.DeviceConnectionStatus(wifi=connection_status_pb2.WifiConnectionStatus(ssid="Barn", rssi=-61,
       status=connection_status_pb2.NetworkConnectionStatus(ip_address=0x1701A8C0, is_connected=True, is_mqtt_connected=True)))
answer = mesh_pb2.MeshPacket(to=ME, id=5, decoded=mesh_pb2.Data(portnum=portnums_pb2.PortNum.ADMIN_APP, request_id=1001, payload=admin_pb2.AdminMessage(get_device_connection_status_response=said, session_passkey=b"12345678").SerializeToString()))
setattr(answer, "from", ME)
chat = mesh_pb2.MeshPacket(to=0xFFFFFFFF, id=4, decoded=mesh_pb2.Data(portnum=portnums_pb2.PortNum.TEXT_MESSAGE_APP, payload=b"hello"))
save("meshtastic_connection.bin", from_radio(queueStatus=mesh_pb2.QueueStatus(free=15, maxlen=16, mesh_packet_id=1001)) + from_radio(packet=chat) + from_radio(packet=answer))

# The hardware model numbers as the protocol defines them, to check the device list's numbers against.
models = "".join(f"{name}={number}\n" for name, number in sorted(mesh_pb2.HardwareModel.items(), key=lambda kv: kv[1]))
save("meshtastic_hw_models.txt", models.encode())
