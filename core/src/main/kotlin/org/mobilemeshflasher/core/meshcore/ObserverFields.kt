package org.mobilemeshflasher.core.meshcore

/**
 * The settings of observer firmware: a repeater or room server that also reports what it hears to MQTT brokers,
 * over Wi-Fi. It is a community build of MeshCore (agessaman/MeshCore). The commands and limits are those of its
 * src/helpers/CommonCLI_Observer.cpp, and what they are for is in its MQTT_IMPLEMENTATION.md.
 */
object ObserverFields {
    const val WIFI = "Observer: Wi-Fi"
    const val REPORTS = "Observer: reports"

    /** Asked first. Firmware that does not know it is not an observer, and is not asked about the rest. */
    const val PROBE = "wifi.ssid"
    const val NONE = "none"
    const val CUSTOM = "custom"
    private const val SLOTS = 6
    private val SLOT = Regex("""mqtt([1-6])\.(\w+)""")

    /** What each broker needs beyond the region code: its own address and login, or the login or token it hands out. */
    private fun needs(broker: String, value: (String) -> String?): Set<String> = when (Brokers.named(broker)?.login) {
        Login.NAME_AND_PASSWORD -> setOf("username", "password")
        Login.PASSWORD -> setOf("password")
        Login.TOKEN -> setOf("token")
        null -> if (broker != CUSTOM) emptySet() else buildSet {
            addAll(listOf("server", "audience", "topic"))
            if ("://" !in value("server").orEmpty()) add("port")                       // a full address has its own
            if (value("audience").isNullOrBlank()) addAll(listOf("username", "password"))
        }
        else -> emptySet()
    }

    /** "(not set)" and "(default: ...)", as the node says for some blanks, are blanks. */
    private fun blank(value: String): String = value.trim().let { if (it.startsWith("(not set") || it.startsWith("(default")) "" else it }

    private fun region(value: String): String? = if (value.length != 3 || value.any { it !in 'A'..'Z' && it !in '0'..'9' }) "The region code must be three letters or digits, such as DEN." else null

    private fun atMost(limit: Int, what: String): (String) -> String? = { if (it.toByteArray(Charsets.UTF_8).size > limit) "$what can be at most $limit bytes." else null }

