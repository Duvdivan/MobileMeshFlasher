package org.mobilemeshflasher.core.meshcore

import org.mobilemeshflasher.core.FlashException

/** What is known about the node on the other end of the cable. */
class NodeInfo(
    val firmware: String?,
    val board: String?,
    val role: Role?,
    val roleText: String?,
    val publicKey: String?,
    /** nRF52 boards only; null elsewhere or on firmware too old to report it. */
    val bootloader: String?,
)

/** One setting as last read from the node. */
sealed class Reading {
    /** [now] is what the node adds about how the setting is working out at the moment. */
    data class Value(val value: String, val now: String? = null) : Reading()
    /** This firmware does not have the setting. */
    object Unsupported : Reading()
    /** The node will not reveal it (passwords), or did not answer. */
    object Unknown : Reading()
}

/** The outcome of writing one setting. */
class WriteResult(val field: ConfigField, val value: String, val ok: Boolean, val message: String)

/** Reads and writes a node's settings through its command line. */
class NodeConfig(private val cli: MeshCli) {
    private var role: Role? = null

    private fun text(command: String): String? = (cli.send(command) as? MeshCli.Reply.Text)?.text

    private fun value(key: String): String? = (cli.get(key) as? MeshCli.Setting.Value)?.value

    fun info(): NodeInfo {
        val roleText = value("role")
        val role = when {
            roleText == null -> null
            "room" in roleText -> Role.ROOM_SERVER
            "sensor" in roleText -> Role.SENSOR
            "repeater" in roleText -> Role.REPEATER
            else -> null
        }
        this.role = role
        return NodeInfo(text("ver"), text("board"), role, roleText, value("public.key"), value("bootloader.ver"))
    }

    fun read(field: ConfigField): Reading {
        val command = field.readCommand ?: return Reading.Unknown
        field.readAnswer?.let { understand ->
            val answer = text(command) ?: return Reading.Unknown
            return if (unsupported(answer) || answer.startsWith("??") || "not found" in answer) Reading.Unsupported else understand(answer.removePrefix("> "))
        }
        if (command.startsWith("get ")) {
            return when (val r = cli.get(command.removePrefix("get "))) {
                is MeshCli.Setting.Value -> Reading.Value(field.normalise(r.value))
                MeshCli.Setting.Unsupported -> Reading.Unsupported
                is MeshCli.Setting.Problem -> if (unsupported(r.message)) Reading.Unsupported else Reading.Unknown
                MeshCli.Setting.NoAnswer -> Reading.Unknown
            }
        }
        // A bare command such as `powersaving` answers with the state itself.
        val answer = text(command) ?: return Reading.Unknown
        if (unsupported(answer)) return Reading.Unsupported
        return Reading.Value(field.normalise(answer.removePrefix("> ")))
    }

    private fun unsupported(message: String): Boolean {
        val m = message.lowercase()
        return "unknown" in m || "unsupported" in m || "not supported" in m
    }

    fun readAll(fields: List<ConfigField>, progress: (Int) -> Unit = {}): Map<String, Reading> {
        val out = linkedMapOf<String, Reading>()
        fields.forEachIndexed { i, f ->
            // a login for a broker that wants none is not asked about
            out[f.key] = if (ObserverFields.matters(f.key) { (out[it] as? Reading.Value)?.value } || f.key.endsWith(".preset")) read(f) else Reading.Unknown
            progress((i + 1) * 100 / fields.size)
        }
        // MeshCore's own room servers and sensors keep this setting but do nothing with it; in the PowerSaving builds they do
        val sleeps = role == null || role == Role.REPEATER || listOf(PowerFields.RECEIVER, PowerFields.REBOOT).any { out[it] is Reading.Value }
        if (!sleeps && PowerFields.MCU in out) out[PowerFields.MCU] = Reading.Unsupported
        return out
    }

    /** The further settings of observer firmware, with the brokers this build of it knows; none for any other firmware. */
    fun observerFields(): List<ConfigField> {
        if (cli.get(ObserverFields.PROBE) !is MeshCli.Setting.Value) return emptyList()
        val brokers = mutableListOf<String>()
        var from = 0
        while (true) {
            val page = text(if (from == 0) "get mqtt.presets" else "get mqtt.presets $from")
            if (page == null || unsupported(page) || page.startsWith("??") || page.startsWith("Err")) return ObserverFields.with(ObserverFields.fallback)
            val (names, next) = ObserverFields.parsePage(page)
            brokers += names
            if (next == null || next <= from) return ObserverFields.with(brokers.distinct())
            from = next
        }
    }

