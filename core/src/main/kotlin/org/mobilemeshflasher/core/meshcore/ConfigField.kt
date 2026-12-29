package org.mobilemeshflasher.core.meshcore

/** How a setting is edited. */
enum class FieldKind { TEXT, NUMBER, CHOICE, SECRET }

/** Which MeshCore firmware a setting applies to; null on a field means every role. */
enum class Role { REPEATER, ROOM_SERVER, SENSOR }

/**
 * One setting of a MeshCore node: how to read it, how to write it, and what counts as a valid value.
 * The commands are those in MeshCore's docs/cli_commands.md.
 */
class ConfigField(
    val key: String,
    val label: String,
    val section: String,
    val kind: FieldKind = FieldKind.TEXT,
    val choices: List<String> = emptyList(),
    val hint: String = "",
    private val min: Double? = null,
    private val max: Double? = null,
    val roles: Set<Role>? = null,
    /** The node only takes up a new value after a restart. */
    val rebootToApply: Boolean = false,
    /** Null when the node will not reveal the value (the admin password). */
    val readCommand: String? = "get $key",
    private val writePrefix: String = "set $key ",
    /** Tidies a value read from the node or typed by the user so equal settings compare equal. */
    val normalise: (String) -> String = { it.trim() },
    /** What the node's own words for a choice mean, where they do not speak for themselves. */
    private val meanings: Map<String, String> = emptyMap(),
    /** True for a choice that also takes values outside its list. */
    private val open: Boolean = false,
    /** Says where the node is, or who runs it: kept out of the log, which people pass on when they ask for help. */
    val personal: Boolean = false,
    /** Makes sense of what [readCommand] was answered with, for a setting whose answer is not simply its value. */
    val readAnswer: ((String) -> Reading)? = null,
    /** Words for a value that [meanings] does not have. */
    private val inWordsElse: ((String) -> String)? = null,
    private val check: (String) -> String? = { null },
) {
    /** True for a setting that is simply on or off. */
    val isSwitch: Boolean get() = kind == FieldKind.CHOICE && choices == listOf("on", "off")

    /** A value of this setting in words. */
    fun inWords(value: String): String = meanings[value] ?: inWordsElse?.invoke(value) ?: if (kind == FieldKind.CHOICE) value.replaceFirstChar { it.uppercase() } else value

    /** A value of this setting as it may stand in the log. */
    fun forLog(value: String): String = when { kind == FieldKind.SECRET -> "(hidden)"; personal && value.isNotEmpty() -> "(left out of the log)"; else -> "“${inWords(value)}”" }

    /** The space after the name stays even when [value] is blank: without it the node does not know the command. */
    fun writeCommand(value: String): String = writePrefix + value

    /** Why [value] cannot be sent, or null if it can. */
    fun problemWith(value: String): String? {
        if (value.contains('\r') || value.contains('\n')) return "$label cannot contain a line break."
        if (kind == FieldKind.CHOICE && !open && choices.isNotEmpty() && value !in choices) {
            return "$label must be one of: ${choices.joinToString(", ")}."
        }
        if (kind == FieldKind.NUMBER) {
            val n = value.toDoubleOrNull() ?: return "$label must be a number."
            if ((min != null && n < min) || (max != null && n > max)) {
                return "$label must be between ${trim(min)} and ${trim(max)}."
            }
        }
        return check(value)
    }

    private fun trim(d: Double?): String = d?.let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() } ?: "?"
}

/** A suggested set of radio parameters for a region. */
class RadioPreset(val title: String, val radio: String)

object MeshCoreFields {
    private val onOff = listOf("on", "off")
    val bandwidths = listOf("7.8", "10.4", "15.6", "20.8", "31.25", "41.7", "62.5", "125", "250", "500")

    /** "910.5250244,62.5,7,5" as some nodes report it becomes "910.525,62.5,7,5". */
    fun normaliseRadio(value: String): String {
        val parts = value.split(',').map { it.trim() }
        if (parts.size != 4) return value.trim()
        fun number(s: String, decimals: Int): String {
            val d = s.toDoubleOrNull() ?: return s
            val text = "%.${decimals}f".format(java.util.Locale.US, d)
            // only zeros after the point say nothing: a spreading factor of 10 is not 1
            return if ('.' in text) text.trimEnd('0').trimEnd('.') else text
        }
        return listOf(number(parts[0], 3), number(parts[1], 2), number(parts[2], 0), number(parts[3], 0)).joinToString(",")
    }

