package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.meshcore.NewNode
import org.mobilemeshflasher.core.meshcore.Reading
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NewNodeTest {
    private fun looksNew(name: String?) = NewNode.looksNew(if (name == null) emptyMap() else mapOf("name" to Reading.Value(name)))

    @Test fun `a node still under its first name is new, one that has been named is not`() {
        for (first in listOf("Heltec Repeater", "Heltec Room", "RAK4631 Repeater", "RAK3401 1W Repeater", "WioTrackerL1 Repeater", "MQTT Observer", "Heltec Room Observer", "Test BBS", "")) assertTrue(looksNew(first), first)
        for (named in listOf("Hilltop Repeater", "Ridge", "heltec", "My Heltec Repeater")) assertTrue(!looksNew(named), named)
        assertTrue(!looksNew(null), "a node that does not say is not guessed about")
        assertTrue(!NewNode.looksNew(mapOf("name" to Reading.Unknown)))
    }

    @Test fun `the advice says what the node is set to`() {
        assertTrue("(869.618 MHz, 62.5 kHz, SF8, CR8)" in NewNode.presetAdvice("869.618,62.5,8,8"))
        assertTrue("came with. Nodes" in NewNode.presetAdvice(null) && "came with. Nodes" in NewNode.presetAdvice("odd"))
    }
}
