package org.mobilemeshflasher.app.ui

import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.mobilemeshflasher.app.flash.DoneNotice
import org.mobilemeshflasher.app.flash.FlashRun
import org.mobilemeshflasher.app.flash.FlashStep
import org.mobilemeshflasher.app.flash.NextStep
import org.mobilemeshflasher.app.flash.Outcome
import org.mobilemeshflasher.app.flash.StepState

class RunActions(val stop: () -> Unit, /** The result is on the screen. */ val seen: () -> Unit, val done: () -> Unit, val again: () -> Unit, val settings: () -> Unit, val reporting: () -> Unit, val conduit: () -> Unit, val firmware: () -> Unit, val copyLog: () -> Unit, val shareLog: () -> Unit, /** For a Conduit's log, which MeshOMatic takes. */ val sendLog: (() -> Unit)?)

/** A flash under way, and then how it ended. It takes the whole screen: nothing else should be done meanwhile. [asked]: Android wants an answer about the board. */
@Composable
fun RunScreen(run: FlashRun, asked: Boolean, log: List<String>, act: RunActions) {
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current
    val going = run.outcome == null
    DisposableEffect(going) { view.keepScreenOn = going; onDispose { view.keepScreenOn = false } }
    LaunchedEffect(run.outcome) { if (run.outcome != null) { act.seen(); if (!run.restored) haptic.performHapticFeedback(HapticFeedbackType.LongPress) } }
    var asking by remember { mutableStateOf(false) }
    val tone = when (run.outcome) { null -> Ink.Blue; Outcome.SUCCESS -> Ink.Green; Outcome.UNSURE -> Ink.Amber; Outcome.FAILED -> Ink.Red }

    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Ink.Top, Ink.Bottom))), horizontalAlignment = Alignment.CenterHorizontally) {
        // on a phone held sideways the picture would leave no room for the steps, so they go beside it
        val sideways = LocalConfiguration.current.screenHeightDp < 500
        val figure: @Composable () -> Unit = {
            Picture(run, tone, if (sideways) 170.dp else 230.dp)
            Box(Modifier.page.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) { Headline(run, tone) }
        }
        val story: @Composable () -> Unit = {
            Column(Modifier.page.padding(horizontal = 16.dp), Arrangement.spacedBy(14.dp)) {
                run.hint?.let { Note(it, if (run.hintIsRequest) NoteKind.WARNING else NoteKind.INFO, Modifier.tag("hint"), if (run.hintIsRequest) "Your turn" else null) }
                if (going) run.retry?.let { Note(it, NoteKind.INFO, Modifier.tag("retry")) }
                if (going && asked) Note("Android asks before the app may use the board, and again each time it restarts. Tap OK. Tick “Always open” there and it stops asking.", NoteKind.INFO)
                Steps(run.steps)
                Details(log, run.outcome == Outcome.FAILED, act)
                Spacer(Modifier.height(6.dp))
            }
        }
        if (sideways) Row(Modifier.statusBarsPadding().displayCutoutPadding().weight(1f)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { figure() }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) { story() }
        } else Column(Modifier.statusBarsPadding().weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { figure(); story() }
        Column(Modifier.page.navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp)) {
            if (going) {
                val context = LocalContext.current
                var told by remember { mutableStateOf(DoneNotice.allowed(context)) }
                var offer by remember { mutableStateOf(!told && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) }
                val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { told = it; offer = false }
                Small(when { !run.canStop -> "Do not unplug the board until this is done."; told -> "Keep the cable still. You can turn the screen off or use another app: a notification says when it is done."
                    else -> "Keep the cable still. You can turn the screen off or use another app; this carries on." },
                    if (run.canStop) Ink.Muted else Ink.Amber, Modifier.align(Alignment.CenterHorizontally).padding(bottom = 10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SideButton("Stop", Modifier.weight(1f).tag("stop"), Icon.Stop, run.canStop) { asking = true }
                    if (offer) SideButton("Notify me", Modifier.weight(1f).tag("tellMe"), Icon.Bell) { ask.launch("android.permission.POST_NOTIFICATIONS") }
                }
            } else Ending(run, act)
        }
    }
    if (asking && going) Sheet("Stop flashing?", { asking = false }, Icon.Warning, Ink.Amber,
        buttons = { SideButton("Keep going", Modifier.weight(1f)) { asking = false }; MainButton("Stop", Modifier.weight(1f)) { asking = false; act.stop() } }) {
        Body("If writing has begun, the board is left without working firmware until it is flashed again. Its bootloader is not affected, so it can be.")
    }
}

/** The network lighting up, with the figure in front of it. */
@Composable
private fun Picture(run: FlashRun, tone: Color, height: Dp) {
    val shown by animateFloatAsState(run.fraction, tween(500, easing = LinearEasing), label = "shown")
    Box(Modifier.fillMaxWidth().height(height), Alignment.Center) {
        MeshProgress(run.fraction, tone, run.outcome == null, Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 10.dp))
        Box(Modifier.size(210.dp, 150.dp).background(Brush.radialGradient(listOf(Ink.Top.copy(alpha = 0.92f), Ink.Top.copy(alpha = 0.62f), Color.Transparent))), Alignment.Center) {
            AnimatedContent(run.outcome, label = "figure") { outcome ->
                when (outcome) {
                    null -> Text("${(shown * 100).toInt()}%", Modifier.tag("percent"), color = Ink.White, fontFamily = Oxanium, fontSize = 60.sp)
                    Outcome.SUCCESS -> Badge(Icon.Check, tone, 92.dp)
                    Outcome.UNSURE -> Badge(Icon.Question, tone, 92.dp)
                    Outcome.FAILED -> Badge(Icon.Close, tone, 92.dp)
                }
            }
        }
    }
}

