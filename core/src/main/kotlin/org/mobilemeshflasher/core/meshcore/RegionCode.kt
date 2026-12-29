package org.mobilemeshflasher.core.meshcore

/**
 * The code that says which area a node's reports belong to. Most are the three letters of an airport, but an area can have
 * one of its own. The observer firmware and the Conduit's both hold seven characters, and cut a longer one short without a word.
 */
object RegionCode {
    private val SHAPE = Regex("(?=.*[A-Z])[A-Z0-9-]{3,7}")

    /** Why [code], in capitals, cannot be one; null if it can. Whether a broker knows it is for the broker to say. */
    fun problemWith(code: String): String? = if (SHAPE.matches(code)) null else "The region code must be 3 to 7 letters, digits or hyphens, such as DEN."
}