    /** The settings of an observer whose firmware offers [brokers]. */
    fun with(brokers: List<String>): List<ConfigField> = buildList {
        add(ConfigField(PROBE, "Wi-Fi name", WIFI, hint = "a 2.4\u00A0GHz network; most of these boards cannot use 5\u00A0GHz", rebootToApply = true, normalise = { it }, personal = true, check = atMost(31, "The Wi-Fi name")))
        add(ConfigField("wifi.pwd", "Wi-Fi password", WIFI, FieldKind.SECRET, readCommand = null, rebootToApply = true, normalise = { it }, check = atMost(63, "The Wi-Fi password")))
        add(ConfigField("mqtt.iata", "Region code", REPORTS, personal = true, hint = "the three-letter code of the nearest airport. Nearly every broker needs it, and some, such as MeshOMatic, only take a real airport's",
            normalise = { it.trim().uppercase() }, check = ::region))
        for (n in 1..SLOTS) {
            add(ConfigField("mqtt$n.preset", "Broker $n", REPORTS, FieldKind.CHOICE, listOf(NONE) + brokers.filter { it != NONE && it != CUSTOM } + CUSTOM,
                meanings = mapOf(NONE to "None", CUSTOM to "Another, by its address") + brokers.filter { it != NONE && it != CUSTOM }.associateWith { Brokers.named(it)?.title ?: it }))
            add(ConfigField("mqtt$n.server", "Broker $n: address", REPORTS, hint = "a host name, or in full: wss://host:443/mqtt", normalise = ::blank, check = atMost(63, "The address")))
            add(ConfigField("mqtt$n.port", "Broker $n: port", REPORTS, FieldKind.NUMBER, min = 1.0, max = 65535.0, hint = "not needed if the address has one", normalise = { v -> v.trim().let { if (it == "0") "" else it } }))
            add(ConfigField("mqtt$n.audience", "Broker $n: token audience", REPORTS, hint = "only for a broker that takes the node's own key as its login: the name its operator gives for this. Leave it blank to log in with a user name and password", normalise = ::blank, check = atMost(63, "The audience")))
            add(ConfigField("mqtt$n.username", "Broker $n: user name", REPORTS, normalise = ::blank, personal = true, check = atMost(31, "The user name")))
            add(ConfigField("mqtt$n.password", "Broker $n: password", REPORTS, FieldKind.SECRET, readCommand = null, check = atMost(63, "The password")))
            add(ConfigField("mqtt$n.token", "Broker $n: token", REPORTS, FieldKind.SECRET, readCommand = null, check = atMost(47, "The token")))
            add(ConfigField("mqtt$n.iata", "Broker $n: its own region code", REPORTS, personal = true, hint = "only if this broker should get another code than the rest", normalise = { blank(it).uppercase() }, check = ::region))
            add(ConfigField("mqtt$n.topic", "Broker $n: topic", REPORTS, hint = "blank for the usual one, meshcore/{iata}/{device}/{type}", normalise = ::blank, check = atMost(95, "The topic")))
        }
        add(ConfigField("mqtt.rx", "Report what it hears", REPORTS, FieldKind.CHOICE, listOf("on", "off")))
        add(ConfigField("mqtt.tx", "Report what it sends", REPORTS, FieldKind.CHOICE, listOf("on", "advert", "off"),
            meanings = mapOf("on" to "Everything", "advert" to "Only its own adverts", "off" to "Nothing")))
        add(ConfigField("mqtt.owner", "Owner's public key", REPORTS, personal = true, hint = "optional: the MeshCore key of whoever runs it, for brokers that show owners", normalise = ::blank,
            check = { v -> if (v.length != 64 || v.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) "The owner's public key must be 64 hex characters." else null }))
        add(ConfigField("mqtt.email", "Owner's email", REPORTS, hint = "optional. The brokers receive it", normalise = ::blank, personal = true))
        add(ConfigField("timezone", "Time zone", REPORTS, hint = "for the clock on its screen, such as Europe/London. Reports are always in UTC"))
    }

    /** The brokers of the firmware this app was built beside, for a build that will not list its own. */
    val fallback: List<String> = Brokers.all.map { it.name } + CUSTOM + NONE

    val all: List<ConfigField> = with(fallback)

    /** The slot and the part of it that [key] sets: "mqtt3.preset" is 3 and "preset". Null for a setting that is not a broker's. */
    fun slotOf(key: String): Pair<Int, String>? = SLOT.matchEntire(key)?.destructured?.let { (n, part) -> n.toInt() to part }

    /** The brokers in one page of the node's list ("a,b,c... next:12"), and where the next page starts, if there is one. */
    fun parsePage(page: String): Pair<List<String>, Int?> =
        page.removePrefix("> ").substringBefore("... next:").split(',').map { it.trim() }.filter { it.isNotEmpty() && ' ' !in it } to
            Regex("""\.\.\. next:(\d+)""").find(page)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * Whether the setting [key] matters as things stand, given the [value] of each other one: a broker's address
     * and login only if that broker wants them, and of the brokers not in use only the first.
     */
    fun matters(key: String, value: (String) -> String?): Boolean {
        val (n, part) = SLOT.matchEntire(key)?.destructured ?: return true
        fun broker(slot: Int) = value("mqtt$slot.preset") ?: NONE
        if (part == "preset") return n.toInt() <= 1 + ((1..SLOTS).lastOrNull { broker(it) != NONE } ?: 0)
        val name = broker(n.toInt())
        if (part == "iata") return name != NONE && Brokers.named(name)?.login != Login.TOKEN          // MeshRank's reports carry no region
        return part in needs(name) { value("mqtt$n.$it") }
    }

    /**
     * The order to write settings in. A broker may sit in one slot only, so slots being emptied go first; and a
     * broker goes after its login, so that this is there for it to connect with. A topic is only taken by a slot that
     * is somebody's own broker already.
     */
    fun writeOrder(field: ConfigField, value: String): Int = when (slotOf(field.key)?.second) {
        "preset" -> if (value == NONE) 0 else 2
        "topic" -> 3
        else -> 1
    }
}

