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

    /** The brokers release 1.19.0 knows, for a build that will not list its own. */
    private val known = ("analyzer-us,analyzer-eu,nz-analyzer,meshmapper,meshrank,waev,meshomatic,cascadiamesh,tennmesh,nashmesh,ctmesh,chimesh," +
        "meshat.se,eastidahomesh,coloradomesh,dutchmeshcore-1,dutchmeshcore-2,meshcore-ca-1,meshcore-ca-2,meshcore-fi,okimesh-1,okimesh-2,inwmesh," +
        "bostonmesh,rflab,ipnt.uk,flmesh,corecomms,meshtexas,mesh-chaun14,wcmesh,atvirastinklas,gomesh,idahomesh,ntxmesh,bsmesh,marwoj,sacmesh," +
        "upstatemesh,comchan,virginiamesh,meshcore-analyzer-eu,nodakmesh,westmichmesh,custom,none").split(',')

    /** What each broker needs beyond the region code: its own address and login, or the login or token it hands out. */
    private fun needs(broker: String?): Set<String> = when (broker) {
        CUSTOM -> setOf("server", "port", "username", "password")
        "meshrank" -> setOf("token")
        "inwmesh" -> setOf("username", "password")
        "mesh-chaun14" -> setOf("password")
        else -> emptySet()
    }

    /** "(not set)", as the node says for some blanks, is a blank. */
    private fun blank(value: String): String = value.trim().let { if (it.startsWith("(not set")) "" else it }

    private fun atMost(limit: Int, what: String): (String) -> String? = { if (it.toByteArray(Charsets.UTF_8).size > limit) "$what can be at most $limit bytes." else null }

    /** The settings of an observer whose firmware offers [brokers]. */
    fun with(brokers: List<String>): List<ConfigField> = buildList {
        add(ConfigField(PROBE, "Wi-Fi name", WIFI, hint = "a 2.4\u00A0GHz network; most of these boards cannot use 5\u00A0GHz", rebootToApply = true, normalise = { it }, check = atMost(31, "The Wi-Fi name")))
        add(ConfigField("wifi.pwd", "Wi-Fi password", WIFI, FieldKind.SECRET, readCommand = null, rebootToApply = true, normalise = { it }, check = atMost(63, "The Wi-Fi password")))
        add(ConfigField("mqtt.iata", "Region code", REPORTS, hint = "three letters, usually the code of the nearest airport. Most brokers need it",
            normalise = { it.trim().uppercase() }, check = { v -> if (v.length != 3 || v.any { it !in 'A'..'Z' && it !in '0'..'9' }) "The region code must be three letters or digits, such as DEN." else null }))
        for (n in 1..SLOTS) {
            add(ConfigField("mqtt$n.preset", "Broker $n", REPORTS, FieldKind.CHOICE, listOf(NONE) + brokers.filter { it != NONE && it != CUSTOM } + CUSTOM,
                meanings = mapOf(NONE to "None", CUSTOM to "Another, by its address") + brokers.filter { it != NONE && it != CUSTOM }.associateWith { it }))
            add(ConfigField("mqtt$n.server", "Broker $n: address", REPORTS, hint = "a host name, or in full: wss://host:443/mqtt", normalise = ::blank))
            add(ConfigField("mqtt$n.port", "Broker $n: port", REPORTS, FieldKind.NUMBER, min = 1.0, max = 65535.0, hint = "not needed if the address has one", normalise = { v -> v.trim().let { if (it == "0") "" else it } }))
            add(ConfigField("mqtt$n.username", "Broker $n: user name", REPORTS, normalise = ::blank))
            add(ConfigField("mqtt$n.password", "Broker $n: password", REPORTS, FieldKind.SECRET, readCommand = null))
            add(ConfigField("mqtt$n.token", "Broker $n: token", REPORTS, FieldKind.SECRET, readCommand = null))
        }
        add(ConfigField("mqtt.rx", "Report what it hears", REPORTS, FieldKind.CHOICE, listOf("on", "off")))
        add(ConfigField("mqtt.tx", "Report what it sends", REPORTS, FieldKind.CHOICE, listOf("on", "advert", "off"),
            meanings = mapOf("on" to "Everything", "advert" to "Only its own adverts", "off" to "Nothing")))
        add(ConfigField("mqtt.owner", "Owner's public key", REPORTS, hint = "optional: the MeshCore key of whoever runs it, for brokers that show owners", normalise = ::blank,
            check = { v -> if (v.length != 64 || v.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) "The owner's public key must be 64 hex characters." else null }))
        add(ConfigField("mqtt.email", "Owner's email", REPORTS, hint = "optional. The brokers receive it", normalise = ::blank))
        add(ConfigField("timezone", "Time zone", REPORTS, hint = "for the clock on its screen, such as Europe/London. Reports are always in UTC"))
    }

    val all: List<ConfigField> = with(known)

    /** The brokers in one page of the node's list ("a,b,c... next:12"), and where the next page starts, if there is one. */
    fun parsePage(page: String): Pair<List<String>, Int?> =
        page.removePrefix("> ").substringBefore("... next:").split(',').map { it.trim() }.filter { it.isNotEmpty() && ' ' !in it } to
            Regex("""\.\.\. next:(\d+)""").find(page)?.groupValues?.get(1)?.toIntOrNull()

    val fallback: List<String> get() = known

    /**
     * Whether the setting [key] matters as things stand, given the [value] of each other one: a broker's address
     * and login only if that broker wants them, and of the brokers not in use only the first.
     */
    fun matters(key: String, value: (String) -> String?): Boolean {
        val (n, part) = SLOT.matchEntire(key)?.destructured ?: return true
        fun broker(slot: Int) = value("mqtt$slot.preset") ?: NONE
        if (part == "preset") return n.toInt() <= 1 + ((1..SLOTS).lastOrNull { broker(it) != NONE } ?: 0)
        return part in needs(broker(n.toInt()))
    }

    /**
     * The order to write settings in. A broker may sit in one slot only, so slots being emptied go first; and a
     * broker goes last, once its login is there for it to connect with.
     */
    fun writeOrder(field: ConfigField, value: String): Int = when {
        SLOT.matchEntire(field.key)?.groupValues?.get(2) != "preset" -> 1
        value == NONE -> 0
        else -> 2
    }
}

/** How an observer's connections are doing, from its own `link.status` and `mqtt.status`. */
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
    class Broker(val slot: Int, val name: String, val state: State?, val text: String)

    companion object {
        private val BROKER = Regex("""(\d+): ([^,()]+) \((\w+)\)""")
        private val STOPPED = Regex("""\(bridge ([^)]*)\)""")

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
