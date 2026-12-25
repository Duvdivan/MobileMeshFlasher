package org.mobilemeshflasher.core

import org.mobilemeshflasher.core.meshcore.SimulatedNode

/** The simulated node under the name the tests use; it is its own serial link. */
class FakeMeshNode(role: String = "repeater") : SimulatedNode(role) {
    val link: SerialLink get() = this
}
