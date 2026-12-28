package org.mobilemeshflasher.app.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mobilemeshflasher.app.App
import org.mobilemeshflasher.app.MainActivity
import org.mobilemeshflasher.app.console.ConsoleViewModel
import org.mobilemeshflasher.app.identify.IdentifyViewModel
import org.mobilemeshflasher.app.node.NodeViewModel
import org.mobilemeshflasher.core.BoardChoice
import org.mobilemeshflasher.core.BoardGuide
import org.mobilemeshflasher.core.DriveInfo
import org.mobilemeshflasher.core.FirmwareSources
import org.mobilemeshflasher.core.Lookalikes
import org.mobilemeshflasher.core.meshcore.MeshCoreFields

private enum class Place { FLASH, NODE, CONSOLE, IDENTIFY, BOARDS, PRESETS }

/** Hands text to another app: the share sheet. */
private fun Context.share(title: String, text: String) =
    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text), title))

private fun Context.copy(label: String, text: String, secret: Boolean = false) {
    val clip = ClipData.newPlainText(label, text)
    // asks Android not to show a private key in its clipboard preview
    if (secret) clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
    Toast.makeText(this, "$label copied", Toast.LENGTH_SHORT).show()
}

private fun Context.browse(url: String) = try {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
} catch (e: Exception) {
    Toast.makeText(this, "No browser found. The address is $url", Toast.LENGTH_LONG).show()
}

