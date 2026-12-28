package org.mobilemeshflasher.core

/** What observer firmware adds to a repeater's command line, following its src/helpers/CommonCLI_Observer.cpp. */
class FakeObserver(private val brokers: List<String> = listOf("analyzer-us", "analyzer-eu", "meshmapper", "meshrank", "inwmesh", "waev", "custom", "none")) {
    val settings = linkedMapOf("wifi.ssid" to "", "wifi.pwd" to "", "mqtt.iata" to "", "mqtt.rx" to "on", "mqtt.tx" to "advert", "mqtt.owner" to "", "mqtt.email" to "", "timezone" to "").apply {
        for (n in 1..6) {
            put("mqtt$n.preset", when (n) { 1 -> "analyzer-us"; 2 -> "analyzer-eu"; else -> "none" })
            put("mqtt$n.port", "0")
            for (part in listOf("server", "username", "password", "token", "audience", "iata", "topic")) put("mqtt$n.$part", "")
        }
    }
    var link = "> wifi: No SSID available"
    var listsBrokers = true
    /** What it says when asked about a broker that is not connected. */
    var diagnosis = "> mqtt2: disc, no error info"

    /** The reply, or null if this is for the rest of the firmware. */
    fun reply(command: String): String? {
        if (command.startsWith("get mqtt.presets")) return if (!listsBrokers) "??: mqtt.presets" else page(command.substringAfter("get mqtt.presets").trim().ifEmpty { "0" }.toInt())
        if (command == "get link.status") return link
        if (Regex("""get mqtt\d\.diag""").matches(command)) return diagnosis
        if (command == "get mqtt.status") return "> msgs: on" + (1..6).filter { settings["mqtt$it.preset"] != "none" }.joinToString("") { ", $it: ${settings["mqtt$it.preset"]} (${if (it == 1) "ok" else "disc"})" } + ", q:0"
        if (command.startsWith("get ")) {
            val key = command.removePrefix("get ")
            val value = settings[key] ?: return null
            return "> " + value.ifEmpty { when {
                key.endsWith(".token") || key == "mqtt.owner" || key == "mqtt.email" -> "(not set)"
                key.endsWith(".audience") -> "(not set - custom slots use username/password auth)"
                key.endsWith(".topic") -> "(default: meshcore/{iata}/{device}/{type})"
                key.matches(Regex("""mqtt\d\.iata""")) -> "(not set - using mqtt.iata: ${settings["mqtt.iata"]!!.ifEmpty { "not set" }})"
                else -> ""
            } }
        }
        if (!command.startsWith("set ") || ' ' !in command.removePrefix("set ")) return null
        val key = command.removePrefix("set ").substringBefore(' ')
        val value = command.removePrefix("set ").substringAfter(' ')
        if (key !in settings) return null
        if (key.endsWith(".preset")) {
            if (value !in brokers) return "Error: unknown preset. Use 'get mqtt.presets'"
            val other = (1..6).firstOrNull { "mqtt$it.preset" != key && settings["mqtt$it.preset"] == value }
            if (value != "none" && value != "custom" && other != null) return "Error: preset '$value' is already assigned to slot $other"
        }
        if (key.endsWith(".topic") && settings["mqtt${key[4]}.preset"] != "custom") return "Error: topic template only applies to custom preset slots"
        if (key.endsWith("iata") && value.isNotEmpty() && (value.length != 3 || !value.all { it.isLetterOrDigit() })) return "Error: IATA code must be exactly 3 letters/digits (e.g. DEN)"
        settings[key] = value
        return if (key.endsWith(".preset")) "OK - slot ${key[4]} preset: $value" else "OK"
    }

    /** Three names to a page, where the firmware puts as many as fit in 160 characters. */
    private fun page(start: Int): String = brokers.drop(start).take(3).joinToString(",") + if (start + 3 < brokers.size) "... next:${start + 3}" else ""
}
