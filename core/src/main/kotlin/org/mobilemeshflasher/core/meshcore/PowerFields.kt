package org.mobilemeshflasher.core.meshcore

/**
 * What a node can do to save power. `powersaving` and the GPS timer are MeshCore's own; the rest is from the
 * PowerSaving builds (EasySkyMesh, IoTThinks/MeshCore), whose commands and limits these follow: CommonRadioPrefs.cpp,
 * CommonGpsPrefs.cpp, radiolib/RXPowerSavingCLI.cpp and docs/battery_control.md, as of PowerSaving 19.
 *
 * Firmware without one of these can still answer the question, with something else: older MeshCore takes
 * `get radio.rxps` for `get radio` and gives the frequency. So each answer is only believed if it has the right form.
 */
object PowerFields {
    const val SECTION = "Power"
    const val MCU = "powersaving"
    const val RECEIVER = "radio.rxps"
    const val GPS = "gps"
    const val GPS_PERIOD = "gps.period"
    const val GPS_SEARCH = "gps.firstfix"
    const val BATTERY = "batcontrol"
    const val REBOOT = "reboot.interval"

    private val onOff = listOf("on", "off")

    private fun onOrOff(answer: String): Reading = when (val word = answer.trim().substringBefore(',').substringBefore(' ').lowercase()) {
        "on", "off" -> Reading.Value(word, answer.substringAfter(',', "").trim().ifEmpty { null })
        else -> Reading.Unsupported
    }

    /** "on, inactive (MCU power saving off), 0 gated sleeps", "on, 412 gated sleeps" or "on, waiting for first bypass". */
    private fun readAmplifierRest(answer: String): Reading {
        val state = onOrOff(answer) as? Reading.Value ?: return Reading.Unsupported
        val why = Regex("""inactive \((.*?)\)""").find(answer)?.groupValues?.get(1)
        val times = Regex("""(\d+) gated sleeps""").find(answer)?.groupValues?.get(1)
        return Reading.Value(state.value, when { why != null -> "not doing anything, because " + (whyNot[why] ?: "the firmware says: $why"); times != null -> "it has rested $times times since the last start"; else -> state.now })
    }

    /** The firmware's reasons, in words that match the settings on the screen. */
    private val whyNot = mapOf("LNA off" to "the amplifier is off", "MCU power saving off" to "“Sleep between packets” is off", "RXPS not armed" to "the receiver is not sleeping")

    /** "on, waiting, 9 sats 40m ago, periodic (86400s), wake in 23h 10m". Releases before 19 word it differently, and are quoted as they are. */
    private fun readGps(answer: String): Reading {
        val state = onOrOff(answer) as? Reading.Value ?: return Reading.Unsupported
        if (state.value == "off" || state.now == null) return Reading.Value(state.value)
        val parts = state.now.split(", ")
        val does = when (parts[0]) { "active" -> "awake"; "waiting" -> "asleep"; "off(hw)" -> "switched off by the switch on the board"; "inactive" -> "not running"; else -> return state }
        val found = parts.getOrNull(1)?.let { fix -> Regex("""(\d+) sats (\w+) ago""").matchEntire(fix)?.destructured?.let { (n, ago) -> "last position $ago ago, from $n satellites" } ?: "no position yet".takeIf { fix == "no fix" } }
        val next = parts.lastOrNull()?.let { n -> when { n.startsWith("wake in ") -> "wakes in " + n.removePrefix("wake in "); n.startsWith("sleep in ") -> "gives up in " + n.removePrefix("sleep in "); else -> null } }
        return Reading.Value("on", listOfNotNull(does, found, next).joinToString("; "))
    }

    // ---- the receiver's sleep ----------------------------------------------------------------------------

    /** The settings that go by a name, and the level each stands for. All of them allow for senders with a short preamble. */
    private val named = mapOf("conservative" to 3, "balanced" to 6, "max" to 8, "overdrive" to 9, "riskyWorkingMax" to 10)

