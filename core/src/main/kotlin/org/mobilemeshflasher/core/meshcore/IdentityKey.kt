package org.mobilemeshflasher.core.meshcore

import org.mobilemeshflasher.core.ed25519.Point
import java.math.BigInteger
import java.security.MessageDigest

/**
 * A MeshCore node's identity: its private key, from which its public key (the address other nodes
 * know it by) follows. MeshCore keeps the key in its expanded 64-byte form and takes and gives it as
 * 128 hex characters (`get prv.key`, `set prv.key`).
 */
object IdentityKey {
    const val HEX_LENGTH = 128

    /** A pasted key with spaces, line breaks and colons removed. */
    fun clean(text: String): String = text.filterNot { it.isWhitespace() || it == ':' }

    /** Why [text] cannot be a private key, or null. The node makes the final check and may still refuse it. */
    fun problemWith(text: String): String? {
        val key = clean(text)
        return when {
            key.isEmpty() -> "Paste the private key."
            key.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' } -> "A private key is hex: only the digits 0-9 and letters a-f."
            key.length == 64 -> "That is 64 characters, the length of a public key or a seed. A MeshCore private key is 128 characters, as `get prv.key` shows it."
            key.length != HEX_LENGTH -> "A MeshCore private key is 128 hex characters; this is ${key.length}."
            else -> null
        }
    }

    /**
     * A new private key from 32 random bytes, made the way MeshCore's own firmware makes one
     * (lib/ed25519 `ed25519_create_keypair`): the SHA-512 of the seed, with the low three bits of the
     * first byte cleared, the top bit of byte 31 cleared and the bit below it set.
     */
    fun generate(seed: ByteArray): String {
        require(seed.size == 32) { "a seed is 32 bytes" }
        val key = MessageDigest.getInstance("SHA-512").digest(seed)
        key[0] = (key[0].toInt() and 248).toByte()
        key[31] = ((key[31].toInt() and 63) or 64).toByte()
        return key.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
    }

    /** The public key that follows from the private key [key], as 64 hex characters. */
    fun publicKeyOf(key: String): String {
        val scalar = clean(key).take(64).chunked(2).foldIndexed(BigInteger.ZERO) { i, sum, byte -> sum + BigInteger(byte, 16).shiftLeft(8 * i) }
        return (Point.BASE * scalar).encoded().joinToString("") { "%02X".format(it.toInt() and 0xFF) }
    }
}