    /** How an observer's Wi-Fi and brokers are doing; null if it will not say. */
    fun observerStatus(): ObserverStatus? {
        // firmware before network cables were supported knows only the second of these
        val link = text("get link.status")?.takeUnless { unsupported(it) || it.startsWith("??") } ?: text("get wifi.status")?.takeUnless(::unsupported) ?: return null
        val status = ObserverStatus.parse(link, text("get mqtt.status"))
        return status.explained(status.struggling.mapNotNull { b -> text("get mqtt${b.slot}.diag")?.takeUnless { unsupported(it) || it.startsWith("??") }?.let { b.slot to it } }.toMap())
    }

    /**
     * The settings in [wanted] that differ from what the node holds in [current].
     * A blank secret means "leave it alone"; a setting the firmware lacks is skipped.
     */
    fun changes(wanted: Map<String, String>, current: Map<String, Reading>, fields: List<ConfigField>): List<Pair<ConfigField, String>> =
        changesBetween(wanted, current, fields)

    companion object {
        /** As [changes]; needs no connection, so a screen can preview what a write would send. */
        fun changesBetween(wanted: Map<String, String>, current: Map<String, Reading>, fields: List<ConfigField>): List<Pair<ConfigField, String>> =
            fields.mapNotNull { f ->
            val raw = wanted[f.key] ?: return@mapNotNull null
            if (!MeshCoreFields.matters(f.key) { wanted[it] ?: (current[it] as? Reading.Value)?.value }) return@mapNotNull null
            val value = f.normalise(raw)
            when (val now = current[f.key]) {
                Reading.Unsupported -> null
                is Reading.Value -> if (now.value == value) null else f to value
                else -> if (value.isEmpty()) null else f to value          // unreadable: only send what was typed
            }
        }

        /** The first reason any of [changes] cannot be sent, or null if all are valid. */
        fun problemIn(changes: List<Pair<ConfigField, String>>): String? {
            for ((f, v) in changes) {
                if (v.isEmpty() && f.kind != FieldKind.TEXT) return "${f.label} cannot be blank."
                if (v.isNotEmpty()) f.problemWith(v)?.let { return it }
            }
            return null
        }
    }

    /** Checks every change first; sends nothing if any is invalid. */
    fun write(changes: List<Pair<ConfigField, String>>, progress: (Int) -> Unit = {}): List<WriteResult> {
        problemIn(changes)?.let { why ->
            val (f, v) = changes.first { (f, v) -> (v.isEmpty() && f.kind != FieldKind.TEXT) || (v.isNotEmpty() && f.problemWith(v) != null) }
            return listOf(WriteResult(f, v, false, why))
        }
        return changes.sortedBy { (f, v) -> ObserverFields.writeOrder(f, v) }.mapIndexed { i, (f, v) ->
            val answer = text(f.writeCommand(v))
            progress((i + 1) * 100 / changes.size)
            val ok = answer != null && accepted(answer)
            WriteResult(f, v, ok, answer ?: "no answer")
        }
    }

    private fun accepted(answer: String): Boolean {
        val a = answer.lowercase()
        if (a.startsWith("err") || "unknown" in a || "invalid" in a || a.startsWith("??")) return false
        return a.startsWith("ok") || a.startsWith("password now") || a.startsWith("reboot.interval disabled") || a.startsWith("on") || a.startsWith("off") || a.startsWith(">")
    }

    /**
     * The node's private key as 128 hex characters, or null if it will not give it. Anyone holding it
     * can pose as the node, so callers must not log or save it.
     */
    fun privateKey(): String? = value("prv.key")?.trim()?.takeIf { IdentityKey.problemWith(it) == null }

    /**
     * Replaces the node's identity with [key] and returns the public key the node says it now has.
     * The node checks the key itself and keeps its old one if it refuses. Takes effect at the next restart.
     */
    fun setPrivateKey(key: String): String {
        val clean = IdentityKey.clean(key)
        IdentityKey.problemWith(clean)?.let { throw FlashException(it) }
        val answer = text("set prv.key $clean") ?: throw FlashException("The node did not answer, so its key is unchanged as far as this app can tell. Read the settings again to check its public key.")
        val a = answer.lowercase()
        return when {
            a.startsWith("ok") && "pubkey:" in a -> answer.substringAfterLast(':').trim()
            "bad key" in a -> throw FlashException("The node refused that key (“$answer”). It accepts only a valid key whose public key does not begin with 00 or FF. Its identity is unchanged.")
            "unknown" in a -> throw FlashException("This firmware cannot have its key set over the command line (“$answer”). Its identity is unchanged.")
            else -> throw FlashException("The node answered “$answer”, which is not a confirmation. Read the settings again to check its public key.")
        }
    }

    /** Sets the node's clock to [epochSeconds]. Returns the node's answer. */
    fun setClock(epochSeconds: Long): String? = text("time $epochSeconds")

    fun advert(): String? = text("advert")

    fun reboot() = cli.sendBlind("reboot")
}