/** How an observer's connections are doing, from its own `link.status`, `mqtt.status` and, for a broker in trouble, `mqttN.diag`. */
class ObserverStatus(
    /** Its Wi-Fi, in its own words: "connected, IP: 192.168.1.23, RSSI: -57 dBm, uptime: 12s". */
    val network: String,
    val online: Boolean,
    val brokers: List<Broker>,
    /** Why there is nothing to say about brokers, or null. */
    val trouble: String?,
) {
    enum class State(val word: String, val text: String) {
        CONNECTED("ok", "connected"), CONNECTING("disc", "connecting"), FAILING("fail", "not getting through; it will try again later"),
        WAITING("wait", "waiting for something it needs: the region code, or its login"), LEFT_OUT("inactive", "not used: too many brokers for this board"),
    }

    /** At least one broker is taking its reports. */
    val working: Boolean get() = brokers.any { it.state == State.CONNECTED }

    /** [state] is null, and [text] the node's own word, for a state this app does not know. */
    class Broker(val slot: Int, val name: String, val state: State?, val text: String, /** Why it is not connected, as far as the node can say. */ val why: String? = null)

    /** The brokers the node can be asked more about: those it is trying and not getting through to. */
    val struggling: List<Broker> get() = if (!online) emptyList() else brokers.filter { it.state == State.CONNECTING || it.state == State.FAILING }

    /** This, with what the node said about each struggling broker: [diagnoses] is by slot. */
    fun explained(diagnoses: Map<Int, String>) = ObserverStatus(network, online, brokers.map { b -> diagnoses[b.slot]?.let { Broker(b.slot, b.name, b.state, b.text, reason(it)) } ?: b }, trouble)

    companion object {
        private val BROKER = Regex("""(\d+): ([^,()]+) \((\w+)\)""")
        private val STOPPED = Regex("""\(bridge ([^)]*)\)""")

        /**
         * Makes a sentence of "> mqtt3: disc, dc:4, first_disc:120s, refused: not authorized (5), 12s ago, cf:3". The node's
         * own words for the fault stay as they are; null if it named none.
         */
        fun reason(diagnosis: String): String? {
            val parts = diagnosis.removePrefix("> ").substringAfter(": ", "").split(", ").map { it.trim() }.drop(1)
            fun count(name: String) = parts.firstOrNull { it.startsWith("$name:") }?.removePrefix("$name:")?.toIntOrNull() ?: 0
            val cutOff = count("dc") - count("cf")                    // connections that were up and ended, less attempts that never got that far
            val refused = parts.firstOrNull { it.startsWith("refused: ") }?.removePrefix("refused: ")
            val fault = parts.filter { p -> p.isNotEmpty() && listOf("dc:", "first_disc:", "cf:", "filter:", "refused: ", "no error", "mbedtls:", "sock:").none(p::startsWith) && !p.endsWith(" ago") }
            val ago = parts.firstOrNull { it.endsWith(" ago") }?.let { ", $it" }.orEmpty()
            return when {
                refused != null -> "The broker answered and refused: $refused$ago."
                fault.isNotEmpty() -> "Last fault: ${fault.joinToString(", ")}$ago."
                // it is let in and cut off again, which is what a broker does with a report it does not want
                cutOff >= 3 -> "The broker lets it in and cuts it off again: $cutOff times so far. Some do that when they do not know the region code."
                else -> null
            }
        }

        fun parse(link: String, mqtt: String?): ObserverStatus {
            val network = link.removePrefix("> ").trim()
            val said = mqtt.orEmpty().removePrefix("> ")
            val brokers = BROKER.findAll(said).map { m ->
                val state = State.entries.firstOrNull { it.word == m.groupValues[3] }
                Broker(m.groupValues[1].toInt(), m.groupValues[2], state, state?.text ?: m.groupValues[3])
            }.toList()
            return ObserverStatus(network.substringAfter("wifi: "), "connected, IP" in network, brokers,
                STOPPED.find(said)?.let { "The part that reports to brokers is ${it.groupValues[1]}." })
        }
    }
}
