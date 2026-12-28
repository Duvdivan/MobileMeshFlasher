package org.mobilemeshflasher.core

/**
 * The extra commands of a PowerSaving build (IoTThinks/MeshCore), added to a [FakeMeshNode]. Each answer is worded as
 * the source of the [release] words it: CommonRadioPrefs.cpp, CommonGpsPrefs.cpp, RXPowerSavingCLI.cpp, CommonCLI.cpp
 * and simple_repeater/MyMesh.cpp of PowerSaving-v19, and CommonCLI.cpp of v16 and v18 for the older ones.
 */
class FakePowerSaver(val node: FakeMeshNode, private val release: Int = 19, private val hasGps: Boolean = true, private val hasFem: Boolean = true, private val radioSleeps: Boolean = true) {
    var receiver = Receiver(true, 6, 16, 33_600, 94_900)
    var femGain = "off"
    var femRest = "on"
    var gps = "off"
    var gpsPeriod = 86_400L
    var firstFix = 3_600L
    var battery: Pair<Int, Int>? = null
    var reboot = 0

    data class Receiver(val on: Boolean, val level: Int, val preamble: Int, val rx: Long, val sleep: Long)

    init { node.powersaving = "on"; node.extra = ::answer }

    private fun seconds(t: String): Long? = Regex("""(\d+)([smhd]?)""").matchEntire(t)?.destructured?.let { (n, u) -> n.toLong() * when (u) { "m" -> 60; "h" -> 3600; "d" -> 86400; else -> 1 } }

    private fun answer(c: String): String? = when {
        c == "get cad" -> "> ${node.settings["cad"]}; channel busy: 5"
        c == "get radio.rxps" -> when {
            release < 17 -> "> ${if (receiver.on) "on" else "off"},${receiver.rx},${receiver.sleep}"
            else -> "> desired=${if (receiver.on) "on" else "off"},effective=${if (receiver.on && radioSleeps) "armed" else "continuous"},supported=${if (radioSleeps) "yes" else "no"},err=0,fail=0," +
                "level=${receiver.level}${if (receiver.level == 9) "(overdrive)" else if (receiver.level == 10) "(riskyWorkingMax)" else ",catch=10.2"},preamble=${receiver.preamble},rx=${receiver.rx},sleep=${receiver.sleep},erx=34000,eslp=96000"
        }
        c.startsWith("set radio.rxps ") -> {
            val v = c.removePrefix("set radio.rxps ")
            val levels = mapOf("on" to 3, "conservative" to 3, "balanced" to 6, "max" to 8, "overdrive" to 9, "riskyWorkingMax" to 10)
            val byLevel = Regex("""level (\d+)(?: preamble (16|32))?""").matchEntire(v)
            val times = Regex("""(\d+) (\d+)""").matchEntire(v)
            val known = v == "off" || v in levels || times != null || byLevel != null && byLevel.groupValues[1].toInt() in 1..10
            when {
                v == "off" -> receiver = receiver.copy(on = false)
                v in levels -> receiver = Receiver(true, levels.getValue(v), 16, 30_000, 60_000)
                !known -> {}
                byLevel != null -> receiver = Receiver(true, byLevel.groupValues[1].toInt(), byLevel.groupValues[2].toIntOrNull() ?: 0, 30_000, 60_000)
                times != null -> receiver = Receiver(true, 0, 0, times.groupValues[1].toLong(), times.groupValues[2].toLong())
            }
            if (!known) "ERROR: use off|on|conservative|balanced|max|overdrive|riskyWorkingMax|level <1-10>|<rx_us> <sleep_us>"
            else "OK - ${if (receiver.on) "on" else "off"},level=${receiver.level},preamble=${receiver.preamble},rx=${receiver.rx},sleep=${receiver.sleep}"
        }
        c == "get radio.fem.rxgain" -> if (hasFem) "> $femGain" else "Error: unsupported"
        c.startsWith("set radio.fem.rxgain ") -> { femGain = c.substringAfterLast(' '); "OK - LoRa FEM RX gain $femGain" }
        c == "get radio.fem.rxps" -> if (!hasFem || release < 19) "Error: unsupported" else if (femRest == "off") "> off" else if (femGain == "off") "> on, inactive (LNA off), 0 gated sleeps" else "> on, 412 gated sleeps"
        c.startsWith("set radio.fem.rxps ") -> { femRest = c.substringAfterLast(' '); "OK - LoRa FEM LNA gated while RXPS sleeps" }
        c == "gps on" || c == "gps off" -> if (!hasGps) "Error, gps toggle not found" else { gps = c.substringAfter(' '); if (release < 19) "on (powersaving)".takeIf { gps == "on" } ?: "ok" else "OK" }
        release < 19 && c.startsWith("gps") -> if (!hasGps) "gps provider not found" else if (gps == "on") "on, unpowered (powersaving, wake in 23h 10m), last sync: 12:00 - 24/12/2026 UTC" else "off, unpowered"
        c == "gps" -> if (!hasGps) "Error, gps provider not found" else if (gps == "on") "> on, waiting, 9 sats 40m ago, periodic (${gpsPeriod}s), wake in 23h 10m" else "> off, periodic (${gpsPeriod}s)"
        c == "gps period" -> if (!hasGps) "Error, gps provider not found" else if (gpsPeriod == 0L) "> 0 (continuous)" else "> $gpsPeriod"
        c.startsWith("gps period ") -> seconds(c.substringAfterLast(' '))?.let { gpsPeriod = it; gps = "on"; "OK" } ?: "Error, invalid gps period"
        c == "gps firstfix" -> if (!hasGps) "Error, gps provider not found" else if (firstFix == 0L) "> 0 (no limit)" else "> $firstFix"
        c.startsWith("gps firstfix ") -> seconds(c.substringAfterLast(' '))?.let { firstFix = it; "OK" } ?: "Error, invalid first fix timeout"
        release >= 18 && c == "batcontrol" -> battery?.let { (low, high) -> "batt:4012 mV, fwd:on (suspend <$low, resume >=$high mV)" } ?: "batt:4012 mV, fwd control: off"
        release >= 18 && c == "batcontrol off" -> { battery = null; "OK - battery fwd control off" }
        release >= 18 && c.startsWith("batcontrol ") -> {
            val (low, high) = c.split(' ').drop(1).mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: listOf(0, 0)
            if (low == 0) "Err - usage: batcontrol [off | <suspend-mV> <resume-mV>]" else if (high <= low) "Err - resume-mV must be > suspend-mV" else { battery = low to high; "OK - suspend <$low, resume >=$high mV (now 4012 mV, fwd:on)" }
        }
        c == "get reboot.interval" -> if (reboot == 0) "disabled" else "> $reboot"
        c.startsWith("set reboot.interval ") -> { reboot = c.substringAfterLast(' ').toInt(); if (reboot == 0) "reboot.interval disabled" else "OK - reboot.interval set to $reboot" }
        else -> null
    }
}
