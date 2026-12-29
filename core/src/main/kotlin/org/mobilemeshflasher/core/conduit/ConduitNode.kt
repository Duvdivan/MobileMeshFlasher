package org.mobilemeshflasher.core.conduit

import org.mobilemeshflasher.core.Clock
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.SerialLink
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.RegionCode
import org.mobilemeshflasher.core.nrf.MiniJson

/** What a Conduit says it is, in answer to `info`; [fault] is what is wrong with the board, if it reports anything. */
class ConduitInfo(val hardware: String, val version: String, val channel: String, val fault: String? = null)

/** What is set on a Conduit. The passwords are never read; null leaves them as they are. */
data class ConduitSetup(
    val name: String = "",
    val region: String = "",
    val radio: String = "",
    val dutyPercent: Int? = null,
    val power: Int? = null,
    val network: String = "",
    val networkPassword: String? = null,
    val password: String? = null,
    val latitude: String = "",
    val longitude: String = "",
) {
    /** The first reason this cannot be written, or null. The limits are those of the firmware, which cuts longer values short without a word. */
    fun problem(board: ConduitBoard?): String? {
        fun size(s: String) = s.toByteArray(Charsets.UTF_8).size
        return when {
            name.isBlank() -> "Give it a name."
            size(name) > 31 -> "The name can be at most 31 bytes (emoji count for several)."
            region.isBlank() -> "Fill in the region code: the three letters of the nearest airport, such as DEN, or your area's own code."
            RegionCode.problemWith(region) != null -> RegionCode.problemWith(region)
            network.isBlank() -> "Fill in the name of the Wi-Fi network. A Conduit needs one."
            size(network) > 31 -> "The Wi-Fi name can be at most 31 bytes."
            networkPassword != null && networkPassword.isNotEmpty() && size(networkPassword) !in 8..63 -> "The Wi-Fi password must be 8 to 63 characters long, or empty for an open network."
            password != null && size(password) !in 1..15 -> "The admin password must be 1 to 15 characters long."
            password == FIRST_PASSWORD -> "“$FIRST_PASSWORD” is the password every new Conduit has. Choose another."
            power != null && board != null && power !in board.power -> "The transmit power for this board must be from ${board.power.first} to ${board.power.last}."
            else -> MeshCoreFields.byKey("radio")!!.let { f -> f.problemWith(f.normalise(radio)) } ?: place()
        }
    }

    private fun place(): String? {
        if (latitude.isBlank() && longitude.isBlank()) return null
        val lat = latitude.toDoubleOrNull(); val lon = longitude.toDoubleOrNull()
        return if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) "The place needs both a latitude and a longitude, in decimal degrees; or leave both empty." else null
    }

    companion object {
        /** The admin password of a new Conduit (ADMIN_PASSWORD in its build settings). */
        const val FIRST_PASSWORD = "changeme"
    }
}

/** How a Conduit's Wi-Fi is doing. */
sealed class ConduitWifi {
    class Joined(val address: String?) : ConduitWifi()
    object Trying : ConduitWifi()
    class Refused(val why: String) : ConduitWifi()
}

/** Talks to a Conduit over USB, in the text commands its firmware shares with MeshCore's repeaters and those of its own. */
class ConduitNode(private val link: SerialLink, private val clock: Clock = Clock.System) {
    /** The code its owner enters on MeshOMatic to claim it, once the board has said it; it does when it makes a new one. */
    var code: String? = null
        private set
    private var told = StringBuilder()
    private val cli = MeshCli(link, clock, ::hear)

    /** Everything the board prints goes by here, asked for or not. */
    private fun hear(text: String) {
        told.append(text)
        CODE.findAll(told).lastOrNull()?.let { code = it.groupValues[1] }
        if (told.length > 8192) told = StringBuilder(told.takeLast(2048))
    }

    private fun ask(command: String, timeoutMs: Long? = null): String? = (cli.send(command, timeoutMs) as? MeshCli.Reply.Text)?.text
    private fun get(key: String): String? = (cli.get(key) as? MeshCli.Setting.Value)?.value

