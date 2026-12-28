package org.mobilemeshflasher.core.meshcore

/** How an observer logs in to a broker. */
enum class Login(val words: String) {
    OWN_KEY("Signed with the node's own key: nothing to fill in"),
    BUILT_IN("A login that is built into the firmware"),
    NAME_AND_PASSWORD("A user name and password its operator gives you"),
    PASSWORD("A password its operator gives you"),
    TOKEN("A token its operator gives you"),
    NONE("None: it is open to all"),
}

/** An MQTT broker that observer firmware knows by [name]; what is set for it is part of the firmware. */
class Broker(
    val name: String,
    val address: String,
    val login: Login,
    /** What the node's login token says it is for, with [Login.OWN_KEY]. A broker turns away a token made out to another. */
    val audience: String? = null,
) {
    /** Its name as its operator writes it, where that is known. */
    val title: String get() = Brokers.titles[name] ?: name
    /** The server's name alone: "us-east.meshomatic.net". */
    val host: String get() = address.substringAfter("://").substringBefore('/').substringBefore(':')
    val encrypted: Boolean get() = address.startsWith("wss:") || address.startsWith("mqtts:")

    /** The settings that put this broker in slot [slot] as one's own, so that any part of it can be changed. */
    fun asCustom(slot: Int): Map<String, String> = buildMap {
        put("mqtt$slot.preset", ObserverFields.CUSTOM)
        put("mqtt$slot.server", address)
        put("mqtt$slot.audience", audience.orEmpty())
    }
}

object Brokers {
    /** The brokers in the observer firmware that was current when this app was built. */
    val all: List<Broker> get() = generatedBrokers
    private val byName by lazy { generatedBrokers.associateBy { it.name } }

    /** What is known of the broker the firmware calls [name]; null for one newer than this app. */
    fun named(name: String?): Broker? = byName[name]

    internal val titles = mapOf(
        "analyzer-us" to "Let's Mesh Analyzer, US", "analyzer-eu" to "Let's Mesh Analyzer, EU", "meshmapper" to "MeshMapper", "meshomatic" to "MeshOMatic",
        "meshrank" to "MeshRank", "corecomms" to "CoreComms", "meshsonar" to "MeshSonar",
    )

    /**
     * A second address of a broker, from its operator's instructions, for when the one in the firmware does not get
     * through. MeshOMatic's (2026-12-28): "If us-east.meshomatic.net does not connect, use mqtt.meshomatic.net (port 443, path /)".
     */
    fun otherAddress(name: String?): Broker? = if (name == "meshomatic") Broker("meshomatic", "wss://mqtt.meshomatic.net:443/", Login.OWN_KEY, "map.meshomatic.net") else null
}
