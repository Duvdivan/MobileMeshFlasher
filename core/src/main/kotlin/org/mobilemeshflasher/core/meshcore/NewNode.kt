package org.mobilemeshflasher.core.meshcore

import org.mobilemeshflasher.core.generatedFirstNames

/**
 * Tells a node that nobody has set up yet from one that is in use. Such a node is on the radio settings, the name and
 * the admin password its firmware came with, and the password is the same on every one of them.
 */
object NewNode {
    /** The admin password every MeshCore repeater, room server and sensor starts with (ADMIN_PASSWORD in its source). */
    const val FIRST_PASSWORD = "password"

    /** The key of the setting for it. */
    const val PASSWORD = "password"

    /** Whether [readings] are those of a node that still has the name it started with. */
    fun looksNew(readings: Map<String, Reading>): Boolean = (readings["name"] as? Reading.Value)?.value.let { it != null && (it.isBlank() || it in generatedFirstNames) }

    const val PRESET_TITLE = "First, its radio settings"

    fun presetAdvice(radio: String?): String {
        val now = radio?.split(',')?.takeIf { it.size == 4 }?.let { (mhz, khz, sf, cr) -> " ($mhz MHz, $khz kHz, SF$sf, CR$cr)" }.orEmpty()
        return "This node is new, so it is still on the radio settings its firmware came with$now. Nodes only hear each other when these are the same, so pick the ones your local mesh uses."
    }

    /** A node never says what its password is, so this goes by what the app has seen and done. */
    const val PASSWORD_ADVICE = "As far as this app can tell, it is still “$FIRST_PASSWORD”, which every new node starts with. Anyone on the mesh can log in with that and change this node."
}