    /**
     * Waits up to [waitMs] for a Conduit to answer. A new one lays out its storage first, which can take it half a minute.
     * What it prints meanwhile is listened to: its code comes then, and only once. Null if something else, or nothing, answers.
     */
    fun await(waitMs: Long): ConduitInfo? {
        val deadline = clock.now() + waitMs
        while (true) {
            told = StringBuilder(told.takeLast(200))
            val reply = ask("info", 1500)
            INFO.find(told)?.let { m ->
                val said = try { MiniJson.parse(m.value) as? Map<*, *> } catch (_: FlashException) { null }
                if (said != null) return ConduitInfo(said["hw_tag"] as? String ?: "", said["fw_version"] as? String ?: "", said["fw_channel"] as? String ?: "", faultIn(said))
            }
            if (reply != null && "OK - info" !in reply) return null                    // a command line, but not a Conduit's
            if (clock.now() >= deadline) return null
        }
    }

    private fun faultIn(said: Map<*, *>): String? = when {
        said["fs"] == "failed" -> "It could not set up its storage, so it does not transmit and forgets its settings at every restart. Unplug it, from its battery too, for ten seconds, and install it again. If it says so once more, the board's memory is failing."
        said["radio_ok"] == false -> "Its radio did not start, so it can neither hear nor transmit. The firmware may be for another board, or the radio is faulty."
        else -> null
    }

    /**
     * As [await], for the first start after it was installed. It says its code around the time it starts to answer, once only and
     * with no way to ask for it again, so this stays a little longer if it has yet to come.
     */
    fun awaitFirstStart(waitMs: Long): ConduitInfo? {
        val info = await(waitMs) ?: return null
        val until = clock.now() + 10_000
        val buffer = ByteArray(1024)
        while (code == null && clock.now() < until) { val n = link.read(buffer, 100); if (n > 0) hear(String(buffer, 0, n, Charsets.UTF_8)) }
        return info
    }

    fun read(): ConduitSetup = ConduitSetup(
        name = get("name").orEmpty(), region = regionIn(get("mqtt.iata")),
        radio = MeshCoreFields.normaliseRadio(get("radio").orEmpty()), power = get("tx")?.toIntOrNull(), network = get("wifi.ssid").orEmpty().let { if (it.startsWith("(")) "" else it },
        latitude = place("lat"), longitude = place("lon"),
    )
    private fun place(key: String) = get(key)?.toDoubleOrNull()?.takeIf { it != 0.0 }?.toString().orEmpty()

    fun publicKey(): String? = get("public.key")

    /** What the last [write] has sent, by name. */
    private val sent = mutableListOf<String>()

    /** Sends one command, which has to be answered with OK. [what] names it in a message, since the command can hold a secret. */
    private fun set(what: String, command: String) {
        val reply = ask(command, 15_000) ?: throw FlashException("The Conduit did not answer when its $what was set. Check the cable, then write again.")
        if (reply.startsWith("OK") || reply.startsWith("password now")) { sent += what; return }
        // people post these messages: they never hold what was sent, nor anything the node holds
        val why = reply.takeIf { what in OPEN && REFUSAL.containsMatchIn(it) }
        throw FlashException("The Conduit did not take its $what${if (why == null) "" else ": “$why”"}.")
    }

    /**
     * Writes [w], all but the Wi-Fi, and reads it back. [now] is the time in
     * seconds since 1970. [step] is told what is being done. Of one that has been set up before, [held] is what it has:
     * only what differs is sent, since some of it has a Conduit start its connections over. Returns the names of what was sent.
     */
    fun write(w: ConduitSetup, now: Long, held: ConduitSetup? = null, step: (String) -> Unit = {}): List<String> {
        sent.clear()
        val radio = MeshCoreFields.normaliseRadio(w.radio)
        step("Radio and region")
        if (w.region != held?.region) set("region code", "set mqtt.iata ${w.region}")
        if (radio != held?.radio) set("radio settings", "set radio $radio")
        w.dutyPercent?.let { set("transmit time limit", "set dutycycle $it") }
        w.power?.takeIf { it != held?.power }?.let { set("transmit power", "set tx $it") }
        step("Name and password")
        if (w.name != held?.name) set("name", "set name ${w.name}")
        w.password?.let { set("admin password", "password $it") }
        if (held == null) set("reporting of what it sends", "set mqtt.tx on")
        if (w.latitude.isNotBlank() && !(near(held?.latitude.orEmpty(), w.latitude) && near(held?.longitude.orEmpty(), w.longitude))) { set("latitude", "set lat ${w.latitude}"); set("longitude", "set lon ${w.longitude}") }
        ask("time $now")                                                               // it never sets its clock back, and has its own time once online: no answer matters
        step("Reading it back")
        val got = read()
        val wrong = listOfNotNull("name".takeIf { got.name != w.name }, "region code".takeIf { got.region != w.region }, "radio settings".takeIf { got.radio != radio },
            "transmit power".takeIf { w.power != null && got.power != w.power },
            "place".takeIf { w.latitude.isNotBlank() && !(near(got.latitude, w.latitude) && near(got.longitude, w.longitude)) })
        if (wrong.isNotEmpty()) throw FlashException("The Conduit does not have what it was sent: ${wrong.joinToString(", ")}. Write again.")
        return sent.toList()
    }

