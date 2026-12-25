package org.mobilemeshflasher.core.meshcore

/**
 * The size of the ID a node writes into packet paths to identify itself (`path.hash.mode`: 0, 1 or 2
 * for one, two or three bytes). MeshCore's default is one byte, of which there are only 256, so in a
 * busy area several repeaters share an ID and cannot be told apart. The facts in [ADVICE] are from
 * MeshCore's docs/cli_commands.md.
 */
object PathHash {
    const val KEY = "path.hash.mode"

    /** True when the node was read and identifies itself with a 1-byte ID. */
    fun isOneByte(reading: Reading?): Boolean = (reading as? Reading.Value)?.value == "0"

    const val TITLE = "This node uses a 1-byte path hash"

    const val ADVICE =
        "This node identifies itself in packet paths with a 1-byte hash. There are only 256 of those, so in a " +
        "busy area several repeaters end up sharing one, and other repeaters and maps cannot tell them apart.\n\n" +
        "Switching to a 2-byte hash (65,536 possible) or a 3-byte hash (16.7 million) is strongly recommended.\n\n" +
        "This does not limit what the node passes on: it still forwards packets that use 1, 2 or 3-byte hashes. " +
        "It only changes how the node identifies itself, which helps other repeaters and maps in the area recognise it.\n\n" +
        "Good to know: a longer hash shortens the longest flood path (64 hops with 1 byte, 32 with 2, 21 with 3), " +
        "and repeaters still on firmware 1.13.0 or older drop packets that carry longer hashes."

    /** The line shown under the setting in the form. */
    const val NOTE =
        "0 = 1 byte, 1 = 2 bytes, 2 = 3 bytes. How this node identifies itself in paths; it forwards every size either way. " +
        "2 or 3 bytes is strongly recommended."

    /** The settings offered in place of one byte: value to write, and what to call it. */
    val better: List<Pair<String, String>> = listOf("1" to "Use 2 bytes", "2" to "Use 3 bytes")
}