@Composable
private fun Headline(run: FlashRun, tone: Color) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    val text = when (run.outcome) {
        null -> run.current?.title ?: "Getting ready"
        Outcome.SUCCESS -> "Done"
        Outcome.UNSURE -> "Sent, but not confirmed"
        Outcome.FAILED -> "It did not work"
    }
    Text(text, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }.tag("headline"), color = if (run.outcome == null) Ink.White else tone, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    if (run.outcome == null) Small(timeLeft(run), modifier = Modifier.padding(top = 3.dp))
    else {
        val result = run.result.orEmpty()
        Text(result, Modifier.fillMaxWidth().padding(top = 8.dp).tag("result").semantics { liveRegion = LiveRegionMode.Polite }, color = Ink.Text, style = MaterialTheme.typography.bodyMedium,
            textAlign = if (result.length < 140) TextAlign.Center else TextAlign.Start)
        val seconds = ((run.endedAt - run.startedAt) / 1000).toInt()
        if (run.restored && run.steps.isNotEmpty()) Small("This ended while the app was closed.", modifier = Modifier.padding(top = 6.dp))
        else if (run.outcome == Outcome.SUCCESS) Small("Took ${if (seconds < 60) "$seconds s" else "${seconds / 60} min ${seconds % 60} s"}", modifier = Modifier.padding(top = 6.dp))
    }
}

/** The time left in round figures, ticking once a second. */
@Composable
private fun timeLeft(run: FlashRun): String {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = SystemClock.elapsedRealtime() } }
    val s = run.secondsLeft(now) ?: return "Starting"
    return when {
        run.hintIsRequest -> "Waiting for you"
        s < 5 -> "A few seconds left"
        s < 60 -> "About ${(s + 4) / 5 * 5} seconds left"
        s < 90 -> "About a minute left"
        else -> "About ${(s + 30) / 60} minutes left"
    }
}

@Composable
private fun Steps(steps: List<FlashStep>) {
    if (steps.isEmpty()) return
    Panel(padding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)) {
        for (s in steps) Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Box(Modifier.size(22.dp), Alignment.Center) {
                when (s.state) {
                    StepState.RUNNING -> CircularProgressIndicator(Modifier.size(18.dp), Ink.Blue, 2.4.dp)
                    StepState.DONE -> Glyph(Icon.CheckRing, Ink.Green, 21.dp)
                    StepState.FAILED -> Glyph(Icon.Fault, Ink.Red, 21.dp)
                    StepState.WAITING -> Box(Modifier.size(9.dp).background(Ink.LineStrong, androidx.compose.foundation.shape.CircleShape))
                }
            }
            Text(s.title, color = when (s.state) { StepState.WAITING -> Ink.Muted; StepState.FAILED -> Ink.Red; else -> Ink.White }, style = MaterialTheme.typography.titleSmall)
            val detail = if (s.state == StepState.RUNNING && s.fraction != null) "${s.detail?.let { "$it, " } ?: ""}${(s.fraction * 100).toInt()}%" else s.detail
            if (detail != null) Text(detail, Modifier.weight(1f), color = Ink.Muted, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Details(log: List<String>, failed: Boolean, act: RunActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    Panel(padding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
        Fold("Details", open, { open = !open }, about = if (failed && !open) "The log says what happened, and is what to send when asking for help" else null, image = Icon.Terminal) {
            LogText(log.takeLast(60))
            LogButtons(act.copyLog, act.shareLog, "Copy the log", act.sendLog)
        }
    }
}

/** What to do next. */
@Composable
private fun Ending(run: FlashRun, act: RunActions) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
    if (run.outcome == Outcome.FAILED && run.restored) {
        MainButton("Close", Modifier.fillMaxWidth().tag("done"), onClick = act.done)          // the file it was flashing is no longer loaded
        return@Column
    }
    if (run.outcome == Outcome.FAILED) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SideButton("Close", Modifier.weight(1f).height(54.dp).tag("done"), onClick = act.done)
            MainButton("Try again", Modifier.weight(1f), Icon.Refresh, onClick = act.again)
        }
        return@Column
    }
    when (run.next) {
        NextStep.MESHCORE_APP -> Small("Next, set it up from the MeshCore app. To flash the same file onto another board, plug that one in.")
        NextStep.MESHTASTIC_APP -> {
            Small("Next, set it up from the Meshtastic app. To flash the same file onto another board, plug that one in.")
            SideButton("Have it report to a map", Modifier.fillMaxWidth().tag("reportThis"), Icon.Cloud, onClick = act.reporting)
        }
        else -> {}
    }
    when (run.next) {
        NextStep.NODE_SETTINGS, NextStep.CONDUIT, NextStep.FLASH_FIRMWARE -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SideButton("Done", Modifier.weight(0.7f).height(54.dp).tag("done"), onClick = act.done)
            if (run.next == NextStep.NODE_SETTINGS) MainButton("Set up this node", Modifier.weight(1f), Icon.Sliders, onClick = act.settings)
            else if (run.next == NextStep.CONDUIT) MainButton("Set up this Conduit", Modifier.weight(1f).tag("setUpConduit"), Icon.Sliders, onClick = act.conduit)
            else MainButton("Choose firmware", Modifier.weight(1f), Icon.File, onClick = act.firmware)
        }
        else -> MainButton("Done", Modifier.fillMaxWidth().tag("done"), onClick = act.done)
    }
}