/** Puts the right screen up, and the questions and messages that can come over it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Root(app: App, showRisk: Boolean, onRiskRead: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val flasher = app.flasher
    val node = viewModel<NodeViewModel>()
    val console = viewModel<ConsoleViewModel>()
    val identify = viewModel<IdentifyViewModel>()

    val a by flasher.assessment.collectAsStateWithLifecycle()
    val run by flasher.run.collectAsStateWithLifecycle()
    val reading by flasher.reading.collectAsStateWithLifecycle()
    val bundle by flasher.bundle.collectAsStateWithLifecycle()
    val question by flasher.question.collectAsStateWithLifecycle()
    val trouble by flasher.trouble.collectAsStateWithLifecycle()
    val log by flasher.log.lines.collectAsStateWithLifecycle()

    var place by rememberSaveable { mutableStateOf(Place.FLASH) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var sources by rememberSaveable { mutableStateOf(false) }
    var risk by rememberSaveable { mutableStateOf(false) }
    var driveHowTo by rememberSaveable { mutableStateOf(false) }
    var picturesOf by remember { mutableStateOf<org.mobilemeshflasher.core.Board?>(null) }
    /** A drive that has been checked and is waiting for a yes: where it is, what it says, and any warning. */
    var drive by remember { mutableStateOf<Triple<Uri, DriveInfo, String?>?>(null) }
    var refused by remember { mutableStateOf<String?>(null) }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(flasher::load) }
    val pickExtra = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(flasher::addExtra) }
    val loadSettings = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(node::load) }
    var withPassword by rememberSaveable { mutableStateOf(false) }
    var askPassword by rememberSaveable { mutableStateOf(false) }
    val saveSettings = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let { uri -> node.save(uri, withPassword) } }
    val pickDrive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            val checked = withContext(Dispatchers.IO) { flasher.checkDrive(uri) } ?: return@launch
            if (checked.first.refusal != null) refused = checked.first.refusal else drive = Triple(uri, checked.second, checked.first.warning)
        }
    }
    val anything = arrayOf("*/*")
    val keeper = rememberSaveableStateHolder()

    fun go(to: Place) {
        // one serial port, one user of it: a screen that is left lets go of the board
        if (place == Place.NODE && to != Place.PRESETS) node.release()
        if (place == Place.CONSOLE) console.disconnect()
        // a screen that is left for good starts afresh next time; the main one, and settings behind the presets, keep their place
        if (place != Place.FLASH && to == Place.FLASH) keeper.removeState(place.name)
        place = to
    }

    // a file opened from another app belongs on the main screen, unless settings are half typed on this one
    val arrivals by flasher.arrivals.collectAsStateWithLifecycle()
    var shownArrivals by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(arrivals) {
        if (arrivals == shownArrivals) return@LaunchedEffect
        shownArrivals = arrivals
        if ((place == Place.NODE || place == Place.PRESETS) && node.state.value.edits.isNotEmpty()) Toast.makeText(context, "The file is on the main screen", Toast.LENGTH_LONG).show()
        else if (place != Place.FLASH) go(Place.FLASH)
    }

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Ink.Top, Ink.Bottom))).semantics { testTagsAsResourceId = true }) {
        // A flash takes the whole screen, and so does a release zip's list of boards. What is under them is not
        // kept, so that a screen reader does not find it.
        val picking = bundle?.asking == true
        if (run == null && !picking) AnimatedContent(place, transitionSpec = {
            val deeper = targetState != Place.FLASH && !(initialState == Place.PRESETS && targetState == Place.NODE)
            (fadeIn() + slideInHorizontally { if (deeper) it / 6 else -it / 6 }) togetherWith (fadeOut() + slideOutHorizontally { if (deeper) -it / 6 else it / 6 })
        }, label = "place") { here ->
            keeper.SaveableStateProvider(here.name) { when (here) {
                Place.FLASH -> FlashScreen(a, reading, bundle, log, FlashScreenActions(
                    settings = { go(Place.NODE) }, console = { go(Place.CONSOLE) }, identify = { go(Place.IDENTIFY) }, chooseBoard = { go(Place.BOARDS) }, forgetBoard = { flasher.choose(null) }, look = flasher::look,
                    risk = { risk = true }, repo = { context.browse(MainActivity.REPO_URL) }, flash = { if (a.usesDrive) driveHowTo = true else confirming = true },
                    copyLog = { context.copy("Log", flasher.log.toShare()) }, shareLog = { context.share("Mobile Mesh Flasher log", flasher.log.toShare()) },
                    firmware = FirmwareActions({ pickFile.launch(anything) }, { sources = true }, { flasher.askBundle(true) }, { pickExtra.launch(anything) }, flasher::clearExtras, flasher::setOptions, { driveHowTo = true }),
                ))
                Place.NODE -> {
                    val s by node.state.collectAsStateWithLifecycle()
                    val lines by node.log.lines.collectAsStateWithLifecycle()
                    NodeScreen(s, node, lines, NodeActions(
                        load = { loadSettings.launch(anything) }, save = { if (node.typedSecrets.isNotEmpty()) askPassword = true else { withPassword = false; saveSettings.launch(node.fileName()) } },
                        copy = { label, text, secret -> context.copy(label, text, secret) }, presets = { place = Place.PRESETS }, console = { go(Place.CONSOLE) },
                        copyLog = { context.copy("Log", node.log.toShare()) }, shareLog = { context.share("Mobile Mesh Flasher settings log", node.log.toShare()) },
                    )) { go(Place.FLASH) }
                }
                Place.PRESETS -> {
                    val s by node.state.collectAsStateWithLifecycle()
                    val field = MeshCoreFields.byKey("radio")!!
                    BackHandler { place = Place.NODE }
                    PresetPicker(field.normalise(s.shown(field)), { node.edit(field, it.radio); place = Place.NODE }) { place = Place.NODE }
                }
                Place.CONSOLE -> {
                    val s by console.state.collectAsStateWithLifecycle()
                    BackHandler { go(Place.FLASH) }
                    ConsoleScreen(s, console, { context.copy("Console", s.lines.joinToString("\n")) }, { context.share("Mobile Mesh Flasher console", s.lines.joinToString("\n")) }) { go(Place.FLASH) }
                }
                Place.IDENTIFY -> {
                    val s by identify.state.collectAsStateWithLifecycle()
                    BackHandler { go(Place.FLASH) }
                    IdentifyScreen(s, identify, { picturesOf = it }, { flasher.choose(BoardChoice(it, fromGuide = true)); go(Place.FLASH) }) { go(Place.FLASH) }
                }
                Place.BOARDS -> {
                    BackHandler { go(Place.FLASH) }
                    BoardPicker(a, { flasher.choose(BoardChoice(it)); go(Place.FLASH) }) { go(Place.FLASH) }
                }
            } }
        }

        val open = bundle
        if (open != null && open.asking && run == null) {
            BackHandler { flasher.askBundle(false) }
            BundlePicker(open, a, flasher::pickFromBundle) { flasher.askBundle(false) }
        }

        run?.let { r ->
            BackHandler { if (r.outcome == null) (context as? Activity)?.moveTaskToBack(true) else flasher.dismissRun() }
            val asked by app.usb.awaitingAnswer.collectAsStateWithLifecycle()
            RunScreen(r, asked, log, RunActions(
                stop = flasher::stop, seen = flasher::markSeen, done = flasher::dismissRun, again = { flasher.dismissRun(); flasher.flash() },
                settings = { flasher.dismissRun(); go(Place.NODE); node.connect() },
                firmware = { flasher.dismissRun(); flasher.clearFile(); go(Place.FLASH); pickFile.launch(anything) },
                copyLog = { context.copy("Log", flasher.log.toShare()) }, shareLog = { context.share("Mobile Mesh Flasher log", flasher.log.toShare()) },
            ))
        }
    }

    // ---- questions and messages --------------------------------------------------------------------------

    if (confirming && run == null) ConfirmFlash(a, { confirming = false; flasher.flash() }, { confirming = false })
    if (driveHowTo) DriveHowTo(a, flasher::askPicoForDrive, { drive -> driveHowTo = false; pickDrive.launch(drive?.start) }, { driveHowTo = false })
    drive?.let { (uri, info, warning) -> ConfirmDrive(a, info, warning, { drive = null; flasher.copyToDrive(uri) }, { drive = null }) }
    refused?.let { Message("Not copied", it, { refused = null }, Icon.Fault, Ink.Red) }
    trouble?.let { Message("That did not work", it, { flasher.trouble.value = null }, Icon.Fault, Ink.Red) }
    if (sources) Sources({ context.browse(it) }, { sources = false })
    picturesOf?.let { board -> Pictures(board, { context.browse(it) }, { picturesOf = null }) }
    if (askPassword) Sheet("Include the passwords?", { askPassword = false }, Icon.Lock, Ink.Amber, buttons = {
        SideButton("Leave out", Modifier.weight(1f)) { askPassword = false; withPassword = false; saveSettings.launch(node.fileName()) }
        MainButton("Include", Modifier.weight(1f)) { askPassword = false; withPassword = true; saveSettings.launch(node.fileName()) }
    }) {
        Body("You have typed: ${node.typedSecrets.joinToString(", ")}.")
        Body("Saving puts that in the file as plain text, readable by anyone who gets the file.")
    }
    // not over a flash, nor over the result of one that ended while the app was closed: that comes first
    if ((showRisk || risk) && run == null) RiskNotice(showRisk) { if (showRisk) onRiskRead() else risk = false }
    else question?.let { q ->
        if (place == Place.FLASH && !confirming) Sheet(q.title, {}, Icon.Question, mustAnswer = true, buttons = {
            for (c in q.choices) { val answer = Lookalikes.Answer(q, c); SideButton(answer.short.substringBefore(" ("), Modifier.weight(1f)) { flasher.answer(answer) } }
        }) { Body(q.text) }
    }
}

