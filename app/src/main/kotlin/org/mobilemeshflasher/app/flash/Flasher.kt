package org.mobilemeshflasher.app.flash

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.node.NodeMemory
import org.mobilemeshflasher.app.online.Downloads
import org.mobilemeshflasher.app.usb.Foreground
import org.mobilemeshflasher.app.usb.UsbAccess
import org.mobilemeshflasher.app.usb.asLost
import org.mobilemeshflasher.core.Assessment
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.BoardChoice
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.BootState
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.DriveInfo
import org.mobilemeshflasher.core.Firmware
import org.mobilemeshflasher.core.FirmwareName
import org.mobilemeshflasher.core.FirmwareRole
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.FlashOptions
import org.mobilemeshflasher.core.FlashSetup
import org.mobilemeshflasher.core.Lookalikes
import org.mobilemeshflasher.core.Offer
import org.mobilemeshflasher.core.Said
import org.mobilemeshflasher.core.Uf2Drive
import org.mobilemeshflasher.core.UsbBoard
import org.mobilemeshflasher.core.UsbTouch

/** Where a file is up to while it is being read. [downloaded] is how many bytes of it have come, for one that is being fetched. */
data class Reading(val name: String, val percent: Int?, val downloaded: Long? = null)

/** A release zip that is open, and the board picked from it, if one has been. */
class BundleState(val open: OpenBundle, val target: String? = null, val notes: List<String> = emptyList(), /** The list of boards is showing. */ val asking: Boolean = true)

/**
 * Everything about flashing that outlives the screen: what is plugged in, the files and choices, and the run
 * in progress. It belongs to the app, not to a screen, so turning the phone, leaving the app, or closing its
 * screen does not touch a board being written.
 */
