package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.meshcore.IdentityKey
import org.mobilemeshflasher.core.meshcore.MeshCli
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.NodeConfig
import org.mobilemeshflasher.core.meshcore.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdentityKeyTest {
    private fun node(fake: FakeMeshNode) = NodeConfig(MeshCli(fake.link, FakeClock()))

    @Test fun `a generated key is the firmware's own kind of key`() {
        // seed 00 01 .. 1F, expanded independently with Python's hashlib and clamped as lib/ed25519 does
        val seed = ByteArray(32) { it.toByte() }
        assertEquals("3894EEA49C580AEF816935762BE049559D6D1440DEDE12E6A125F1841FFF8E6FA9D71862A3E5746B571BE3D187B0041046F52EBD850C7CBD5FDE8EE38473B649", IdentityKey.generate(seed))
        val key = IdentityKey.generate(ByteArray(32) { (it * 7 + 3).toByte() })
        assertEquals(128, key.length)
        assertNull(IdentityKey.problemWith(key))
        assertEquals(0, key.substring(0, 2).toInt(16) and 7)                 // low three bits of the first byte clear
        assertEquals(0x40, key.substring(62, 64).toInt(16) and 0xC0)         // byte 31: top bit clear, next bit set
        assertTrue(IdentityKey.generate(ByteArray(32) { 1 }) != IdentityKey.generate(ByteArray(32) { 2 }))
    }

    @Test fun `a pasted key is tidied and checked before anything is sent`() {
        val key = IdentityKey.generate(ByteArray(32) { it.toByte() })
        assertNull(IdentityKey.problemWith(key.chunked(32).joinToString("\n")))          // line breaks are fine
        assertNull(IdentityKey.problemWith(key.lowercase().chunked(2).joinToString(":")))
        assertTrue("public key" in IdentityKey.problemWith(key.take(64))!!)               // the usual mistake
        assertNotNull(IdentityKey.problemWith(key.dropLast(1)))
        assertNotNull(IdentityKey.problemWith(key.dropLast(1) + "g"))
        assertNotNull(IdentityKey.problemWith(""))
        val fake = FakeMeshNode()
        assertFailsWith<FlashException> { node(fake).setPrivateKey(key.take(64)) }
        assertTrue(fake.commands.none { it.startsWith("set prv.key") }, "an invalid key must not reach the node")
    }

    @Test fun `setting a key reports the node's new public key, which applies at restart`() {
        val fake = FakeMeshNode()
        val config = node(fake)
        val before = config.info().publicKey
        val key = IdentityKey.generate(ByteArray(32) { 9 })
        val public = config.setPrivateKey(key.chunked(16).joinToString(" "))
        assertEquals(64, public.length)
        assertEquals("set prv.key $key", fake.commands.last())
        assertEquals(before, config.info().publicKey)                 // not yet
        config.reboot()
        assertEquals(public, config.info().publicKey)
        assertEquals(key, config.privateKey())
    }

    @Test fun `a key the node refuses leaves its identity alone and says so`() {
        val fake = FakeMeshNode()
        val old = fake.privateKey
        val e = assertFailsWith<FlashException> { node(fake).setPrivateKey("00" + IdentityKey.generate(ByteArray(32) { 5 }).drop(2)) }
        assertTrue("unchanged" in e.message!!)
        assertEquals(old, fake.privateKey)
    }

    @Test fun `a node on the default 1-byte path hash is advised to change, and the change is one setting`() {
        val advice = org.mobilemeshflasher.core.meshcore.PathHash
        val fake = FakeMeshNode()                                      // MeshCore's default: path.hash.mode 0
        val config = node(fake)
        val fields = MeshCoreFields.forRole(Role.REPEATER)
        val field = fields.first { it.key == advice.KEY }
        assertTrue(advice.isOneByte(config.read(field)))
        assertEquals(listOf("1", "2"), advice.better.map { it.first })
        val results = config.write(listOf(field to advice.better[0].first))
        assertTrue(results.single().ok)
        assertEquals("set path.hash.mode 1", fake.commands.last())
        assertTrue(!advice.isOneByte(config.read(field)))
        // nothing to say about a node that was not read, or one that has no such setting
        assertTrue(!advice.isOneByte(null))
        assertTrue(!advice.isOneByte(org.mobilemeshflasher.core.meshcore.Reading.Unsupported))
        // the advice says what the user asked it to say, and the trade-offs MeshCore documents
        for (fact in listOf("strongly recommended", "still forwards packets that use 1, 2 or 3-byte", "64 hops", "1.13.0")) {
            assertTrue(fact in advice.ADVICE, fact)
        }
    }

    @Test fun `reading the settings never asks for the private key`() {
        val fake = FakeMeshNode()
        node(fake).readAll(MeshCoreFields.forRole(Role.REPEATER))
        node(fake).info()
        assertTrue(fake.commands.none { "prv.key" in it }, fake.commands.toString())
        assertTrue(MeshCoreFields.forRole(Role.REPEATER).none { "prv" in it.key })
    }
}
