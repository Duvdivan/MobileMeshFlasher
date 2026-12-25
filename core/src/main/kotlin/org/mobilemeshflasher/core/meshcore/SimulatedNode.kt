package org.mobilemeshflasher.core.meshcore

import org.mobilemeshflasher.core.SerialLink

/**
 * A pretend MeshCore repeater on the other end of a serial link, for tests and for trying the settings
 * screen without hardware. It follows examples/simple_repeater/main.cpp: characters are echoed as typed,
 * a carriage return ends the line, and a non-empty reply is printed as "  -> reply". Settings behave as
 * in CommonCLI.cpp for the commands this app uses.
 */
open class SimulatedNode(role: String = "repeater") : SerialLink {
    val settings = linkedMapOf(
        "name" to "RAK4631 Repeater", "lat" to "0.0", "lon" to "0.0", "owner.info" to "",
        "radio" to "910.5250244,62.5,7,5", "tx" to "22", "radio.rxgain" to "on",
        "guest.password" to "", "repeat" to "on", "path.hash.mode" to "0", "loop.detect" to "off",
        "txdelay" to "0.5", "direct.txdelay" to "0.3", "rxdelay" to "0.0", "af" to "1.0", "int.thresh" to "0.0",
        "cad" to "off", "agc.reset.interval" to "0", "multi.acks" to "0", "flood.max" to "64",
        "flood.max.advert" to "8", "flood.advert.interval" to "47", "advert.interval" to "0", "advert.loc" to "prefs",
        "role" to role, "public.key" to "A1".repeat(32), "bootloader.ver" to "0.9.2-OTAFIX2.2",
    )
    private val readOnly = setOf("role", "public.key", "bootloader.ver")
    var privateKey = "70".repeat(64)
    private var pendingPublicKey: String? = null
    var password = "password"
    var powersaving = "off"
    val commands = mutableListOf<String>()
    var rebooted = false
    var clock = 0L
    /** Unrelated text the node prints before a reply, as a busy node logging packets would. */
    var noise = ""
    var silent = false

    private var line = StringBuilder()
    private var pending = ByteArray(0)
    val events = mutableListOf<String>()

    @Synchronized
    override fun write(data: ByteArray) {
        if (silent) return
        val out = StringBuilder()
        for (c in String(data, Charsets.UTF_8)) {
            if (c != '\n') { line.append(c); out.append(c) }
            if (c == '\r') {
                out.append('\n')
                val command = line.toString().dropLast(1)
                line = StringBuilder()
                commands += command
                val reply = reply(command)
                if (noise.isNotEmpty()) out.append(noise)
                if (reply.isNotEmpty()) out.append("  -> ").append(reply).append("\r\n")
            }
        }
        pending += out.toString().toByteArray(Charsets.UTF_8)
    }

    @Synchronized
    private fun take(max: Int): ByteArray {
        val n = minOf(max, pending.size)
        val out = pending.copyOfRange(0, n)
        pending = pending.copyOfRange(n, pending.size)
        return out
    }

    override fun read(buffer: ByteArray, timeoutMs: Int): Int {
        val got = take(buffer.size)
        got.copyInto(buffer)
        if (got.isEmpty() && realTime) Thread.sleep(minOf(timeoutMs, 50).toLong())
        return got.size
    }

    /** When true an empty read waits a little, as a real port would, so a polling reader does not spin. */
    var realTime = false

    override fun setBaudRate(baud: Int) { events += "baud=$baud" }
    override fun setDtr(on: Boolean) { events += "dtr=$on" }
    override fun setRts(on: Boolean) { events += "rts=$on" }
    @Synchronized override fun discardInput() { pending = ByteArray(0) }

    private fun reply(command: String): String = when {
        command.isEmpty() -> ""
        command == "ver" -> "v1.14.1 (Build: 01-Dec-2026)"
        command == "board" -> "RAK 4631"
        command == "reboot" -> { rebooted = true; pendingPublicKey?.let { settings["public.key"] = it }; pendingPublicKey = null; "" }
        command == "get prv.key" -> "> $privateKey"
        command.startsWith("set prv.key ") -> {
            // As the firmware: exactly 128 hex characters, and not a key it judges invalid (here: one starting 00).
            val key = command.removePrefix("set prv.key ")
            if (key.length != 128 || key.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' } || key.startsWith("00")) "Error, bad key"
            else {
                privateKey = key
                val public = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02X".format(it.toInt() and 0xFF) }
                pendingPublicKey = public
                "OK, reboot to apply! New pubkey: $public"
            }
        }
        command == "advert" -> "OK - Advert sent"
        command == "clock" -> "12:00 - 24/12/2026 UTC"
        command == "neighbors" -> "AABBCCDD:120:44\n11223344:300:-12"
        command == "powersaving" -> powersaving
        command.startsWith("powersaving ") -> { powersaving = command.substringAfter(' '); if (powersaving == "on") "on - After 2 minutes" else "off" }
        command.startsWith("time ") -> { clock = command.substringAfter(' ').toLongOrNull() ?: 0; "OK - clock set: 12:00 - 24/12/2026 UTC" }
        command.startsWith("password ") -> { password = command.substringAfter(' '); "password now: $password" }
        command.startsWith("get ") -> settings[command.substringAfter(' ')]?.let { "> $it" } ?: "unknown config: ${command.substringAfter(' ')}"
        command.startsWith("set ") -> {
            val rest = command.substringAfter(' ')
            val key = rest.substringBefore(' ')
            val value = if (' ' in rest) rest.substringAfter(' ') else ""
            when {
                key !in settings || key in readOnly -> "unknown config: $key"
                key == "tx" && (value.toIntOrNull() ?: 0) !in 1..30 -> "Error, invalid params"
                key == "radio" -> { settings[key] = value; "OK - reboot to apply" }
                else -> { settings[key] = value; "OK" }
            }
        }
        else -> "Unknown command"
    }
}