    private fun checkRadio(value: String): String? {
        val parts = value.split(',')
        if (parts.size != 4) return "Radio must be four values: frequency, bandwidth, spreading factor, coding rate."
        val freq = parts[0].toDoubleOrNull()
        if (freq == null || freq < 150 || freq > 2500) return "Radio frequency must be in MHz, between 150 and 2500."
        if (parts[1] !in bandwidths) return "Radio bandwidth must be one of ${bandwidths.joinToString(", ")} kHz."
        val sf = parts[2].toIntOrNull()
        if (sf == null || sf !in 5..12) return "Spreading factor must be a whole number from 5 to 12."
        val cr = parts[3].toIntOrNull()
        if (cr == null || cr !in 5..8) return "Coding rate must be a whole number from 5 to 8."
        return null
    }

    private fun number(s: String): String = s.trim().removeSuffix("%").let { v ->
        v.toDoubleOrNull()?.let { d -> if (d == Math.floor(d) && !v.contains('e', true)) d.toLong().toString() else d.toString() } ?: v
    }

    private fun maxBytes(limit: Int, what: String): (String) -> String? =
        { if (it.toByteArray(Charsets.UTF_8).size > limit) "$what can be at most $limit bytes (emoji count for several)." else null }

    /** For intervals that are either off or at least [least]. */
    private fun zeroOr(least: Int, what: String): (String) -> String? =
        { v -> v.toDoubleOrNull()?.let { if (it != 0.0 && it < least) "$what must be 0, or $least or more." else null } }

    private const val IDENTITY = "Identity and location"
    private const val RADIO = "Radio"
    private const val ACCESS = "Access"
    private const val ROUTING = "Routing"
    private const val ADVERTS = "Adverts"

    /**
     * On or off, whatever comes after it: PowerSaving builds answer `get cad` with "on; channel busy: 5". Older firmware
     * takes a longer name it does not know for the shorter one it begins with, and answers that; it lacks the setting.
     */
    private fun onOrOff(answer: String): Reading = answer.trim().substringBefore(';').lowercase().let { if (it == "on" || it == "off") Reading.Value(it) else Reading.Unsupported }