/** Where firmware is published. The app itself has no network access, so each opens in the browser. */
@Composable
private fun Sources(onOpen: (String) -> Unit, onClose: () -> Unit) =
    Sheet("Where to get firmware", onClose, Icon.Save, buttons = { SideButton("Close", Modifier.weight(1f), onClick = onClose) }) {
        Body("Each opens in your browser. Download the file, then open it with this app, or come back and choose it.", Ink.Muted)
        FirmwareSources.all.forEachIndexed { i, s ->
            if (i > 0) HorizontalDivider(color = Ink.Line)
            LinkRow(s.name, s.about, s.url.removePrefix("https://")) { onOpen(s.url) }
        }
        HorizontalDivider(color = Ink.Line)
        Small("Community firmware is made and supported by its own authors.")
    }

/** Pictures are not kept in the app: they belong to their projects and makers, so they open in the browser. */
@Composable
private fun Pictures(board: org.mobilemeshflasher.core.Board, onOpen: (String) -> Unit, onClose: () -> Unit) =
    Sheet(board.label, onClose, Icon.Picture, buttons = { SideButton("Close", Modifier.weight(1f), onClick = onClose) }) {
        for (p in board.pictures) LinkRow("Meshtastic's drawing", p, null) { onOpen(BoardGuide.pictureUrl(p)) }
        LinkRow("Search the web for photographs", "Opens in your browser", null) { onOpen(BoardGuide.pictureSearchUrl(board)) }
    }