    /** What each way of sleeping means, for the list to pick from. */
    val receiverModes: Map<String, String> = linkedMapOf(
        "off" to "Off: always listening", "conservative" to "Light", "balanced" to "Balanced (recommended)", "max" to "Most that is safe",
        "overdrive" to "Overdrive", "riskyWorkingMax" to "Risky: loses some packets",
    )

    fun aboutReceiverMode(mode: String): String = when (mode) {
        "off" -> "The receiver never sleeps. Uses the most power."
        "conservative" -> "Short naps, with plenty in hand for weak signals."
        "balanced" -> "What EasySkyMesh sets on a fresh install."
        "max" -> "The longest naps that still keep to the radio chip's own timing rules."
        "overdrive" -> "Past the radio chip's timing rules. Its author measured no lost packets; your radio may differ."
        "riskyWorkingMax" -> "Loses about 2 packets in 100, by its author's own measurements."
        else -> ""
    }

    val levels = 1..10

    /** A receiver setting taken apart: a name, a level with the preamble it counts on, or two times. */
    sealed class Receiver {
        data class Mode(val name: String) : Receiver()
        /** [preamble] is 16 or 32 symbols, or null to go by the spreading factor. */
        data class Level(val level: Int, val preamble: Int?) : Receiver()
        /** Microseconds of listening and of sleep, in turn. */
        data class Times(val listenUs: Long, val sleepUs: Long) : Receiver()

        /** As `set radio.rxps` takes it. */
        fun command(): String = when (this) {
            is Mode -> name
            is Level -> "level $level" + (preamble?.let { " preamble $it" } ?: "")
            is Times -> "$listenUs $sleepUs"
        }

        companion object {
            fun parse(text: String): Receiver? {
                val t = text.trim()
                if (t in receiverModes) return Mode(t)
                if (t == "on") return Mode("conservative")
                Regex("""level (\d+)(?: preamble (16|32))?""").matchEntire(t)?.let { m ->
                    val level = m.groupValues[1].toInt()
                    return if (level in levels) Level(level, m.groupValues[2].toIntOrNull()) else null
                }
                val times = Regex("""(\d+) (\d+)""").matchEntire(t)?.destructured ?: return null
                val (listen, sleep) = times
                return Times(listen.toLongOrNull() ?: return null, sleep.toLongOrNull() ?: return null)
            }
        }
    }

    /** "desired=on,effective=armed,supported=yes,…,level=6,catch=10.2,preamble=16,rx=33600,sleep=94900", or before release 17 "on,65625,60000". */
    internal fun readReceiver(answer: String): Reading {
        val old = Regex("""(on|off),(\d+),(\d+)""").matchEntire(answer.trim())
        if (old != null) {
            val (state, listen, sleep) = old.destructured
            return Reading.Value(if (state == "off") "off" else "$listen $sleep", if (state == "off") null else share(listen.toLong(), sleep.toLong()))
        }
        val parts = answer.split(',').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
        val wanted = parts["desired"] ?: return Reading.Unsupported
        if (parts["supported"] == "no") return Reading.Unsupported
        val level = parts["level"]?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0
        val preamble = parts["preamble"]?.toIntOrNull() ?: 0
        val listen = parts["rx"]?.toLongOrNull() ?: 0
        val sleep = parts["sleep"]?.toLongOrNull() ?: 0
        val name = named.entries.firstOrNull { it.value == level }?.key
        val value = when {
            wanted != "on" -> "off"
            level == 0 -> Receiver.Times(listen, sleep).command()
            preamble == 16 && name != null -> name
            else -> Receiver.Level(level, preamble.takeIf { it == 16 || it == 32 }).command()
        }
        val now = when {
            wanted != "on" -> null
            parts["effective"] == "armed" -> share(parts["erx"]?.toLongOrNull() ?: listen, parts["eslp"]?.toLongOrNull() ?: sleep)
            parts["err"].let { it != null && it != "0" } -> "it is listening all the time: these radio settings leave no room for sleep (error ${parts["err"]})"
            else -> "it is listening all the time for the moment"
        }
        return Reading.Value(value, now)
    }

    private fun share(listenUs: Long, sleepUs: Long): String? =
        if (listenUs <= 0 || sleepUs <= 0) null else "asleep ${sleepUs * 100 / (listenUs + sleepUs)}% of the time: listens ${ms(listenUs)}, sleeps ${ms(sleepUs)}"