    /** It keeps places in more digits than it prints. */
    private fun near(a: String, b: String) = Math.abs((a.toDoubleOrNull() ?: 0.0) - (b.toDoubleOrNull() ?: 0.0)) < 0.0001

    /** Gives it the network of [w] and has it join. For one that is not on a network yet; one that is takes it up with a restart, see [giveWifi]. */
    fun join(w: ConduitSetup) { giveWifi(w); rejoin() }

    /**
     * Gives it the network of [w], to use from its next start. On a real board that was online already, having it change networks
     * as it ran was followed within seconds by the board leaving USB (2026-12-28).
     */
    fun giveWifi(w: ConduitSetup) {
        set("Wi-Fi name", "set wifi.ssid ${w.network}")
        w.networkPassword?.let { set("Wi-Fi password", "set wifi.pwd $it") }
        if (get("wifi.ssid") != w.network) throw FlashException("The Conduit does not have the Wi-Fi name it was sent. Write again.")
    }

    private fun rejoin() = set("Wi-Fi connection", "wifi.reconnect")

    fun wifi(): ConduitWifi {
        val said = get("wifi.status").orEmpty()
        val reason = Regex("""reason:? (\d+)""").find(said)?.groupValues?.get(1)?.toInt()
        return when {
            said.startsWith("connected") -> ConduitWifi.Joined(Regex("""IP: ([\d.]+)""").find(said)?.groupValues?.get(1))
            said.startsWith("no_ssid") || reason in NO_NETWORK -> ConduitWifi.Refused("It cannot find that Wi-Fi network. It only uses 2.4\u00A0GHz ones. Check the name.")
            said.startsWith("connect_failed") || reason in NOT_LET_IN -> ConduitWifi.Refused("The Wi-Fi network did not let it in. Check the password.")
            else -> ConduitWifi.Trying
        }
    }

    /** Waits for it to be on Wi-Fi. The same refusal twice running is believed; a single one can be left over from before. */
    fun awaitWifi(waitMs: Long = 45_000): ConduitWifi {
        val start = clock.now()
        var last: String? = null
        var nudged = false
        while (clock.now() - start < waitMs) {
            clock.sleep(2000)
            when (val now = wifi()) {
                is ConduitWifi.Joined -> return now
                is ConduitWifi.Refused -> { if (now.why == last) return now; last = now.why }
                ConduitWifi.Trying -> last = null
            }
            if (!nudged && clock.now() - start > 30_000) { nudged = true; rejoin() }
        }
        return last?.let { ConduitWifi.Refused(it) } ?: ConduitWifi.Trying
    }

    fun restart() = cli.sendBlind("reboot")

    /** Why it last started, in its own words: "Reset: Brownout; Shutdown: Unknown". Null if it will not say. */
    fun whyStarted(): String? = get("pwrmgt.bootreason")?.trim()?.ifEmpty { null }

    companion object {
        /** The region code in what a Conduit answers when asked for it; empty if it has yet to be given one, and so to be set up. */
        fun regionIn(answer: String?): String = answer.orEmpty().trim().let { if (it.startsWith("(") || it == "XXX") "" else it }

        private val CODE = Regex("""pairing code: ([A-Z0-9]{6})\b""")
        private val INFO = Regex("""\{"hw_tag":[^\r\n]*\}""")
        /** The settings whose refusals can be quoted without telling who, where or how to get in. */
        private val OPEN = setOf("radio settings", "transmit time limit", "transmit power", "reporting of what it sends", "Wi-Fi connection")
        private val REFUSAL = Regex("""^\(?(err|unknown|\?\?)""", RegexOption.IGNORE_CASE)
        // the radio's reasons for not being connected (esp_wifi_types.h) that mean the name, or the password, is wrong
        private val NO_NETWORK = setOf(39, 201)
        private val NOT_LET_IN = setOf(2, 15, 202, 204)
    }
}
