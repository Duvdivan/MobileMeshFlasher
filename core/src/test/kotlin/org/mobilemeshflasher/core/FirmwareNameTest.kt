package org.mobilemeshflasher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** File names as the projects publish them (MeshCore 1.19.0, Meshtastic 2.7.26, and community builds). */
class FirmwareNameTest {
    private fun check(file: String, project: String?, board: String?, role: FirmwareRole?, version: String?) {
        val n = FirmwareName.parse(file)
        assertEquals(project, n.project, file); assertEquals(board, n.board?.id, file); assertEquals(role, n.role, file); assertEquals(version, n.version, file)
    }

    @Test fun `MeshCore names say the board, the role and the version`() {
        check("Heltec_v3_repeater-v1.19.0-a292187-merged.bin", "MeshCore", "heltec-v3", FirmwareRole.REPEATER, "1.19.0")
        check("heltec_v4_companion_radio_ble-v1.19.0-a292187.bin", "MeshCore", "heltec-v4", FirmwareRole.COMPANION_BLUETOOTH, "1.19.0")
        check("RAK_4631_room_server-v1.19.0-a292187.zip", "MeshCore", "rak-wisblock-wismesh-rak-4631", FirmwareRole.ROOM_SERVER, "1.19.0")
        check("RAK_4631_companion_radio_usb-v1.19.0-a292187.uf2", "MeshCore", "rak-wisblock-wismesh-rak-4631", FirmwareRole.COMPANION_USB, "1.19.0")
        check("Station_G2_logging_repeater-v1.19.0-a292187.bin", "MeshCore", "uniteng-station-g2", FirmwareRole.REPEATER, "1.19.0")
        check("RAK_3112_kiss_modem-1.17.1-45c0c323-merged.bin", "MeshCore", "rak-wisblock-3112", FirmwareRole.KISS_MODEM, "1.17.1")
        check("Tbeam_SX1262_repeater-v1.19.0-a292187-merged.bin", "MeshCore", "lilygo-t-beam-sx1262", FirmwareRole.REPEATER, "1.19.0")
    }

    @Test fun `a longer board name is not taken for the shorter one it starts with`() {
        check("heltec_v4_r8_repeater-v1.19.0-a292187.bin", "MeshCore", "heltec-v4-r8", FirmwareRole.REPEATER, "1.19.0")
        check("heltec_v4_tft_repeater-v1.19.0-a292187.bin", "MeshCore", "heltec-v4-expansion-kit-touch", FirmwareRole.REPEATER, "1.19.0")
        // a build this app has no board for keeps its own word, and names none
        val kit = FirmwareName.parse("heltec_v4_expansionkit_repeater-v1.19.0-a292187-merged.bin")
        assertNull(kit.board); assertEquals("heltec_v4_expansionkit", kit.boardWords); assertEquals(FirmwareRole.REPEATER, kit.role)
    }

    @Test fun `Meshtastic names say the board and the version`() {
        check("firmware-heltec-v3-2.7.26.54e0d8d.factory.bin", "Meshtastic", "heltec-v3", null, "2.7.26")
        check("firmware-rak4631-2.8.3.65961e2-ota.zip", "Meshtastic", "rak-wisblock-wismesh-rak-4631", null, "2.8.3")
        check("firmware-t-deck-tft-2.7.26.54e0d8d.uf2", "Meshtastic", null, null, "2.7.26")
        assertEquals("t-deck-tft", FirmwareName.parse("firmware-t-deck-tft-2.7.26.54e0d8d.uf2").boardWords)
        for (t in generatedMeshtasticTargets.filter { it.boardId != null }) {
            assertEquals(t.boardId, FirmwareName.parse("firmware-${t.target}-2.7.26.54e0d8d.factory.bin").board?.id, t.target)
        }
    }

    @Test fun `a second download and a folder in front do not hide the name`() {
        check("Heltec_v3_repeater-v1.19.0-a292187-merged (1).bin", "MeshCore", "heltec-v3", FirmwareRole.REPEATER, "1.19.0")
        check("Download/Heltec_v3_repeater-v1.19.0-a292187-merged(2).bin", "MeshCore", "heltec-v3", FirmwareRole.REPEATER, "1.19.0")
    }

    @Test fun `community builds that follow the pattern are read, others say nothing`() {
        check("rak4631-repeater-e6da09f.uf2", "MeshCore", "rak-wisblock-wismesh-rak-4631", FirmwareRole.REPEATER, null)      // ZephCore
        for (v4 in listOf("v4", "v43")) check("heltec_wifi_lora32_$v4-esp32s3-procpu-repeater-e6da09f-merged.bin", "MeshCore", "heltec-v4", FirmwareRole.REPEATER, null)
        check("xiao_esp32c3-companion-e6da09f-merged.bin", "MeshCore", "seeed-studio-xiao-c3", FirmwareRole.COMPANION, null)
        check("firmware.bin", null, null, null, null)
        check("update-wiscore_rak4631_board_bootloader-0.9.2-OTAFIX2.3-BP1.4_nosd.uf2", null, null, null, "0.9.2")
        assertNull(FirmwareName.parse("my build.uf2").boardWords)
    }

    @Test fun `an observer is known for one, and for the repeater or room server it also is`() {
        check("Heltec_v3_repeater_observer_mqtt-v1.19.0.3-70078b0-merged.bin", "MeshCore", "heltec-v3", FirmwareRole.REPEATER, "1.19.0.3")
        check("Station_G2_room_server_observer_mqtt-v1.19.0.18-dev-28a57bb.bin", "MeshCore", "uniteng-station-g2", FirmwareRole.ROOM_SERVER, "1.19.0.18")
        assertEquals(listOf(true, true, false), listOf("Heltec_v3_repeater_observer_mqtt-v1.19.0.3-70078b0.bin", "Heltec_v3_companion_observer_mqtt-v1.19.0.18-dev-28a57bb.bin",
            "Heltec_v3_repeater-v1.19.0-a292187.bin").map { FirmwareName.parse(it).isObserver })
    }

    @Test fun `only repeaters, room servers and sensors have a command line to set up`() {
        assertEquals(setOf(FirmwareRole.REPEATER, FirmwareRole.ROOM_SERVER, FirmwareRole.SENSOR), FirmwareRole.entries.filter { it.hasCommandLine }.toSet())
    }

    @Test fun `every published opening leads to a board that exists`() {
        assertTrue(generatedMeshCoreBuilds.size > 50)
        for ((word, id) in generatedMeshCoreBuilds) assertEquals(id, FirmwareName.parse("${word}_repeater-v1.0.0-abcdef0.bin").board?.id, word)
    }
}
