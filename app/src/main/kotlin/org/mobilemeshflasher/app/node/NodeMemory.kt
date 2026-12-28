package org.mobilemeshflasher.app.node

import android.content.Context

/**
 * What the app remembers about single nodes, by public key: that a new one was seen on its first admin password, which
 * no node will say, and that its radio settings have been asked about. It is kept on the phone only.
 */
class NodeMemory(context: Context) {
    private val store = context.getSharedPreferences("nodes", Context.MODE_PRIVATE)
    private fun at(key: String, what: String) = "${key.uppercase().take(16)}.$what"

    fun presetAsked(key: String): Boolean = store.getBoolean(at(key, "preset"), false)
    fun askedPreset(key: String) = store.edit().putBoolean(at(key, "preset"), true).apply()

    /** True once the node has been seen new and no password has been set on it with this app; false once one has. Null: never seen new. */
    fun firstPassword(key: String): Boolean? = at(key, "firstPassword").let { if (store.contains(it)) store.getBoolean(it, true) else null }
    fun firstPassword(key: String, still: Boolean) = store.edit().putBoolean(at(key, "firstPassword"), still).apply()

    /** The node called [old] goes by [new] from now on. */
    fun renamed(old: String, new: String) {
        if (presetAsked(old)) askedPreset(new)
        firstPassword(old)?.let { firstPassword(new, it) }
    }
}