    private fun receiverInWords(value: String): String = when (val r = Receiver.parse(value)) {
        is Receiver.Level -> "Level ${r.level}" + (r.preamble?.let { ", for a $it-symbol preamble" } ?: "")
        is Receiver.Times -> "Listens ${exactMs(r.listenUs)}, sleeps ${exactMs(r.sleepUs)}"
        else -> value
    }

    private fun exactMs(us: Long): String = "%.3f".format(java.util.Locale.US, us / 1000.0).trimEnd('0').trimEnd('.') + " ms"

    private fun ms(us: Long): String = if (us >= 10_000) "${(us + 500) / 1000} ms" else "%.1f ms".format(java.util.Locale.US, us / 1000.0)

    private fun checkReceiver(value: String): String? = when (val r = Receiver.parse(value)) {
        null -> "Receiver sleep must be one of the listed settings, a level from 1 to 10, or two times."
        is Receiver.Times -> if (r.listenUs in 1000..30_000_000 && r.sleepUs in 1000..30_000_000) null else "The listening and sleeping times must each be between 1 and 30,000 ms."
        else -> null
    }

    // ---- times -------------------------------------------------------------------------------------------

    private val seconds = Regex("""(\d+)\s*(?:\(.*\))?""")

    private fun readSeconds(answer: String): Reading = seconds.matchEntire(answer.trim())?.let { Reading.Value(it.groupValues[1]) } ?: Reading.Unsupported

    /** 5400 as "1 h 30 min". */
    fun duration(s: Long): String {
        val parts = listOf(s / 86400 to if (s / 86400 == 1L) "day" else "days", s % 86400 / 3600 to "h", s % 3600 / 60 to "min", s % 60 to "s")
        return parts.filter { it.first > 0 }.joinToString(" ") { "${it.first} ${it.second}" }.ifEmpty { "0 s" }
    }

    private fun every(vararg s: Long): Map<String, String> = s.associate { v -> "$v" to when (v) { 0L -> "Always on"; 3600L -> "Every hour"; 86400L -> "Every day"; else -> "Every ${duration(v)}" } }

    // ---- the battery -------------------------------------------------------------------------------------

    /** "batt:4012 mV, fwd control: off" or "batt:4012 mV, fwd:on (suspend <3300, resume >=3500 mV)". */
    internal fun readBattery(answer: String): Reading {
        val volts = Regex("""batt:(\d+) mV""").find(answer)?.groupValues?.get(1)?.toIntOrNull() ?: return Reading.Unsupported
        val limits = Regex("""suspend <(\d+), resume >=(\d+)""").find(answer)?.destructured?.let { (low, high) -> "$low $high" }
        val battery = if (volts == 0) "this board does not measure its battery" else "the battery is at ${volts(volts)}"
        return Reading.Value(limits ?: "off", battery + when { limits == null -> ""; "SUSPENDED" in answer -> ", and it has stopped repeating"; else -> ", and it is repeating" })
    }

    fun volts(mv: Int): String = "%.2f V".format(java.util.Locale.US, mv / 1000.0)

