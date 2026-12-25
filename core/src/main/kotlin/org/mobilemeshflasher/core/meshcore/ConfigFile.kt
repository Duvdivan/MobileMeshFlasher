package org.mobilemeshflasher.core.meshcore

import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.nrf.MiniJson

/**
 * A saved set of node settings: a small JSON file that can be kept on the phone and loaded onto another
 * node. It holds settings only. A node's identity (its private key) is never read or stored, so every
 * node a file is loaded onto keeps its own.
 */
class ConfigFile(
    val settings: Map<String, String>,
    val role: String? = null,
    val firmware: String? = null,
    val savedAt: String? = null,
    val note: String? = null,
) {
    fun toJson(): String {
        val b = StringBuilder("{\n")
        b.append("  \"format\": \"$FORMAT\",\n  \"version\": $VERSION,\n")
        for ((k, v) in listOf("role" to role, "firmware" to firmware, "saved_at" to savedAt, "note" to note)) {
            if (v != null) b.append("  \"$k\": ${quote(v)},\n")
        }
        b.append("  \"settings\": {\n")
        b.append(settings.entries.joinToString(",\n") { "    ${quote(it.key)}: ${quote(it.value)}" })
        b.append("\n  }\n}\n")
        return b.toString()
    }

    companion object {
        const val FORMAT = "mobilemeshflasher-node-config"
        const val VERSION = 1

        fun parse(text: String): ConfigFile {
            val root = try {
                MiniJson.parse(text.trimStart('\uFEFF')) as? Map<*, *>
            } catch (e: FlashException) {
                null
            } ?: throw FlashException("This is not a saved configuration file.")
            if (root["format"] != FORMAT) throw FlashException("This file is not a Mobile Mesh Flasher configuration.")
            val version = (root["version"] as? Double)?.toInt() ?: 0
            if (version > VERSION) throw FlashException("This configuration was saved by a newer version of the app.")
            val raw = root["settings"] as? Map<*, *> ?: throw FlashException("This configuration file has no settings in it.")
            val settings = linkedMapOf<String, String>()
            for ((k, v) in raw) {
                if (k is String && v is String && MeshCoreFields.byKey(k) != null) settings[k] = v   // unknown keys are ignored
            }
            return ConfigFile(settings, root["role"] as? String, root["firmware"] as? String, root["saved_at"] as? String, root["note"] as? String)
        }

        private fun quote(s: String): String {
            val b = StringBuilder("\"")
            for (c in s) when {
                c == '"' -> b.append("\\\"")
                c == '\\' -> b.append("\\\\")
                c == '\n' -> b.append("\\n")
                c == '\r' -> b.append("\\r")
                c == '\t' -> b.append("\\t")
                c < ' ' -> b.append("\\u%04x".format(c.code))
                else -> b.append(c)
            }
            return b.append('"').toString()
        }
    }
}
