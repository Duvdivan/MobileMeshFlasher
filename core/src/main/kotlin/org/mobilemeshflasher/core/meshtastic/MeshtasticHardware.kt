package org.mobilemeshflasher.core.meshtastic

import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.MeshtasticTarget
import org.mobilemeshflasher.core.generatedMeshtasticTargets

/** Turns what Meshtastic firmware reports about itself into the boards in this app's list. */
object MeshtasticHardware {
    val targets: List<MeshtasticTarget> = generatedMeshtasticTargets

    /**
     * What a report points at. [exact] is true when the firmware named its own build, which belongs to
     * one board model; false when only the hardware model number matched, which a few boards share.
     */
    class Finding(val exact: Boolean, val targets: List<MeshtasticTarget>) {
        val boards: List<Board> = targets.mapNotNull { it.boardId }.distinct().mapNotNull { Boards.byId(it) }
    }

    /** Build names carry these endings for a different screen interface on the same board. */
    private val interfaceEndings = listOf("-tft", "_tft", "-inkhud", "_inkhud")

    fun find(info: MeshtasticInfo): Finding {
        val env = info.pioEnv?.trim().orEmpty()
        if (env.isNotEmpty()) {
            val names = listOf(env) + interfaceEndings.filter { env.endsWith(it, ignoreCase = true) }.map { env.dropLast(it.length) }
            for (name in names) {
                val hit = targets.filter { it.target.equals(name, ignoreCase = true) }
                if (hit.isNotEmpty()) return Finding(true, hit)
            }
        }
        // 0 is "not set" and 255 is "private hardware": neither names a board
        val model = info.hwModel?.takeIf { it != 0 && it != 255 } ?: return Finding(false, emptyList())
        return Finding(false, targets.filter { it.hwModel == model })
    }

    /** The project's name for the hardware the firmware was built for, such as "RAK3401"; null if it does not say. */
    fun modelOf(info: MeshtasticInfo): String? = find(info).targets.map { it.slug }.distinct().singleOrNull()

    /** The finding as one sentence, for the person holding the board. */
    fun describe(info: MeshtasticInfo): String {
        val found = find(info)
        val version = info.firmwareVersion?.let { " $it" }.orEmpty()
        val names = found.targets.map { it.name }.distinct()
        val what = when {
            names.isEmpty() && info.pioEnv != null -> "built as “${info.pioEnv}”, which is not in Meshtastic's device list"
            names.isEmpty() -> "but did not say which board it was built for"
            found.exact -> "built for the ${names.joinToString(" / ")}"
            names.size == 1 -> "and reports the hardware model of the ${names.single()}"
            else -> "and reports a hardware model shared by: ${names.joinToString(", ")}"
        }
        return "The board is running Meshtastic$version, $what."
    }
}