class Flasher(private val context: Context, val usb: UsbAccess, val log: LogBook, private val foreground: Foreground) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loader = FileLoader(context)
    private val store = RunStore(context)

    private val setup = MutableStateFlow(FlashSetup())
    /** The setup and what can be said about it. Worked out off the main thread: it unpacks the file. */
    val assessment: StateFlow<Assessment> = setup.map { Assessment(it) }.stateIn(scope, SharingStarted.Eagerly, Assessment(FlashSetup()))

    /** The boards on the USB port. */
    val cable: StateFlow<List<UsbBoard>> = setup.map { it.cable }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, emptyList())

    val reading = MutableStateFlow<Reading?>(null)
    val bundle = MutableStateFlow<BundleState?>(null)
    val run = MutableStateFlow<FlashRun?>(null)
    /** Goes up each time a file comes from another app, so the main screen can be brought up to show it. */
    val arrivals = MutableStateFlow(0)
    /** Something that went wrong outside a run, for the screen to show once. */
    val trouble = MutableStateFlow<String?>(null)

    val isRunning: Boolean get() = run.value.let { it != null && it.outcome == null }

    private val which = WhichBoard(usb, scope, ::recognised)

    /** The question to ask about the board on the cable, when it announces a name two different boards share. */
    val question: StateFlow<Unsure?> = combine(setup, run, which.unsure) { s, r, u ->
        u.takeIf { s.answer == null && s.choice == null && r == null }
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    private var job: Job? = null
    private var loading: Job? = null
    private var forgetting: Job? = null
    @Volatile private var stopRequested = false
    /** The erase was switched on by the kind of firmware, not by the person. */
    private var erasesByItself = false

    init {
        loader.clearLeftovers()
        store.unread()?.let { (last, lines) -> log.restore(lines); run.value = last }
        val changed = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) { look() }
        }
        ContextCompat.registerReceiver(context, changed, IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }, ContextCompat.RECEIVER_EXPORTED)
        look()
    }

    // ---- what is plugged in ------------------------------------------------------------------------------

    /** Looks at the USB port again. */
    fun look() {
        val now = usb.boards()
        setup.update { s ->
            val same = s.cable.size == now.size && s.cable.zip(now).all { (a, b) -> a.path == b.path && a.productName == b.productName }
            if (same) s else s.with(cable = now)
        }
        which.learn(now)
        // a bootloader has the last word on what its board is
        setup.value.answer?.let { a ->
            val proved = now.firstNotNullOfOrNull { b -> if (b.nrfState == BootState.BOOTLOADER) Lookalikes.settledBy(a.question, b.productName) else null }
            if (proved != null && proved !== a.choice) setup.update { it.with(answer = Lookalikes.Answer(a.question, proved, Lookalikes.By.BOOTLOADER)) }
        }
        considerBoard()
        // An answer about "the board on the cable" belongs to that board. One restarting into its bootloader
        // also leaves USB for a moment, so wait and see whether anything comes back.
        forgetting?.cancel()
        if (now.isEmpty() && setup.value.let { it.answer != null || it.said != null }) forgetting = scope.launch {
            delay(5000)
            if (!isRunning && usb.boards().isEmpty()) setup.update { it.with(answer = null, said = null) }
        }
    }

    /** The firmware on the board on the cable says it was built for [words]. The lists of boards put what fits that first. */
    fun boardSaid(words: String?, boards: List<Board> = Boards.named(words)) {
        if (words.isNullOrBlank() || boards.isEmpty() || setup.value.cable.isEmpty()) return
        setup.update { it.with(said = Said(words, boards)) }
    }

    private fun nrfOnCable(): UsbBoard? = setup.value.cable.firstOrNull { it.family == ChipFamily.NRF52840 }

    /** Settles which board is on the cable if its name leaves that open. Not during a run, when it comes and goes. */
    private fun considerBoard() {
        if (isRunning) return
        which.consider(if (setup.value.let { it.answer == null && it.choice == null }) nrfOnCable() else null)
    }

    fun choose(choice: BoardChoice?) {
        if (choice != null && setup.value.answer != null) which.remember(nrfOnCable(), null)        // the answer was not right after all
        setup.update { it.with(choice = choice, answer = null) }
        considerBoard()
    }

    /** What the board on the cable calls itself, and what part of it says so. */
    private fun calledItself(board: UsbBoard?) = "The ${if (board?.nrfState == BootState.BOOTLOADER) "board's bootloader" else "firmware on the board"} calls it “${board?.productName}”"

    fun answer(answer: Lookalikes.Answer) {
        val board = nrfOnCable()
        which.stopAsking()
        log.add("${calledItself(board)}; you said it is a ${answer.short}.")
        which.remember(board, answer.choice)
        setup.update { it.with(answer = answer) }
    }

    /** The app knew the board on the cable from before. */
    private fun recognised(answer: Lookalikes.Answer, board: UsbBoard) {
        log.add("${calledItself(board)}, but ${if (answer.by == Lookalikes.By.BOOTLOADER) "its bootloader is a ${answer.short}'s" else "you have said before that it is a ${answer.short}"}, so it is taken for that.")
        setup.update { if (it.answer == null && it.choice == null) it.with(answer = answer) else it }
    }

    fun askFirmware() = which.askFirmware(setup.value.cable)

    /** Whether it is settled which board is on the cable, as it has to be before a flash. If not, the question is put now. */
    fun boardIsSettled(): Boolean {
        val board = nrfOnCable() ?: return true
        val s = setup.value
        if (s.answer != null || s.choice != null || Lookalikes.questionFor(board.productName) == null) return true
        which.askNow(board)
        return setup.value.answer != null
    }

    fun setOptions(change: (FlashOptions) -> FlashOptions) = setup.update { it.with(options = change(it.options)) }

    // ---- files -----------------------------------------------------------------------------------------

    /** Takes a file another app handed over. */
    fun receive(uri: Uri) {
        if (isRunning) { trouble.value = "A board is being flashed. Open the file again when that is done."; return }
        arrivals.value++
        load(uri)
    }

    fun load(uri: Uri) {
        if (isRunning) return
        loading?.cancel()
        loading = scope.launch(Dispatchers.IO) {
            try {
                when (val loaded = loader.load(uri) { name, percent -> reading.value = Reading(name, percent) }) {
                    is FileLoader.Loaded.Single -> { closeBundle(); use(loaded.firmware) }
                    is FileLoader.Loaded.Release -> {
                        closeBundle()
                        val b = loaded.open.bundle
                        log.add("Opened %s: Meshtastic %s for %d boards.".format(b.name, b.version, b.targets.size))
                        bundle.value = BundleState(loaded.open)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.add("Could not read the file: ${e.message}")
                trouble.value = "That file could not be read: ${e.message}."
            } finally {
                reading.value = null
            }
        }
    }

    /** Fetches [offer] and makes it the file to flash. */
    fun fetch(offer: Offer, downloads: Downloads) {
        if (isRunning) return
        loading?.cancel()
        reading.value = Reading(offer.title, null, 0)
        loading = scope.launch(Dispatchers.IO) {
            try {
                var shown = 0L
                val got = downloads.fetch(offer) { done, of ->
                    ensureActive()                                      // the person has had enough of waiting
                    if (done - shown > 40_000 || done == of) { shown = done; reading.value = Reading(offer.title, if (of > 0) (done * 100 / of).toInt() else null, done) }
                }
                ensureActive()
                closeBundle()
                log.add("${if (got.kept) "Took from the phone" else "Downloaded"} ${offer.publisher.title} ${offer.version} for ${offer.title}:")
                use(got.main, got.extras)
                for (extra in got.extras) log.add("  and %s (%,d bytes)".format(extra.name, extra.bytes.size))
                for (note in got.notes) log.add("  Note: $note")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                log.add("Could not download ${offer.title}: ${e.message}")
                trouble.value = "The download did not work. ${e.message ?: "The connection was lost."}"
            } finally {
                if (isActive) reading.value = null
            }
        }
    }

    fun stopLoading() { loading?.cancel(); reading.value = null }

    /**
     * Makes [firmware] the file to flash. A new file is a new decision, so what was set for the old one goes:
     * a write address chosen by hand, and a board picked from the list that cannot take this kind of file.
     */
    private fun use(firmware: Firmware, extras: List<Firmware> = emptyList()) {
        log.add("Loaded %s (%,d bytes): %s".format(firmware.name, firmware.bytes.size, firmware.kind.label))
        val family = firmware.kind.family
        val stale = setup.value.choice?.board?.takeIf { family != null && it.family != family }
        if (stale != null) log.add("The board you chose (${stale.label}) does not take this kind of file, so the choice was cleared.")
        // a Conduit is installed on an erased board; what comes after it is not, unless that is asked for again
        val conduit = FirmwareName.parse(firmware.name).role == FirmwareRole.CONDUIT
        setup.update { it.with(firmware = firmware, extras = extras, choice = if (stale != null) null else it.choice, options = it.options.copy(offset = null, eraseFirst = if (conduit) true else if (erasesByItself) false else it.options.eraseFirst)) }
        erasesByItself = conduit
    }

    /** Takes the files for [target] out of the open release zip, as if they had been picked by hand. */
    fun pickFromBundle(target: String) {
        val state = bundle.value ?: return
        bundle.value = BundleState(state.open, state.target, state.notes, asking = false)
        reading.value = Reading(target, null)
        loading?.cancel()
        loading = scope.launch(Dispatchers.IO) {
            try {
                val pick = state.open.bundle.select(target)
                log.add("From ${state.open.bundle.name}, for $target:")
                use(pick.main, pick.extras)
                for (extra in pick.extras) log.add("  and %s (%,d bytes)".format(extra.name, extra.bytes.size))
                for (note in pick.notes) log.add("  Note: $note")
                bundle.value = BundleState(state.open, target, pick.notes, asking = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.add("Could not take $target from the zip: ${e.message}")
                trouble.value = "Could not take $target from the zip: ${e.message}"
            } finally {
                reading.value = null
            }
        }
    }

    /** Shows or hides the list of boards in the open zip. Backing out before picking any closes the zip. */
    fun askBundle(asking: Boolean) {
        val state = bundle.value ?: return
        if (!asking && state.target == null) closeBundle() else bundle.value = BundleState(state.open, state.target, state.notes, asking)
    }

    private fun closeBundle() { bundle.value?.open?.close(); bundle.value = null }

    fun clearFile() { closeBundle(); setup.update { it.with(firmware = null, extras = emptyList(), options = it.options.copy(offset = null)) } }

    fun addExtra(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            try {
                val extra = loader.loadOne(uri)
                setup.update { it.with(extras = it.extras.filter { e -> e.name != extra.name } + extra) }
                log.add("Added extra file %s (%,d bytes)".format(extra.name, extra.bytes.size))
            } catch (e: Exception) {
                log.add("Could not read the file: ${e.message}")
                trouble.value = "That file could not be read: ${e.message}."
            }
        }
    }

    fun clearExtras() = setup.update { it.with(extras = emptyList()) }

    /**
     * Asks the firmware on a Pico to restart into its bootloader, which shows the drive a file is copied to. The
     * core both projects build their Pico firmware on does this; a blank Pico is in its bootloader already.
     */
    fun askPicoForDrive() {
        scope.launch(Dispatchers.IO) {
            val pico = usb.boards().firstOrNull { it.family == ChipFamily.RP2 && !it.showsDrive } ?: return@launch
            try {
                log.add("Asking the Pico to restart into its bootloader.")
                usb.open(pico).use { UsbTouch.send(it) }
                usb.await(6000) { it.family == ChipFamily.RP2 && it.showsDrive } ?: throw FlashException("The Pico did not restart into its bootloader. Unplug it, hold its BOOTSEL button and plug it back in.")
            } catch (e: Exception) {
                log.add("The Pico could not be restarted: ${e.message}")
                trouble.value = e.message ?: "The Pico could not be restarted."
            }
        }
    }

    // ---- flashing --------------------------------------------------------------------------------------

    fun flash() {
        val a = Assessment(setup.value)
        if (!a.isReady || a.usesDrive) return
        start(a, "---- Flashing ${a.setup.firmware!!.name} to ${a.board!!.label} ----") { tracker ->
            if (a.board!!.family == ChipFamily.ESP32) {
                val conduit = a.name?.role == FirmwareRole.CONDUIT
                EspJob(usb, tracker, if (conduit) listOf(ConduitStart.STEP) else emptyList()).flash(a)
                Outcome.SUCCESS to if (conduit) ConduitStart(usb, tracker, NodeMemory(context)).listen() else "Written, and checked against the file. If the board does not restart by itself, press its RESET button."
            } else {
                NrfJob(usb, tracker).flash(a)
            }
        }
    }

    /** What the bootloader drive at [tree] says, and whether the chosen file may go on it. Call off the main thread. */
    fun checkDrive(tree: Uri): Pair<Uf2Drive.Verdict, DriveInfo>? {
        val s = setup.value
        val board = assessment.value.board ?: return null
        val text = DriveCopier(context.contentResolver).readInfo(tree)
        val verdict = Uf2Drive.check(text, board, s.firmware ?: return null)
        val info = DriveInfo.parse(text.orEmpty())
        log.add(if (verdict.refusal != null) "Drive not used: ${verdict.refusal}" else "Drive: ${info.model ?: "?"} (${info.boardId ?: "?"}), bootloader ${info.bootloader ?: "?"}")
        return verdict to info
    }

    fun copyToDrive(tree: Uri) {
        val a = Assessment(setup.value)
        val firmware = a.setup.firmware ?: return
        start(a, "---- Copying ${firmware.name} to the drive of ${a.board?.label} ----") { DriveJob(context.contentResolver, it).copy(firmware, tree) }
    }

    private fun start(a: Assessment, heading: String, work: suspend (RunTracker) -> Pair<Outcome, String>) {
        if (isRunning) return
        stopRequested = false
        val title = a.setup.firmware!!.name
        run.value = FlashRun(title, emptyList(), SystemClock.elapsedRealtime())
        log.add(heading)
        val tracker = RunTracker({ change -> run.update { it?.let(change) } }, log::add) { stopRequested }
        job = scope.launch(Dispatchers.IO) {
            which.letGo()
            store.begun(title)
            val notifier = launch { keepAlive(title) }
            try {
                val (outcome, text) = work(tracker)
                tracker.finish(outcome, text, if (outcome == Outcome.SUCCESS) nextStep(a) else NextStep.NOTHING)
            } catch (e: Exception) {
                val why = when {
                    e is StoppedException || e is CancellationException ->
                        if (tracker.hasWritten) "Stopped part-way. The board has only part of the new firmware, so it will not start until it is flashed again." else "Stopped before anything was written."
                    e is FlashException -> e.message ?: "It did not work."
                    else -> "The connection to the board was lost (${e.asLost()}). If the cable came loose, plug it back in and try again." +
                        if (tracker.hasWritten) " The board has only part of the new firmware until then." else ""
                }
                log.add("FAILED: $why")
                tracker.finish(Outcome.FAILED, why)
            } finally {
                notifier.cancel()
                // If nobody is looking the answer is kept, and before the service is let go: an app that was swiped
                // away is closed right then.
                if (foreground.visible) store.clear() else run.value?.let { store.ended(it, log.lines.value.takeLast(60)); DoneNotice.show(context, it) }
                FlashService.stop(context)
                look()
            }
        }
    }

    /** Has Android keep the app running, from when it has access to the board, and shows progress in the notification. */
    private suspend fun keepAlive(title: String) {
        var shown = -1
        var started = false
        while (true) {
            delay(500)
            val r = run.value ?: return
            if (!started && (r.steps.firstOrNull()?.state == StepState.DONE || r.steps.size == 2)) { started = true; FlashService.start(context, title) }
            val percent = (r.fraction * 100).toInt()
            if (started && percent != shown) { shown = percent; FlashService.update(context, title, percent) }
        }
    }

    private fun nextStep(a: Assessment): NextStep = when {
        a.isBootloaderUpdate -> NextStep.FLASH_FIRMWARE
        a.name?.role?.hasCommandLine == true -> NextStep.NODE_SETTINGS
        a.name?.role == FirmwareRole.CONDUIT -> NextStep.CONDUIT
        a.name?.project == "MeshCore" -> NextStep.MESHCORE_APP
        a.name?.project == "Meshtastic" -> NextStep.MESHTASTIC_APP
        else -> NextStep.NOTHING
    }

    /** Asks the run to stop at its next step. */
    fun stop() { if (run.value?.canStop == true) stopRequested = true }

    /** The result has been on the screen, so it need not be kept. */
    fun markSeen() { if (!isRunning) store.clear() }

    /** Puts a finished run away. */
    fun dismissRun() { if (!isRunning) run.value = null }
}
