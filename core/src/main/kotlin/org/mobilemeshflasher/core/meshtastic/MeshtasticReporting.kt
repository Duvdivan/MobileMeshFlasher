package org.mobilemeshflasher.core.meshtastic

/** One of a node's channels: whether what is heard on it goes to the MQTT server. */
data class ReportedChannel(val index: Int, val name: String, val primary: Boolean, val uplink: Boolean) {
    /** A primary channel without a name goes by the name of the radio preset, which the app does not work out. */
    val title: String get() = name.ifEmpty { if (primary) "Primary channel" else "Channel ${index + 1}" }
}

/** What a Meshtastic node is set to pass on over the internet, and how. A secret that is null stays as it is. */
data class Reporting(
    val wifi: Boolean = false,
    val network: String = "",
    val networkPassword: String? = null,
    val on: Boolean = false,
    /** A server other than Meshtastic's public one. */
    val ownServer: Boolean = false,
    val server: String = "",
    val user: String = "",
    val password: String? = null,
    val tls: Boolean = false,
    val root: String = "",
    /** Reports go through the Meshtastic app on a phone instead of the node's own connection. */
    val throughPhone: Boolean = false,
    /** The node is shown on public maps, at a rough position. */
    val onMap: Boolean = false,
    val channels: List<ReportedChannel> = emptyList(),
) {
    /** With Meshtastic's own server, whose login is the same for everybody and part of the firmware. */
    fun withPublicServer() = copy(ownServer = false, server = PUBLIC_SERVER, user = PUBLIC_USER, password = PUBLIC_PASSWORD, tls = false)
    /** With another server, still to be filled in. The login of the one before is not for it. */
    fun withOwnServer() = copy(ownServer = true, server = "", user = "", password = "")

    /** The first reason this cannot be written, or null. The lengths are those of the firmware, which drops a message that has a longer one. */
    fun problem(): String? {
        fun long(what: String, value: String?, limit: Int) = if (value != null && value.toByteArray(Charsets.UTF_8).size > limit) "$what can be at most $limit bytes." else null
        long("The Wi-Fi name", network, 32)?.let { return it }
        long("The Wi-Fi password", networkPassword, 64)?.let { return it }
        long("The server's address", server, 63)?.let { return it }
        long("The user name", user, 63)?.let { return it }
        long("The password", password, 31)?.let { return it }
        long("The root topic", root, 31)?.let { return it }
        if (wifi && network.isBlank()) return "Fill in the name of the Wi-Fi network, or switch Wi-Fi off."
        if (on && " " in server.trim()) return "The server's address cannot have a space in it."
        if (on && "://" in server) return "Fill in the server's name alone, such as mqtt.example.org, with a port if it needs one: mqtt.example.org:1884."
        if (on && ownServer && server.isBlank()) return "Fill in the server's address."
        if (on && isPublic(server) && ':' in server && server.trim().substringAfter(':') !in listOf("1883", "8883")) return "Meshtastic's own server does not have that port. Leave the port out."
        if (on && channels.none { it.uplink } && !onMap) return "Choose a channel to report, or the map. Without either, the node connects to nothing."
        if (onMap && !on) return "To be on the map, the node has to report to a server."
        return null
    }

    companion object {
        /** From the firmware's src/mesh/Default.h. */
        const val PUBLIC_SERVER = "mqtt.meshtastic.org"
        const val PUBLIC_USER = "meshdev"
        const val PUBLIC_PASSWORD = "large4cats"
        /** The firmware takes a blank address for its own server too. */
        fun isPublic(server: String): Boolean = server.isBlank() || server.trim().substringBefore(':').equals(PUBLIC_SERVER, ignoreCase = true)
    }
}

/** One difference between what a node holds and what it is to be given, in words. */
class ReportingChange(val label: String, val from: String?, val to: String)

/**
 * The settings of a node that decide what it reports, as the node sent them. Field numbers are from Meshtastic's
 * config.proto, module_config.proto, channel.proto and admin.proto.
 */
