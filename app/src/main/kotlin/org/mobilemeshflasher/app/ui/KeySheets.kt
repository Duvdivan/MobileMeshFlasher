package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.mobilemeshflasher.app.node.KeySearchState
import org.mobilemeshflasher.app.node.NodeViewModel
import org.mobilemeshflasher.core.meshcore.IdentityKey
import org.mobilemeshflasher.core.meshcore.VanityPrefix
import java.security.SecureRandom
import java.util.Locale

/** What can be done with a node's identity key. Without a node on the cable ([connected]) a key can still be made, to use elsewhere. */
@Composable
fun IdentityKeys(vm: NodeViewModel, act: NodeActions, connected: Boolean, isConduit: Boolean, onClose: () -> Unit) {
    var step by rememberSaveable { mutableStateOf(if (connected) "menu" else "wish") }
    var key by rememberSaveable { mutableStateOf("") }
    when (step) {
        "menu" -> Sheet("Identity key", onClose, Icon.Key, buttons = { SideButton("Close", Modifier.weight(1f), onClick = onClose) }) {
            Body("A node's private key is its identity. Its public key, the address other nodes know it by, follows from it.", Ink.Muted)
            SideButton("Make one that starts as you like", Modifier.fillMaxWidth()) { step = "wish" }
            SideButton("Give it a new random key", Modifier.fillMaxWidth()) { key = IdentityKey.generate(ByteArray(32).also { SecureRandom().nextBytes(it) }); step = "random" }
            SideButton("Enter a key", Modifier.fillMaxWidth()) { key = ""; step = "enter" }
            SideButton("Show its key, to back it up", Modifier.fillMaxWidth()) { step = "show" }
        }
        "wish" -> KeyWish(vm, act, connected, onClose) { key = it; step = "found" }
        "enter" -> {
            val problem = IdentityKey.problemWith(key)
            Sheet("Enter a key", onClose, Icon.Key, buttons = { SideButton("Cancel", Modifier.weight(1f), onClick = onClose); MainButton("Continue", Modifier.weight(1f), enabled = problem == null) { step = "entered" } }) {
                Body("Paste a MeshCore private key: 128 hex characters, as another node shows with “Show its key” or `get prv.key`.", Ink.Muted)
                Entry(key, { key = it }, hint = "128 hex characters", problem = if (key.isBlank()) null else problem, single = false, style = Mono, keyboard = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Ascii))
            }
        }
        "show" -> Sheet("Show the identity key?", onClose, Icon.Eye, Ink.Amber, buttons = { SideButton("Cancel", Modifier.weight(1f), onClick = onClose); MainButton("Show", Modifier.weight(1f)) { onClose(); vm.revealIdentityKey() } }) {
            Body("Anyone who has a node's private key can pose as that node. It is shown on screen only: not written to the log, and never put in a saved settings file.")
        }
        else -> Sheet("Change the identity key?", onClose, Icon.Warning, Ink.Amber, buttons = { SideButton("Cancel", Modifier.weight(1f), onClick = onClose); MainButton("Change it", Modifier.weight(1f)) { onClose(); vm.setIdentityKey(key) } }) {
            Body(when (step) { "random" -> "This gives the node a new, random identity."; "found" -> "This gives the node the key that was found."; else -> "This gives the node the identity in the key you entered." })
            Body("Its public key changes, so other nodes and apps will see it as a different node. The key it has now is replaced: back it up first if you may want it again.")
            if (isConduit) Note("MeshOMatic knows a Conduit by its key. With another one it is a new Conduit there, and may have to be claimed again.", NoteKind.WARNING)
            Body("The node checks the key, and keeps its old one if it refuses.", Ink.Muted)
        }
    }
}