    val all: List<ConfigField> = listOf(
        ConfigField("name", "Node name", IDENTITY, hint = "up to 23 bytes with a location, 31 without",
            check = maxBytes(31, "The node name")),
        ConfigField("lat", "Latitude (decimal degrees)", IDENTITY, FieldKind.NUMBER, min = -90.0, max = 90.0, normalise = ::number, personal = true),
        ConfigField("lon", "Longitude (decimal degrees)", IDENTITY, FieldKind.NUMBER, min = -180.0, max = 180.0, normalise = ::number, personal = true),
        ConfigField("owner.info", "Owner info", IDENTITY, hint = "use | for a new line", personal = true),

        ConfigField("radio", "Radio: MHz, kHz, SF, CR", RADIO, hint = "e.g. 910.525,62.5,7,5", rebootToApply = true,
            normalise = ::normaliseRadio, check = ::checkRadio),
        ConfigField("tx", "Transmit power (dBm)", RADIO, FieldKind.NUMBER, min = 1.0, max = 22.0, normalise = ::number,
            hint = "the radio chip's level; a 1 W board amplifies it further"),
        ConfigField("radio.rxgain", "Boosted receive gain", RADIO, FieldKind.CHOICE, onOff, readAnswer = ::onOrOff),

        ConfigField("password", "New admin password", ACCESS, FieldKind.SECRET, hint = "leave blank to keep the current one",
            readCommand = null, writePrefix = "password ", check = maxBytes(15, "The admin password")),
        ConfigField("guest.password", "Guest password", ACCESS, check = maxBytes(15, "The guest password")),
        ConfigField("ro.password", "Read-only password", ACCESS, roles = setOf(Role.REPEATER, Role.SENSOR),
            check = maxBytes(15, "The read-only password")),
        ConfigField("allow.read.only", "Allow read-only guests", ACCESS, FieldKind.CHOICE, onOff, roles = setOf(Role.ROOM_SERVER)),

        ConfigField("repeat", "Repeat packets", ROUTING, FieldKind.CHOICE, onOff),
        ConfigField("path.hash.mode", "Path hash size", ROUTING, FieldKind.CHOICE, listOf("0", "1", "2"),
            hint = PathHash.NOTE, meanings = mapOf("0" to "1 byte", "1" to "2 bytes", "2" to "3 bytes")),
        ConfigField("loop.detect", "Loop detection", ROUTING, FieldKind.CHOICE, listOf("off", "minimal", "moderate", "strict")),
        ConfigField("txdelay", "Flood retransmit delay factor", ROUTING, FieldKind.NUMBER, min = 0.0, max = 2.0, normalise = ::number),
        ConfigField("direct.txdelay", "Direct retransmit delay factor", ROUTING, FieldKind.NUMBER, min = 0.0, max = 2.0, normalise = ::number),
        ConfigField("rxdelay", "Receive delay base", ROUTING, FieldKind.NUMBER, min = 0.0, max = 20.0, normalise = ::number),
        ConfigField("af", "Airtime factor", ROUTING, FieldKind.NUMBER, min = 0.0, max = 9.0, normalise = ::number,
            hint = "1 ≈ 50% duty, 9 ≈ 10%"),
        ConfigField("int.thresh", "Interference threshold", ROUTING, FieldKind.NUMBER, normalise = ::number),
        ConfigField("cad", "Channel activity detection", ROUTING, FieldKind.CHOICE, onOff, readAnswer = ::onOrOff),
        ConfigField("agc.reset.interval", "AGC reset interval (s)", ROUTING, FieldKind.NUMBER, min = 0.0, max = 1020.0, normalise = ::number),
        ConfigField("multi.acks", "Multi-acks", ROUTING, FieldKind.CHOICE, listOf("0", "1"), meanings = mapOf("0" to "Off", "1" to "On")),
        ConfigField("flood.max", "Max hops, flood", ROUTING, FieldKind.NUMBER, min = 0.0, max = 64.0, normalise = ::number),
        ConfigField("flood.max.advert", "Max hops, flood adverts", ROUTING, FieldKind.NUMBER, min = 0.0, max = 64.0, normalise = ::number),
        ConfigField("flood.max.unscoped", "Max hops, unscoped flood", ROUTING, FieldKind.NUMBER, min = 0.0, max = 255.0, normalise = ::number),

        ConfigField("flood.advert.interval", "Flood advert interval (hours)", ADVERTS, FieldKind.NUMBER, min = 0.0, max = 168.0,
            normalise = ::number, hint = "3 to 168, or 0 to turn off", check = zeroOr(3, "The flood advert interval")),
        ConfigField("advert.interval", "Zero-hop advert interval (minutes)", ADVERTS, FieldKind.NUMBER, min = 0.0, max = 240.0,
            normalise = ::number, hint = "60 to 240, or 0 to turn off", check = zeroOr(60, "The zero-hop advert interval")),
        ConfigField("advert.loc", "Location in adverts", ADVERTS, FieldKind.CHOICE, listOf("none", "share", "prefs"),
            meanings = mapOf("none" to "Leave it out", "share" to "From the node's GPS", "prefs" to "The latitude and longitude set here")),
    ) + PowerFields.all

    fun byKey(key: String): ConfigField? = all.firstOrNull { it.key == key } ?: ObserverFields.all.firstOrNull { it.key == key } ?: conduit.firstOrNull { it.key == key }

    /** The settings of a node of [role], with an [observer]'s own after the radio, where setting one up goes next. */
    fun forNode(role: Role?, observer: List<ConfigField>): List<ConfigField> =
        forRole(role).let { all -> all.filter { it.section == IDENTITY || it.section == RADIO } + observer + all.filter { it.section != IDENTITY && it.section != RADIO } }

    /** Whether the setting [key] matters as things stand, given the [value] of each other one. */
    fun matters(key: String, value: (String) -> String?): Boolean = ObserverFields.matters(key, value) && PowerFields.matters(key, value) && !(key == PathHash.KEY && value(PATH_HASH_AUTO) == "on")