class MeshtasticSettings(
    val number: Long,
    val info: MeshtasticInfo,
    val hasWifi: Boolean,
    val hasEthernet: Boolean,
    /** The node takes no settings over USB: whoever manages it has switched that off. */
    val managed: Boolean,
    private val network: PbMessage,
    private val mqtt: PbMessage,
    private val channels: List<PbMessage>,
) {
    val hasInternet: Boolean get() = hasWifi || hasEthernet

    val reporting: Reporting = Reporting(
        wifi = network.flag(1), network = network.text(3),
        on = mqtt.flag(1), ownServer = !Reporting.isPublic(mqtt.text(2)), server = mqtt.text(2), user = mqtt.text(3), tls = mqtt.flag(7), root = mqtt.text(8), throughPhone = mqtt.flag(9),
        onMap = mqtt.flag(10) && mqtt.message(11)?.flag(3) == true,
        channels = channels.filter { it.number(3) != 0L }.map { c -> (c.message(2) ?: PbMessage()).let { ReportedChannel(c.number(1).toInt(), it.text(3), c.number(3) == 1L, it.flag(5)) } },
    )
    val hasNetworkPassword: Boolean get() = network.text(4).isNotEmpty()
    val hasPassword: Boolean get() = mqtt.text(4).isNotEmpty()

    /** What would change if the node were given [w]; empty if nothing. */
    fun changes(w: Reporting): List<ReportingChange> = buildList {
        val now = reporting
        fun yes(b: Boolean) = if (b) "On" else "Off"
        fun text(label: String, a: String, b: String) { if (a != b) add(ReportingChange(label, a.ifEmpty { null }, b.ifEmpty { "Cleared" })) }
        fun flag(label: String, a: Boolean, b: Boolean) { if (a != b) add(ReportingChange(label, yes(a), yes(b))) }
        flag("Wi-Fi", now.wifi, w.wifi); text("Wi-Fi name", now.network, w.network)
        if (w.networkPassword != null && w.networkPassword != network.text(4)) add(ReportingChange("Wi-Fi password", null, "Will be changed"))
        flag("Report to an MQTT server", now.on, w.on); text("Server", now.server, w.server.trim()); text("User name", now.user, w.user)
        if (w.password != null && w.password != mqtt.text(4)) add(ReportingChange("Password", null, "Will be changed"))
        flag("Encrypted connection", now.tls, w.tls); text("Root topic", now.root, w.root.trim()); flag("Through a phone", now.throughPhone, w.throughPhone); flag("On the map", now.onMap, w.onMap)
        for (c in w.channels) now.channels.firstOrNull { it.index == c.index }?.let { flag("Report ${c.title}", it.uplink, c.uplink) }
    }

    /** What of [w] a node that has just been written does not have. A password it will not show is not counted. */
    fun missing(w: Reporting): List<ReportingChange> =
        changes(w.copy(networkPassword = w.networkPassword.takeIf { network.text(4) != MASKED }, password = w.password.takeIf { mqtt.text(4) != MASKED }))

    /** The admin messages that give the node [w], in one transaction: it saves them together and then restarts. Empty if nothing changes. */
    fun messages(w: Reporting): List<PbMessage> {
        val net = network.copy().set(1, w.wifi).set(3, w.network).also { if (w.networkPassword != null) it.set(4, w.networkPassword) }
        val m = mqtt.copy().set(1, w.on).set(2, w.server.trim()).set(3, w.user).also { if (w.password != null) it.set(4, w.password) }
            .set(7, w.tls).set(8, w.root.trim()).set(9, w.throughPhone)
        // being on the map takes two settings: the report itself, and the owner's consent to give a place in it
        if (w.onMap != reporting.onMap) { m.set(10, w.onMap); m.set(11, (mqtt.message(11) ?: PbMessage()).set(3, w.onMap)) }
        val out = mutableListOf<PbMessage>()
        fun changed(a: PbMessage, b: PbMessage) = !a.toByteArray().contentEquals(b.toByteArray())
        if (changed(network, net)) out += PbMessage().set(SET_CONFIG, PbMessage().set(4, net))
        if (changed(mqtt, m)) out += PbMessage().set(SET_MODULE_CONFIG, PbMessage().set(1, m))
        for (c in channels) {
            val wanted = w.channels.firstOrNull { it.index.toLong() == c.number(1) && c.number(3) != 0L } ?: continue
            val settings = c.message(2) ?: PbMessage()
            if (settings.flag(5) != wanted.uplink) out += PbMessage().set(SET_CHANNEL, c.copy().set(2, settings.set(5, wanted.uplink)))
        }
        return if (out.isEmpty()) out else listOf(PbMessage().set(BEGIN_EDIT, true)) + out + PbMessage().set(COMMIT_EDIT, true)
    }

    internal companion object {
        const val GET_CONNECTION_STATUS = 16
        const val CONNECTION_STATUS = 17
        const val SET_CHANNEL = 33
        const val SET_CONFIG = 34
        const val SET_MODULE_CONFIG = 35
        const val BEGIN_EDIT = 64
        const val COMMIT_EDIT = 65
        /** What the firmware puts in place of a password it will not give (secretReserved in its AdminModule.cpp). */
        const val MASKED = "sekrit"
    }
}
