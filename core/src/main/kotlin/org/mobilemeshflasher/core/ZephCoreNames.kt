package org.mobilemeshflasher.core

/**
 * ZephCore's words for boards, where they are not MeshCore's or Meshtastic's too: by the name that the zephcore.yml of each
 * board gives it, as of 1.19.1.
 */
internal val zephCoreBuilds = mapOf(
    "gat562_30s" to "gat-iot-gat562-30s",
    "heltec_wifi_lora32_v3" to "heltec-v3",
    "heltec_wifi_lora32_v4" to "heltec-v4",
    "heltec_wifi_lora32_v43" to "heltec-v4",
    "heltec_wifi_lora32_v4_r8" to "heltec-v4-r8",
    "heltec_wireless_tracker_v2" to "heltec-wireless-tracker-v2",
    "ikoka_nano_30dbm" to "ikoka-nano",
    "lilygo_t3s3" to "lilygo-t3-s3-sx126x",
    "lilygo_techo" to "lilygo-t-echo",
    "lilygo_timpulse_plus" to "meshtastic-t-impulse-plus",
    "lilygo_tlora_c6" to "meshtastic-tlora-c6",
    "meshnology_w12" to "meshtastic-meshnology-w12",
    "meshtracker_x1" to "seeed-studio-sensecap-meshtracker-x1",
    "muziworks_r1neo" to "muzi-works-r1-neo",
    "promicro_sx1262" to "promicro-nrf52-faketec",
    "rak3401_1watt" to "rak-wismesh-1w-booster-3401-13302",
    "t1000_e" to "seeed-studio-sensecap-t1000-e",
    "ttgo_tbeam" to "lilygo-t-beam-sx1262",
    "wio_tracker_l1" to "seeed-studio-wio-tracker-l1-pro",
    "xiao_esp32c3" to "seeed-studio-xiao-c3",
    "xiao_esp32s3" to "seeed-studio-xiao-s3-wio",
    "xiao_nrf52840" to "seeed-studio-xiao-nrf52-wio",
)

/**
 * The builds that need telling apart by name. Heltec changed the V4's transmit amplifier with the V4.3: MeshCore's one build finds
 * out which it is on, but ZephCore has a build for each, and the wrong one does not work the amplifier.
 */
internal val zephCoreVariants = mapOf(
    "heltec_wifi_lora32_v4" to ("Heltec V4, before V4.3" to "not for a V4.3"),
    "heltec_wifi_lora32_v43" to ("Heltec V4.3" to "only for a V4.3: the version is printed on the board"),
)