    fun forRole(role: Role?): List<ConfigField> = all.filter { it.roles == null || role == null || role in it.roles }

    /** A Conduit's switch for having its path hash size chosen by MeshOMatic's site. */
    const val PATH_HASH_AUTO = "path.hash.auto"

    /**
     * The settings of a MeshOMatic Conduit as the repeater it is. What makes it a Conduit is in a setup of its own: its region, its
     * Wi-Fi and its reporting. It takes on a new radio setting at once, can be turned down below 1 dBm because its suggested start on a board with
     * an amplifier is, never gives a GPS position away, and stays awake for its Wi-Fi, so there is no power to be saved.
     */
    val conduit: List<ConfigField> by lazy {
        forRole(Role.REPEATER).filter { it.section != PowerFields.SECTION }.flatMap { f -> when (f.key) {
            "radio" -> listOf(ConfigField("radio", f.label, RADIO, hint = f.hint, normalise = ::normaliseRadio, check = ::checkRadio))
            "tx" -> listOf(ConfigField("tx", f.label, RADIO, FieldKind.NUMBER, min = -9.0, max = 22.0, normalise = ::number, hint = "the radio chip's level; the board's amplifier, if it has one, adds to it"))
            "advert.loc" -> listOf(ConfigField("advert.loc", f.label, ADVERTS, FieldKind.CHOICE, listOf("none", "prefs"), meanings = mapOf("none" to "Leave it out", "prefs" to "The latitude and longitude set here")))
            PathHash.KEY -> listOf(ConfigField(PATH_HASH_AUTO, "Let MeshOMatic choose the path hash size", ROUTING, FieldKind.CHOICE, onOff, hint = "it goes by what the mesh around it uses. Off: the size you set here", readAnswer = ::onOrOff), f)
            else -> listOf(f)
        } }
    }

    /**
     * A snapshot of the community radio presets MeshCore's app server publishes (docs/radio_presets.md).
     * The list does not refresh itself: check a preset against your
     * local mesh before relying on it. Any other values can be typed in or carried in a saved file.
     */
    val presets = listOf(
        RadioPreset("Australia", "915.8,250,10,5"),
        RadioPreset("Australia (Narrow)", "916.575,62.5,7,7"),
        RadioPreset("Australia (Mid)", "915.075,125,9,5"),
        RadioPreset("Australia: SA, WA", "923.125,62.5,8,8"),
        RadioPreset("Australia: QLD", "923.125,62.5,8,5"),
        RadioPreset("Brazil", "923.125,62.5,8,8"),
        RadioPreset("Canada", "910.525,62.5,7,5"),
        RadioPreset("Costa Rica", "910.525,125,11,5"),
        RadioPreset("EU/UK (Narrow)", "869.618,62.5,8,8"),
        RadioPreset("Czech Republic (Narrow)", "869.432,62.5,7,5"),
        RadioPreset("EU 433MHz (Long Range)", "433.65,250,11,5"),
        RadioPreset("EU 433MHz (Narrow)", "433.65,62.5,8,8"),
        RadioPreset("Hungary", "869.618,62.5,7,5"),
        RadioPreset("Netherlands", "869.618,62.5,7,5"),
        RadioPreset("Netherlands (Limburg)", "869.618,62.5,8,8"),
        RadioPreset("New Zealand (Narrow)", "917.375,62.5,7,5"),
        RadioPreset("New Zealand (Gisborne)", "917.375,250,11,5"),
        RadioPreset("Portugal 433", "433.375,62.5,9,6"),
        RadioPreset("Portugal 868", "869.618,62.5,7,6"),
        RadioPreset("Slovakia", "869.618,62.5,7,5"),
        RadioPreset("Switzerland", "869.618,62.5,8,8"),
        RadioPreset("Thailand", "921,62.5,7,5"),
        RadioPreset("USA", "910.525,62.5,7,5"),
        RadioPreset("USA - Southern California", "927.875,62.5,7,5"),
        RadioPreset("Vietnam (Narrow)", "920.25,62.5,8,5"),
    )
}