    private fun checkBattery(value: String): String? {
        if (value == "off") return null
        val (low, high) = value.split(' ').map { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return "Give both voltages."
        return when {
            low == null || high == null -> "Give both voltages."
            low < 1000 || high > 30_000 -> "The voltages must be between 1 and 30 V."
            high <= low -> "It has to start again at a higher voltage than it stops at."
            else -> null
        }
    }

    // ---- the settings ------------------------------------------------------------------------------------

    val all: List<ConfigField> = listOf(
        ConfigField(MCU, "Sleep between packets", SECTION, FieldKind.CHOICE, onOff, hint = "the processor sleeps whenever it has nothing to do. The other settings here need it on",
            readCommand = MCU, writePrefix = "$MCU ", readAnswer = ::onOrOff),
        ConfigField(RECEIVER, "Receiver sleep", SECTION, FieldKind.CHOICE, receiverModes.keys.toList(), meanings = receiverModes, open = true, readAnswer = ::readReceiver, check = ::checkReceiver, inWordsElse = ::receiverInWords),
        ConfigField("radio.fem.rxgain", "Receive amplifier", SECTION, FieldKind.CHOICE, onOff, readAnswer = ::onOrOff,
            hint = "the extra amplifier some boards have, such as the Heltec V4.3. It hears weaker signals and uses more power"),
        ConfigField("radio.fem.rxps", "Rest the amplifier too", SECTION, FieldKind.CHOICE, onOff, readAnswer = ::readAmplifierRest,
            hint = "switches the amplifier off while the receiver sleeps"),
        ConfigField(GPS, "GPS", SECTION, FieldKind.CHOICE, onOff, hint = "keeps the node's clock right, and finds its place", readCommand = "gps", writePrefix = "gps ", readAnswer = ::readGps),
        ConfigField(GPS_PERIOD, "GPS wakes up", SECTION, FieldKind.CHOICE, listOf("0", "300", "900", "1800", "3600", "10800", "21600", "43200", "86400", "172800", "604800"),
            hint = "it sleeps as soon as it has found its position, until the next time", meanings = every(0, 300, 900, 1800, 3600, 10800, 21600, 43200, 86400, 172800, 604800), open = true,
            readCommand = "gps period", writePrefix = "gps period ", readAnswer = ::readSeconds, inWordsElse = { v -> v.toLongOrNull()?.let { "Every ${duration(it)}" } ?: v }),
        ConfigField(GPS_SEARCH, "First search gives up after", SECTION, FieldKind.CHOICE, listOf("0", "300", "600", "1800", "3600", "7200", "21600", "86400"),
            hint = "after a restart, before it has ever found its position. It then sleeps and tries again", open = true,
            meanings = mapOf("0" to "Never") + listOf(300L, 600L, 1800L, 3600L, 7200L, 21600L, 86400L).associate { "$it" to duration(it) },
            readCommand = "gps firstfix", writePrefix = "gps firstfix ", readAnswer = ::readSeconds, inWordsElse = { v -> v.toLongOrNull()?.let(::duration) ?: v }),
        ConfigField(BATTERY, "Low-battery cutoff", SECTION, readCommand = BATTERY, writePrefix = "$BATTERY ", readAnswer = ::readBattery, check = ::checkBattery,
            inWordsElse = { v -> v.split(' ').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 }?.let { (low, high) -> "Stops repeating below ${volts(low)}, starts again at ${volts(high)}" } ?: v.replaceFirstChar { it.uppercase() } }),
        ConfigField(REBOOT, "Restart by itself every (hours)", SECTION, FieldKind.NUMBER, min = 0.0, max = 255.0, hint = "0 for never. Clears up a receiver that has gone deaf",
            normalise = { it.trim() }, readAnswer = { a -> if (a.trim() == "disabled") Reading.Value("0") else a.trim().toIntOrNull()?.let { Reading.Value("$it") } ?: Reading.Unsupported },
            check = { v -> if (v.toIntOrNull() == null) "It must be a whole number of hours." else null }),
    )

    /**
     * Whether the setting [key] matters as things stand, given the [value] of each other one. The GPS timer only does
     * with the GPS on, and setting it would switch the GPS on.
     */
    fun matters(key: String, value: (String) -> String?): Boolean = when (key) {
        GPS_PERIOD -> value(GPS) == "on"
        GPS_SEARCH -> value(GPS) == "on" && value(GPS_PERIOD).let { it != null && it != "0" }
        else -> true
    }

    /**
     * What to tell the person after [key] was set and the node said [answer]. ESP32 boards let their serial port go
     * to sleep with everything else, and then seem dead over USB.
     */
    fun remark(key: String, answer: String): String? {
        val wait = Regex("""[Aa]fter (\d+) minutes""").find(answer)?.groupValues?.get(1)
        if (key != MCU || !answer.startsWith("on") || wait == null) return null
        return "This board now goes to sleep $wait minutes after each start, and its USB port may stop answering with it. To reach its settings over USB again, press RESET and connect within $wait minutes."
    }
}
