package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.ed25519.Field
import org.mobilemeshflasher.core.ed25519.KeyWalk
import org.mobilemeshflasher.core.ed25519.Point
import org.mobilemeshflasher.core.meshcore.IdentityKey
import org.mobilemeshflasher.core.meshcore.VanityKey
import org.mobilemeshflasher.core.meshcore.VanityPrefix
import org.mobilemeshflasher.core.meshcore.VanitySearch
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VanityKeyTest {
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    // ---- the arithmetic ----

    @Test fun `field arithmetic agrees with whole-number arithmetic`() {
        val r = Random(1)
        val edges = listOf(BigInteger.ZERO, BigInteger.ONE, Field.P - BigInteger.ONE, Field.P - BigInteger.valueOf(19), BigInteger.TWO.pow(254), BigInteger.TWO.pow(26) - BigInteger.ONE)
        val values = edges + List(200) { BigInteger(255, r).mod(Field.P) }
        val t = LongArray(50)
        for (x in values) for (y in values.shuffled(r).take(12)) {
            Field.put(x, t, 0); Field.put(y, t, 10)
            Field.multiply(t, 20, t, 0, t, 10)
            assertEquals(x * y % Field.P, Field.get(t, 20))
            assertEquals((x * y % Field.P).toLong(), Field.firstBytes(t, 20))
            Field.square(t, 30, t, 0)
            assertEquals(x * x % Field.P, Field.get(t, 30))
            // the difference and the sum of two results go in as they are, negative limbs and all
            for (k in 0 until 10) { t[k] = t[20 + k] - t[30 + k]; t[10 + k] = t[20 + k] + t[30 + k] }
            Field.multiply(t, 40, t, 0, t, 10)
            assertEquals((x * y - x * x) * (x * y + x * x) mod Field.P, Field.get(t, 40))
        }
        for (x in values.filter { it.signum() > 0 }) {
            Field.put(x, t, 0); Field.invert(t, 10, t, 0)
            assertEquals(x.modInverse(Field.P), Field.get(t, 10))
        }
    }

    private infix fun BigInteger.mod(m: BigInteger) = this.mod(m)

    @Test fun `public keys come out as they do elsewhere`() {
        // RFC 8032, 7.1, tests 1 and 2
        assertEquals("D75A980182B10AB7D54BFED3C964073A0EE172F3DAA62325AF021A68F707511A", IdentityKey.publicKeyOf(IdentityKey.generate(bytes("9D61B19DEFFD5A60BA844AF492EC2CC44449C5697B326919703BAC031CAE7F60"))))
        assertEquals("3D4017C3E843895A92B70AA74D1B7EBC9C982CCF2EC4968CC0CD55F12AF4660C", IdentityKey.publicKeyOf(IdentityKey.generate(bytes("4CCD089B28FF96DA9DB6C346EC114E0F5B8A319F35ABA624DA8CF6ED4FB8A6FB"))))
        // the test client in MeshCore's own Identity.cpp, whose key is already in the expanded form
        assertEquals("1EC77175B0918ED206F9AE04EC136D6D5D4315BB26305427F645B492E9350C10",
            IdentityKey.publicKeyOf("7065E18FD9FABB70C1ED90DCA19907DE698C88B709EA146EAFD93D9B830C7B60C4681193C79BBC39945BA8064104BB618F8FD7A84A0AF6F57033D6E8DDCD6471"))
    }

    // ---- the walk ----

    @Test fun `every key in a block is the one its place says`() {
        val start = VanitySearch.newScalar(SecureRandom())
        val reach = KeyWalk.BLOCK / 2
        // the last three are in the second and third blocks, past the middle and before it
        for (step in listOf(0, 1, -1, 2, 77, -200, reach, -reach, KeyWalk.BLOCK, KeyWalk.BLOCK + 5, 2 * KeyWalk.BLOCK - 9)) {
            val scalar = start + BigInteger.valueOf(step * 8L)
            val first = ByteBuffer.wrap((Point.BASE * scalar).encoded()).order(ByteOrder.LITTLE_ENDIAN).long
            if (first and 0xFF == 0L || first and 0xFF == 0xFFL) continue             // passed over on purpose
            val walk = KeyWalk(start)
            var hit: BigInteger? = null
            repeat(3) { if (hit == null) hit = walk.next(-1L, first) }
            assertEquals(scalar, hit, "step $step")
        }
        assertNull(KeyWalk(start).next(-1L, 0x1234567812345678L))
    }

    @Test fun `a walk finds as many keys as chance says it should`() {
        val walk = KeyWalk(VanitySearch.newScalar(SecureRandom()))
        val (mask, want) = VanitySearch.pattern("A")
        val blocks = 300
        // one key in 16 starts with A, so nearly every block has some
        assertEquals(blocks, (1..blocks).count { walk.next(mask, want) != null })
        val (mask3, want3) = VanitySearch.pattern("ABC")
        val hits = (1..4000).count { walk.next(mask3, want3) != null }                  // 513 keys a block, one in 4096: 11.8% of blocks
        assertTrue(hits in 380..560, "$hits")
    }

    @Test fun `keys starting 00 and FF are never offered`() {
        for (c in listOf("0", "F")) {
            val (mask, want) = VanitySearch.pattern(c)
            val walk = KeyWalk(VanitySearch.newScalar(SecureRandom()))
            var seen = 0
            while (seen < 60) walk.next(mask, want)?.let {
                seen++
                val first = (Point.BASE * it).encoded()[0].toInt() and 0xFF
                assertTrue(first != 0 && first != 0xFF && first shr 4 == c.toInt(16))
            }
        }
    }

    // ---- the search ----

    private fun search(prefix: String): VanityKey {
        val done = CountDownLatch(1)
        var key: VanityKey? = null
        val s = VanitySearch(prefix, 4) { key = it; done.countDown() }
        s.start()
        assertTrue(done.await(120, TimeUnit.SECONDS))
        assertTrue(s.tried > 0)
        return key!!
    }

    @Test fun `a found key starts as asked, is one a node takes, and signs`() {
        for (prefix in listOf("7", "c0de", "A1B2C")) {
            val key = search(prefix)
            assertTrue(key.publicKey.startsWith(prefix.uppercase()), key.publicKey)
            assertEquals(64, key.publicKey.length)
            assertNull(IdentityKey.problemWith(key.privateKey))
            assertEquals(key.publicKey, IdentityKey.publicKeyOf(key.privateKey))
            val private = bytes(key.privateKey)
            assertEquals(0, private[0].toInt() and 7)
            assertEquals(0x40, private[31].toInt() and 0xC0)
            // signed as MeshCore's lib/ed25519 signs with an expanded key, and checked by Java's own Ed25519
            val message = "an advert".toByteArray()
            val order = BigInteger.TWO.pow(252) + BigInteger("27742317777372353535851937790883648493")
            fun number(vararg parts: ByteArray) = BigInteger(1, MessageDigest.getInstance("SHA-512").run { parts.forEach(::update); digest() }.reversedArray()).mod(order)
            val r = number(private.copyOfRange(32, 64), message)
            val rPoint = (Point.BASE * r).encoded()
            val scalar = BigInteger(1, private.copyOfRange(0, 32).reversedArray())
            val s = (r + number(rPoint, bytes(key.publicKey), message) * scalar).mod(order)
            val public = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(bytes("302A300506032B6570032100") + bytes(key.publicKey)))
            assertTrue(Signature.getInstance("Ed25519").run { initVerify(public); update(message); verify(rPoint + Point.littleEndian(s)) })
        }
    }

    @Test fun `two searches for the same start give different keys`() {
        assertTrue(search("BE").privateKey != search("BE").privateKey)
    }

    @Test fun `a stopped search ends without a key`() {
        var got: VanityKey? = null
        val s = VanitySearch("123456789A", 2) { got = it }
        s.start(); Thread.sleep(300); s.stop(); Thread.sleep(200)
        val tried = s.tried
        assertTrue(tried > 0)
        Thread.sleep(200)
        assertEquals(tried, s.tried)
        assertNull(got)
    }

    // ---- what can be asked for ----

    @Test fun `only starts that can exist are looked for`() {
        for (good in listOf("a", "C0FFEE", "c0:ff:ee", " BEEF ", "0A", "F0")) assertNull(VanityPrefix.problemWith(good), good)
        assertEquals("C0FFEE", VanityPrefix.clean("c0:ff ee"))
        assertTrue("0-9 and A-F" in VanityPrefix.problemWith("HILLTOP")!!)
        assertTrue("0 for O" in VanityPrefix.problemWith("COFFEE")!!, VanityPrefix.problemWith("COFFEE"))
        assertNotNull(VanityPrefix.problemWith("00AB")); assertNotNull(VanityPrefix.problemWith("FF")); assertNotNull(VanityPrefix.problemWith(""))
        assertNotNull(VanityPrefix.problemWith("12345678901"))
        assertFailsWith<IllegalArgumentException> { VanitySearch("XYZ", 1) {} }
        assertEquals(65536.0, VanityPrefix.tries("BEEF"))
        assertEquals(0.632, VanityPrefix.chance("BEEF", 65536), 0.001)
    }
}
