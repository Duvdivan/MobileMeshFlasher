package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.mobilemeshflasher.app.identify.IdentifyState
import org.mobilemeshflasher.app.online.Downloads
import org.mobilemeshflasher.app.online.Shelf
import org.mobilemeshflasher.core.Assessment
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.BoardSource
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.FirmwareFamily
import org.mobilemeshflasher.core.FirmwareRole
import org.mobilemeshflasher.core.Offer
import org.mobilemeshflasher.core.Publisher
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The app's own question before it first goes online. Android has none: it grants this at installation, without a word. */
@Composable
fun AskOnline(onYes: () -> Unit, onNo: () -> Unit) =
    Sheet("Let the app use the internet?", onNo, Icon.Cloud, buttons = { SideButton("Not now", Modifier.weight(1f), onClick = onNo); MainButton("Allow", Modifier.weight(1f).tag("allowOnline"), onClick = onYes) }) {
        Body("It is offline unless you allow this, and then goes online only for these things, when you use them:")
        Body("•  Firmware: lists and files from the projects' own pages, on GitHub, on the observer project's server and on MeshOMatic.")
        Body("•  The map: pictures and place search from OpenStreetMap.")
        Body("•  A MeshOMatic Conduit: how it stands on the site, if you ask for that. It sends the Conduit's public key.")
        Body("•  A Conduit's log: to MeshOMatic, if you choose to send it.")
        Body("Nothing else about you, your boards or your nodes is sent. Like any website, those servers see your phone's internet address, and which file or part of the map it asks for.")
        Small("You can switch this off again at the bottom of the main screen.")
    }

/** The boards the one on the cable may be, going by what was chosen, what its firmware said, or what USB says. */
internal fun likelyBoards(a: Assessment): List<Board> = when (a.source) {
    BoardSource.CHOICE, BoardSource.ANSWER -> listOfNotNull(a.board)
    BoardSource.USB_NAME -> a.setup.said?.boards ?: a.devices.firstOrNull()?.productName.let { n -> Boards.sharingNameWith(n) + Boards.detectEsp32(n) }.ifEmpty { listOfNotNull(a.board) }
    else -> a.setup.said?.boards.orEmpty()
}

private const val EASYSKYMESH = "https://easyskymesh.com"

