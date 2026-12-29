package org.mobilemeshflasher.app.node

import android.content.Context

/**
 * What the app remembers about single nodes, by public key: that a new one was seen on its first admin password, which
 * no node will say, that its radio settings have been asked about, and the code a Conduit said to claim it with. It is kept on the phone only.
 */
class NodeMemory(context: Context) {
    private val store = context.getSharedPreferences("nodes", Context.MODE_PRIVATE)
    private fun at(key: String, what: String) = "${key.uppercase().take(16)}.$what"

    fun presetAsked(key: String): Boolean = store.getBoolean(at(key, "preset"), false)
    fun askedPreset(key: String) = store.edit().putBoolean(at(key, "preset"), true).apply()

    /** True once the node has been seen new and no password has been set on it with this app; false once one has. Null: never seen new. */
    fun firstPassword(key: String): Boolean? = at(key, "firstPassword").let { if (store.contains(it)) store.getBoolean(it, true) else null }
    fun firstPassword(key: String, still: Boolean) = store.edit().putBoolean(at(key, "firstPassword"), still).apply()

    /** The code a Conduit said last, for as long as that is sure to be its code: it makes a new one after an hour, or an hour after a restart. */
    fun pairingCode(key: String): String? = store.getString(at(key, "code"), null)?.takeIf { System.currentTimeMillis() - store.getLong(at(key, "codeTime"), 0) in 0..CODE_MS }
    fun pairingCode(key: String, code: String) = store.edit().putString(at(key, "code"), code).putLong(at(key, "codeTime"), System.currentTimeMillis()).apply()

    /** The node called [old] goes by [new] from now on. */
    fun renamed(old: String, new: String) {
        if (presetAsked(old)) askedPreset(new)
        firstPassword(old)?.let { firstPassword(new, it) }
    }

    private companion object {
        const val CODE_MS = 60 * 60_000L
    }
}
