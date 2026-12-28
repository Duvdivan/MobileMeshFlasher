package org.mobilemeshflasher.core

/** Somewhere firmware for these boards is published. These open in the browser; what the app can fetch by itself is in [FirmwareFeed]. */
class FirmwareSource(val family: FirmwareFamily, val name: String, val about: String, val url: String)

/**
 * Where to get firmware. Those named after a project are its own; the rest are community projects that
 * people asked to have listed. Each address was checked to exist, and files from each were checked to be
 * in a form this app takes, when it was added. Listing one here is not an endorsement of what it does.
 */
object FirmwareSources {
    val all: List<FirmwareSource> = listOf(
        FirmwareSource(
            FirmwareFamily.MESHCORE, "MeshCore",
            "Official firmware. Pick your board and role on MeshCore's flasher page, then use its Download button instead of flashing there.",
            "https://flasher.meshcore.io",
        ),
        FirmwareSource(
            FirmwareFamily.MESHCORE, "MeshCore releases on GitHub",
            "Every MeshCore release, as separate files for each board and role.",
            "https://github.com/meshcore-dev/MeshCore/releases",
        ),
        FirmwareSource(
            FirmwareFamily.MESHTASTIC, "Meshtastic",
            "Official firmware. Download the release zip for your board's chip (esp32, esp32s3, nrf52840, rp2040 and so on) and choose that zip here: the app finds your board's files in it.",
            "https://github.com/meshtastic/firmware/releases",
        ),
        FirmwareSource(
            FirmwareFamily.MESHCORE, "MeshCore observers",
            "Community repeaters and room servers that also report what they hear to MQTT brokers, over Wi-Fi. Pick your board and role, then download its file.",
            "https://observer.gessaman.com",
        ),
        FirmwareSource(
            FirmwareFamily.MESHCORE, "EasySkyMesh",
            "Community low-power builds of MeshCore.",
            "https://easyskymesh.com",
        ),
        FirmwareSource(
            FirmwareFamily.MESHCORE, "ZephCore",
            "Community port of MeshCore to Zephyr. Settings do not carry over to or from stock MeshCore.",
            "https://github.com/liquidraver/ZephCore/releases",
        ),
        FirmwareSource(
            FirmwareFamily.BOOTLOADER, "OTAFIX bootloaders",
            "Bootloader updates for nRF52 boards: the update-…_nosd.uf2 file for your board.",
            "https://github.com/oltaco/Adafruit_nRF52_Bootloader_OTAFIX/releases",
        ),
    )
}