/** The latest firmware, by kind, then by who makes it, then by what it makes of the board; the board on the cable comes first. Tapping one fetches it and makes it the file to flash. */
@Composable
fun DownloadScreen(a: Assessment, asking: IdentifyState, onAsk: () -> Unit, downloads: Downloads, start: Publisher, onFetch: (Offer) -> Unit, onSite: (String) -> Unit, onBack: () -> Unit) {
    var family by rememberSaveable { mutableStateOf(start.family) }
    var publisher by rememberSaveable { mutableStateOf<Publisher?>(start) }                     // null: EasySkyMesh, which has nothing to list
    var wanted by rememberSaveable { mutableStateOf(FirmwareRole.REPEATER) }
    val shelves by downloads.shelves.collectAsStateWithLifecycle()
    val kept by downloads.kept.collectAsStateWithLifecycle()
    LaunchedEffect(publisher) { publisher?.let { downloads.look(it) } }
    val shelf = publisher?.let { shelves[it] }
    val offers = (shelf as? Shelf.Ready)?.offers.orEmpty()
    val roles = remember(offers) { offers.mapNotNull { it.role }.distinct().sortedBy { ORDER.indexOf(it) } }
    val role = if (roles.isEmpty()) null else if (wanted in roles) wanted else roles.first()
    val shown = offers.filter { it.role == role }
    val likely = remember(a) { likelyBoards(a) }
    val matching = shown.filter { o -> likely.any(o::fits) }

    fun row(o: Offer) = Pick(o.title, listOfNotNull("v${o.version}".takeIf { o.version.firstOrNull()?.isDigit() == true } ?: o.version, day(o.published), o.remark, size(o), "on this phone".takeIf { o.key in kept }).joinToString("  ·  "),
        "${o.title} ${o.word} ${o.board?.label.orEmpty()} ${o.board?.aliases.orEmpty().joinToString(" ")} ${o.board?.maker.orEmpty()}".lowercase().replace('_', ' '), false) { onFetch(o) }

    PickList("Get the latest firmware", "Tap your board to download it", "Search the boards",
        matching.takeIf { it.isNotEmpty() }?.let { "For the board on the cable" to it.map(::row) }, (shown - matching.toSet()).map(::row), onBack,
        filters = {
            Tabs(FirmwareFamily.entries, family, { it.label }, Modifier.padding(top = 10.dp), { "kind.${it.name}" }) { f -> if (f != family) { family = f; publisher = Publisher.entries.first { it.family == f } } }
            val makers = Publisher.entries.filter { it.family == family }
            if (makers.size > 1) Chips("From") {
                for (p in makers) {
                    Filter(p.label, publisher == p, Modifier.tag("from.${p.name}")) { publisher = p }
                    if (p == Publisher.CONDUIT) Filter("EasySkyMesh", publisher == null, Modifier.tag("from.EASYSKYMESH")) { publisher = null }
                }
            }
            if (roles.size > 1) Chips("For a") { for (r in roles) Filter(r.label, r == role) { wanted = r } }
            publisher?.let { p ->
                Small(p.about, modifier = Modifier.padding(top = 6.dp))
                Small("Made by ${p.by}. See its page", Ink.Blue, Modifier.fillMaxWidth().clickable(onClickLabel = "Open its page", role = Role.Button) { onSite(p.home) }.tag("madeBy").padding(vertical = 5.dp))
            }
            AskFirmwareRow(a, asking, onAsk)
        },
        instead = when {
            publisher == null -> { {
                Body("EasySkyMesh's low-power builds of MeshCore are made to order: its website builds the file for your board when you ask for it. So there is no ready-made file for the app to fetch.")
                Body("Pick your board there, build and download the file, then open it with this app.", Ink.Muted)
                MainButton("Open easyskymesh.com", Modifier.fillMaxWidth(), Icon.Outside) { onSite(EASYSKYMESH) }
            } }
            shelf is Shelf.Failed -> { {
                Note(shelf.why, NoteKind.FAULT, Modifier.tag("shelfFailed"))
                SideButton("Try again", Modifier.fillMaxWidth(), Icon.Refresh) { publisher?.let { downloads.look(it, again = true) } }
            } }
            shelf !is Shelf.Ready -> { { Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), Ink.Blue, 2.4.dp); Body("Asking for the ${publisher?.title} list…", Ink.Muted) } } }
            else -> null
        })
}

/** A row of chips that scrolls sideways, after a word that says what it chooses. */
@Composable
private fun Chips(name: String, chips: @Composable () -> Unit) = Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Small(name); chips() }

private val ORDER = listOf(FirmwareRole.REPEATER, FirmwareRole.ROOM_SERVER, FirmwareRole.COMPANION_BLUETOOTH, FirmwareRole.COMPANION_USB, FirmwareRole.COMPANION_WIFI, FirmwareRole.COMPANION, FirmwareRole.SENSOR, FirmwareRole.KISS_MODEM)

/** 2026-12-03 as the phone writes dates. */
private fun day(date: String): String? = try { LocalDate.parse(date).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) } catch (_: Exception) { null }

/** What a download comes to. Of a release zip only a few files are taken, so its own size says nothing. */
private fun size(o: Offer): String? = o.file.size.takeIf { it > 0 && o.target == null }?.let { if (it >= 1 shl 20) "%.1f MB".format(it / 1048576f) else "${it / 1024} KB" }

/** Leads from the settings of a node that is no observer, or from no node at all, to the firmware that makes one. */
@Composable
fun ObserverInvite(text: String, onGet: (() -> Unit)?) = Panel {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Badge(Icon.Cloud, Ink.Blue)
        Column(Modifier.weight(1f)) {
            Text("Observer", color = Ink.White, style = MaterialTheme.typography.titleSmall)
            Small(text, modifier = Modifier.padding(top = 2.dp))
        }
    }
    if (onGet != null) SideButton("Get observer firmware", Modifier.fillMaxWidth().padding(top = 12.dp).tag("getObserver"), Icon.Save, onClick = onGet)
}