/** Asks what the public key should start with, looks for one, and offers it. */
@Composable
private fun KeyWish(vm: NodeViewModel, act: NodeActions, connected: Boolean, onClose: () -> Unit, onUse: (String) -> Unit) {
    val s by vm.keys.state.collectAsStateWithLifecycle()
    var wish by rememberSaveable { mutableStateOf("") }
    val problem = VanityPrefix.problemWith(wish)
    val leave = { vm.keys.stop(); vm.keys.forget(); onClose() }
    LaunchedEffect(Unit) { vm.keys.measure() }
    DisposableEffect(Unit) { onDispose { vm.keys.stop(); vm.keys.forget() } }
    val found = s.found
    when {
        found != null -> Sheet("Found one", leave, Icon.CheckRing, Ink.Green, buttons = {
            SideButton("Look again", Modifier.weight(0.8f)) { vm.keys.start(wish) }
            if (connected) MainButton("Use it", Modifier.weight(1f).tag("useKey")) { onUse(found.privateKey) }
            else MainButton("Copy", Modifier.weight(1f), Icon.Copy) { act.copy("MeshCore private key", found.privateKey, true) }
        }) {
            Body("Its public key:")
            val start = VanityPrefix.clean(wish).length
            SelectionContainer {
                Text(buildAnnotatedString {
                    withStyle(SpanStyle(color = Ink.Green, fontWeight = FontWeight.Bold)) { append(found.publicKey.take(start)) }
                    append(found.publicKey.drop(start))
                }, Modifier.tag("foundKey"), color = Ink.White, style = Mono.copy(fontSize = 15.sp, lineHeight = 22.sp))
            }
            Small("Found after ${count(s.tried)} keys. It is as strong as any other new key: only its start was chosen.")
            if (connected) LinkButton("Copy the private key instead", image = Icon.Copy) { act.copy("MeshCore private key", found.privateKey, true) }
            else Body("Copy gives you the private key, to put into a node or a companion. Anyone who has it can pose as that node, so clear the clipboard afterwards.", Ink.Muted)
        }
        s.prefix != null -> Sheet("Looking for ${s.prefix}…", leave, Icon.Key, buttons = { SideButton("Stop", Modifier.weight(1f).tag("stopSearch")) { vm.keys.stop() } }) {
            val view = LocalView.current
            DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
            val chance = VanityPrefix.chance(s.prefix!!, s.tried).toFloat()
            LinearProgressIndicator({ chance }, Modifier.fillMaxWidth().padding(top = 2.dp), Ink.Blue, Ink.Raised)
            Fact("Tried", count(s.tried) + " keys" + (s.speed?.let { ", ${count(it.toLong())} a second" } ?: ""))
            Fact("Time", "%d:%02d".format(s.seconds / 60, s.seconds % 60) + (s.average(s.prefix!!)?.let { " of ${roughly(it)} on average" } ?: ""))
            Small("It is a matter of luck: it can end at any moment, or take a few times the average. The bar shows how many searches in 100 are done by now.")
            Small("Keep the app open. The phone may get warm.")
        }
        else -> {
            fun go() { if (problem == null) vm.keys.start(wish) }
            Sheet("Choose how the key starts", leave, Icon.Key, buttons = { SideButton("Cancel", Modifier.weight(0.7f), onClick = leave); MainButton("Look for one", Modifier.weight(1f).tag("startSearch"), Icon.Search, problem == null, ::go) }) {
                Body("The app makes new keys until the public key of one starts with the characters you want.", Ink.Muted)
                Entry(wish, { wish = it.uppercase() }, Modifier.tag("keyWish"), "The public key starts with", "for example C0FFEE", problem = if (wish.isBlank()) null else problem,
                    style = Mono.copy(fontSize = 18.sp, lineHeight = 24.sp), keyboard = KeyboardOptions(KeyboardCapitalization.Characters, false, KeyboardType.Ascii, ImeAction.Go), actions = KeyboardActions(onGo = { go() }))
                if (problem == null) Estimate(s, wish) else if (wish.isBlank()) Small("Keys are written in hex: 0-9 and A-F.")
                Small("The first 2, 4 or 6 characters are what a path shows of the node, with a path hash of 1, 2 or 3 bytes.")
            }
        }
    }
}

@Composable
private fun Estimate(s: KeySearchState, wish: String) = Column(Modifier, Arrangement.spacedBy(3.dp)) {
    val average = s.average(wish)
    Row { Text(if (average == null) "Working out how long that takes…" else if (average < 2) "Takes a moment on this phone." else "Takes ${roughly(average)} on this phone, on average.", Modifier.tag("estimate"),
        color = if (average != null && average > 6 * 3600) Ink.Amber else Ink.White, style = MaterialTheme.typography.titleSmall) }
    Small("Each further character takes 16 times as long.")
}

/** 12,400,000 as "12.4 million". */
internal fun count(n: Long): String = when {
    n >= 1_000_000_000_000 -> "%.1f trillion".format(Locale.US, n / 1e12)
    n >= 1_000_000_000 -> "%.1f billion".format(Locale.US, n / 1e9)
    n >= 1_000_000 -> "%.1f million".format(Locale.US, n / 1e6)
    else -> "%,d".format(Locale.US, n)
}

/** Seconds, to the nearest that means anything: "about 9 minutes". */
internal fun roughly(seconds: Double): String {
    fun of(n: Double, unit: String): String { val r = maxOf(1L, Math.round(n)); return "about $r $unit${if (r == 1L) "" else "s"}" }
    return when {
        seconds < 90 -> of(seconds, "second")
        seconds < 90 * 60 -> of(seconds / 60, "minute")
        seconds < 36 * 3600 -> of(seconds / 3600, "hour")
        else -> of(seconds / 86400, "day")
    }
}
