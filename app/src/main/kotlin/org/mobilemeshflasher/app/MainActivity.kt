package org.mobilemeshflasher.app

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.databinding.ActivityMainBinding
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.Boards
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.Firmware

class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private val vm: FlashViewModel by viewModels()

    /** A board picked from the list. It overrides what the app works out for itself, until the app is closed. */
    private var manualBoard: Board? = null

    /** True when [manualBoard] came from answering a "which of these two is it?" question, not from the list. */
    private var manualFromQuestion = false

    /** The answer given for the board on the cable when it announces a name two different boards share. */
    private var lookalike: Pair<org.mobilemeshflasher.core.Lookalikes.Question, org.mobilemeshflasher.core.Lookalikes.Choice>? = null
    private var asking = false

    /** The board in effect: the one picked by hand, else the one worked out from the cable and the file. */
    private var board: Board? = null
    private val bauds = listOf(921600, 460800, 115200)
    private val flashSizes = listOf<Long?>(null, 4L shl 20, 8L shl 20, 16L shl 20, 32L shl 20)

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.loadFirmware(uri)
    }

    private val pickExtra = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.addExtra(uri)
    }

    private val pickDrive = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) checkDrive(uri)
    }

    private val usbChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            render(vm.state.value)
            if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED) return
            // An answer about "the board on the cable" belongs to that board. A board restarting into its
            // bootloader also leaves USB for a moment, so wait and see whether anything comes back.
            b.root.postDelayed({
                if (!vm.state.value.busy && vm.usb.boards().isEmpty()) {
                    lookalike = null
                    if (manualFromQuestion) { manualBoard = null; manualFromQuestion = false }
                    render(vm.state.value)
                }
            }, 5000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.baudSpinner.adapter = adapter(bauds.map { "$it baud" })
        b.offsetSpinner.adapter = adapter(offsetLabels(null))
        b.flashSizeSpinner.adapter = adapter(flashSizes.map { if (it == null) "Read it from the chip (recommended)" else "${it shr 20} MB, if the chip cannot say" })
        b.boardButton.setOnClickListener { chooseBoard() }

        b.refreshButton.setOnClickListener { render(vm.state.value) }
        b.settingsButton.setOnClickListener { startActivity(Intent(this, ConfigActivity::class.java)) }
        b.consoleButton.setOnClickListener { startActivity(Intent(this, ConsoleActivity::class.java)) }
        b.browseButton.setOnClickListener { pickFile.launch(arrayOf("*/*")) }
        b.flashButton.setOnClickListener { if (board?.family == ChipFamily.RP2) startDriveCopy() else confirmFlash() }
        b.driveButton.setOnClickListener { startDriveCopy() }
        b.addExtraButton.setOnClickListener { pickExtra.launch(arrayOf("*/*")) }
        b.clearExtrasButton.setOnClickListener { vm.clearExtras() }
        b.eraseCheck.setOnCheckedChangeListener { _, _ -> render(vm.state.value) }
        // The wordmark: "Mobile" quieter, "Mesh Flasher" in white with the last word in the accent colour.
        // The typeface is set here, not in the layout: the theme's text style would otherwise win.
        b.titleText.typeface = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.oxanium)
        b.titleText.fontVariationSettings = "'wght' 800"
        b.titleText.text = android.text.SpannableString("Mobile Mesh Flasher").apply {
            setSpan(android.text.style.ForegroundColorSpan(0xFF9CA3AF.toInt()), 0, 6, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.ForegroundColorSpan(0xFF60A5FA.toInt()), 12, 19, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        b.aboutText.text = "Mobile Mesh Flasher ${BuildConfig.VERSION_NAME}\n" +
            "Flashes MeshCore and Meshtastic firmware, and bootloaders, onto ESP32, nRF52 and Pico mesh radios over USB. " +
            "It also sets up MeshCore repeaters, room servers and sensors. " +
            "It uses no network, location or storage permission. Source code, releases and issues:"
        // The link in the About section and the cherry by the title both open the project's GitHub page.
        val openRepo = View.OnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(REPO_URL)))
            } catch (e: Exception) {
                Toast.makeText(this, "No browser found. The address is $REPO_URL", Toast.LENGTH_LONG).show()
            }
        }
        b.repoLink.setOnClickListener(openRepo)
        b.sourcesButton.setOnClickListener { showFirmwareSources() }
        b.identifyButton.setOnClickListener { startActivity(Intent(this, IdentifyActivity::class.java)) }
        b.riskBanner.setOnClickListener { showRiskNotice(firstRuns = false) }
        // The notice is put in front of new users the first three times the app is opened.
        val prefs = getPreferences(Context.MODE_PRIVATE)
        val shown = prefs.getInt(PREF_RISK_SHOWN, 0)
        if (savedInstanceState == null && shown < RISK_NOTICE_RUNS) {
            prefs.edit().putInt(PREF_RISK_SHOWN, shown + 1).apply()
            showRiskNotice(firstRuns = true)
        }
        b.cherryIcon.setOnClickListener(openRepo)
        b.copyLogButton.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Mobile Mesh Flasher log", vm.state.value.log))
            Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { vm.state.collect { render(it) } }
        }
        val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        ContextCompat.registerReceiver(this, usbChanged, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    override fun onResume() {
        super.onResume()
        render(vm.state.value)
    }

    override fun onDestroy() {
        unregisterReceiver(usbChanged)
        super.onDestroy()
    }

    /**
     * Picking a board by hand is the exception: the cable and the file normally say everything needed.
     * The list opens on the nRF52 models, the only boards whose model changes anything; ESP32 and Pico
     * boards are found by searching, for anyone who wants to see their board's name.
     */
    private fun chooseBoard() {
        class Row(val text: String, val board: Board?)
        val models = Boards.all.filter { it !== Boards.otherEsp32 && it !== Boards.otherNrf52 && it !== Boards.anyPico }
        fun rows(filter: String): List<Row> {
            val words = filter.lowercase().split(' ').filter { it.isNotBlank() }
            val top = listOf(Row("Detect automatically (recommended)", null))
            if (words.isEmpty()) {
                return top + Row("Any ESP32-family board", Boards.otherEsp32) + Row("Any Raspberry Pi Pico board", Boards.anyPico) +
                    models.filter { it.family == ChipFamily.NRF52840 }.map { Row(describe(it), it) }
            }
            return top + models.filter { m -> words.all { w -> (listOf(m.label, m.maker) + m.aliases).any { w in it.lowercase() } } }.map { Row(describe(it), it) }
        }
        val view = layoutInflater.inflate(R.layout.dialog_board_picker, null)
        val list = view.findViewById<android.widget.ListView>(R.id.boardList)
        val search = view.findViewById<android.widget.EditText>(R.id.boardSearch)
        var shown = rows("")
        fun show(filter: String) {
            shown = rows(filter)
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, shown.map { it.text })
        }
        show("")
        val dialog = AlertDialog.Builder(this).setTitle("Choose board by hand").setView(view).setNegativeButton("Cancel", null).create()
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = show(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        list.setOnItemClickListener { _, _, position, _ ->
            manualBoard = shown[position].board
            manualFromQuestion = false
            lookalike = null                     // "Detect automatically" asks again; a choice from the list needs no answer
            dialog.dismiss()
            render(vm.state.value)
        }
        dialog.show()
    }

    private fun describe(board: Board): String = board.label +
        (if (board.aliases.isNotEmpty()) "  (also: ${board.aliases.joinToString(", ")})" else "") +
        when (board.family) {
            ChipFamily.ESP32 -> "  ·  ESP32"
            ChipFamily.NRF52840 -> "  ·  nRF52"
            ChipFamily.RP2 -> "  ·  Pico"
        }

    private var fileBoardId: Pair<Firmware, String?>? = null

    /** The Board-ID a bootloader update file names, or null. */
    private fun bootloaderBoardId(firmware: Firmware): String? {
        fileBoardId?.let { if (it.first === firmware) return it.second }
        val id = try { org.mobilemeshflasher.core.nrf.BootloaderUf2.read(firmware.bytes).boardId } catch (e: Exception) { null }
        fileBoardId = firmware to id
        return id
    }

    /**
     * Some boards say the same thing on USB although they need different firmware. When the board on the
     * cable is one of those, ask once which it is; the answer holds until the board is unplugged.
     */
    private fun askAboutLookalike() {
        if (asking || lookalike != null || manualBoard != null || vm.state.value.busy) return
        val device = vm.usb.boards().firstOrNull { vm.usb.familyOf(it) == ChipFamily.NRF52840 } ?: return
        val question = org.mobilemeshflasher.core.Lookalikes.questionFor(device.productName) ?: return
        asking = true
        fun answer(choice: org.mobilemeshflasher.core.Lookalikes.Choice) {
            asking = false
            lookalike = question to choice
            if (choice.board != null) { manualBoard = choice.board; manualFromQuestion = true }
            vm.log("Board on the cable says “${device.productName}”; you said it is a ${choice.label.substringBefore(',')}.")
            render(vm.state.value)
        }
        AlertDialog.Builder(this).setTitle(question.title).setMessage(question.text).setCancelable(false)
            .setNegativeButton(question.choices[0].label.substringBefore(',')) { _, _ -> answer(question.choices[0]) }
            .setPositiveButton(question.choices[1].label) { _, _ -> answer(question.choices[1]) }
            .show()
    }

    /** A warning when the file's name points at the other board of a look-alike pair than the one the user named. */
    private fun fileNameWarning(firmware: Firmware): String? =
        lookalike?.let { (question, answer) -> org.mobilemeshflasher.core.Lookalikes.fileNameConflict(firmware.name, answer, question) }

    /**
     * Choosing a new file is the newer decision: a board picked by hand for the previous file, of another
     * chip family, no longer applies. A board picked after the file was loaded is kept, and the file is
     * then shown as not fitting it.
     */
    private fun dropStaleHandChoice(firmware: Firmware?) {
        val fileFamily = firmware?.kind?.family ?: return
        val chosen = manualBoard ?: return
        if (chosen.family == fileFamily || manualFromQuestion) return
        vm.log("The board chosen by hand (${chosen.label}) does not take this kind of file, so the choice was cleared.")
        manualBoard = null
    }

    private fun showRiskNotice(firstRuns: Boolean) {
        AlertDialog.Builder(this).setTitle("Use at your own risk")
            .setMessage(RISK_TEXT + if (firstRuns) "\n\nThis notice is shown the first three times the app is opened. It stays one tap away, in the amber box on the main screen." else "")
            .setPositiveButton("I understand", null)
            .setCancelable(!firstRuns)
            .show()
    }

    private fun openInBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "No browser found. The address is $url", Toast.LENGTH_LONG).show()
        }
    }

    /** Where firmware is published. The app itself has no network access, so each opens in the browser. */
    private fun showFirmwareSources() {
        val sources = org.mobilemeshflasher.core.FirmwareSources.all
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, sources.map { it.name }) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val row = (convertView as? android.widget.LinearLayout) ?: android.widget.LinearLayout(context).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(dp(24), dp(12), dp(24), dp(12))
                    addView(android.widget.TextView(context).apply { setTextAppearance(R.style.Type_Body) })
                    addView(android.widget.TextView(context).apply { setTextAppearance(R.style.Type_Muted); textSize = 13f; setPadding(0, dp(2), 0, 0) })
                    addView(android.widget.TextView(context).apply { setTextAppearance(R.style.Type_Muted); textSize = 12f; setTextColor(0xFF60A5FA.toInt()); setPadding(0, dp(2), 0, 0) })
                }
                val source = sources[position]
                (row.getChildAt(0) as android.widget.TextView).text = source.name
                (row.getChildAt(1) as android.widget.TextView).text = source.about
                (row.getChildAt(2) as android.widget.TextView).text = source.url.removePrefix("https://")
                return row
            }
        }
        val dialog = AlertDialog.Builder(this).setTitle("Where to get firmware")
            .setAdapter(adapter) { _, which -> openInBrowser(sources[which].url) }
            .setNegativeButton("Close", null).create()
        dialog.listView.divider = android.graphics.drawable.ColorDrawable(0x33FFFFFF)
        dialog.listView.dividerHeight = dp(1)
        dialog.listView.addFooterView(android.widget.TextView(this).apply {
            setTextAppearance(R.style.Type_Muted); textSize = 12f; setPadding(dp(24), dp(12), dp(24), dp(4))
            text = "Each opens in your browser; download the file, then come back and choose it. Community firmware is made and supported by its own authors."
        }, null, false)
        dialog.show()
    }

    private var bundleDialog: AlertDialog? = null

    /** A release zip for many boards is open: ask which board, with a search box, as for choosing a board by hand. */
    private fun askBundleTarget(s: UiState) {
        val targets = s.bundleTargets
        if (targets == null) {
            // closed by the app, not by the user backing out: this is not a cancellation
            bundleDialog?.let { d -> bundleDialog = null; d.setOnDismissListener(null); d.dismiss() }
            return
        }
        if (bundleDialog != null) return
        val view = layoutInflater.inflate(R.layout.dialog_board_picker, null)
        val list = view.findViewById<android.widget.ListView>(R.id.boardList)
        val search = view.findViewById<android.widget.EditText>(R.id.boardSearch)
        var shown = targets
        fun show(filter: String) {
            val words = filter.lowercase().split(' ').filter { it.isNotBlank() }
            shown = targets.filter { t -> words.all { it in t.second.lowercase() } }
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, shown.map { it.second })
        }
        show("")
        var chosen = false
        val dialog = AlertDialog.Builder(this).setTitle("Which board? (${targets.size} in this zip)").setView(view)
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { bundleDialog = null; if (!chosen) vm.cancelBundle() }
            .create()
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) = show(e?.toString().orEmpty())
            override fun beforeTextChanged(e: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(e: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        list.setOnItemClickListener { _, _, position, _ ->
            chosen = true
            vm.chooseBundleTarget(shown[position].first)
            dialog.dismiss()
        }
        bundleDialog = dialog
        dialog.show()
    }

    private var resolved: Pair<List<Any?>, Board?>? = null

    /**
     * Works out which board is in play. The file says which chip family it is for, and a plugged-in
     * board says what it is on USB; a bootloader update names its own board. Only an nRF52 board's model
     * matters, and when even that cannot be told the app carries on with what it does know.
     */
    private fun resolveBoard(firmware: Firmware?): Board? {
        manualBoard?.let { return it }
        val plugged = vm.usb.boards()
        val key = listOf(firmware) + plugged.map { Triple(it.vendorId, it.productId, it.productName) }
        resolved?.let { if (it.first == key) return it.second }
        // The board on the cable comes first: a file left over from the last board must not decide what
        // this one is. The file decides only when nothing is plugged in or the board's USB id is one that
        // ESP32 and nRF52 boards share.
        val family = plugged.mapNotNull { vm.usb.certainFamily(it) }.distinct().singleOrNull()
            ?: firmware?.kind?.family
            ?: plugged.mapNotNull { vm.usb.familyOf(it) }.distinct().singleOrNull()
        val found = when (family) {
            null -> null
            ChipFamily.ESP32 -> Boards.otherEsp32
            ChipFamily.RP2 -> Boards.anyPico
            ChipFamily.NRF52840 -> {
                val named = if (firmware?.kind == Firmware.Kind.NRF_BOOTLOADER) Boards.forBootloaderId(bootloaderBoardId(firmware)) else null
                named ?: plugged.firstOrNull { vm.usb.familyOf(it) == ChipFamily.NRF52840 }?.let { Boards.detectNrf52(it.productName) } ?: Boards.otherNrf52
            }
        }
        resolved = key to found
        return found
    }

    /**
     * What an ESP32 flash run would write, or why it cannot. Reading the plan involves parsing the files,
     * so the answer is remembered until the files or the address choice change.
     */
    private var planned: Triple<List<Any?>, List<org.mobilemeshflasher.core.esp.EspWrite>?, String?>? = null

    private fun espPlan(s: UiState): Pair<List<org.mobilemeshflasher.core.esp.EspWrite>?, String?> {
        val firmware = s.firmware ?: return null to null
        val key = listOf(firmware, s.extras, b.offsetSpinner.selectedItemPosition)
        planned?.let { if (it.first == key) return it.second to it.third }
        val result = try {
            val image = org.mobilemeshflasher.core.esp.EspImage(firmware.bytes, firmware.name)
            org.mobilemeshflasher.core.esp.EspPlan.build(image, espOptions().offset, s.extras.map { it.name to it.bytes }) to null
        } catch (e: Exception) {
            null to (e.message ?: "These files cannot be flashed together.")
        }
        planned = Triple(key, result.first, result.second)
        return result
    }

    private fun adapter(items: List<String>) =
        ArrayAdapter(this, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

    private fun offsetLabels(firmware: Firmware?): List<String> {
        val auto = if (firmware?.kind == Firmware.Kind.ESP_IMAGE) {
            val image = org.mobilemeshflasher.core.esp.EspImage(firmware.bytes, firmware.name)
            if (image.looksMerged) "Automatic: 0x0 (this is a full image)" else "Automatic: 0x10000 (this is an app-only update)"
        } else "Automatic"
        return listOf(auto, "0x0 (full image: merged / factory .bin)", "0x10000 (app update only)")
    }

    private var shownFirmware: Firmware? = null

    private var noted: Pair<Firmware, String>? = null

    /** What the file says about itself: the chip an ESP32 image is for, or the version and board inside a bootloader. */
    private fun bootloaderNote(firmware: Firmware): String {
        if (firmware.kind == Firmware.Kind.ESP_IMAGE) {
            val image = org.mobilemeshflasher.core.esp.EspImage(firmware.bytes, firmware.name)
            val chip = image.chip?.label ?: "an unknown chip"
            return "\nBuilt for $chip; ${if (image.looksMerged) "full image" else "app-only update"}"
        }
        if (firmware.kind != Firmware.Kind.NRF_BOOTLOADER) return ""
        noted?.let { if (it.first === firmware) return it.second }
        val note = try {
            val info = org.mobilemeshflasher.core.nrf.BootloaderUf2.read(firmware.bytes)
            "\nVersion ${info.version ?: "not stated"}, for ${info.boardId ?: "an unnamed board"}"
        } catch (e: Exception) {
            ""
        }
        noted = firmware to note
        return note
    }

    // Checking a file against a board unpacks it, so remember the answer instead of redoing it on every progress tick.
    private var checked: Triple<Firmware, Board, String?>? = null

    private fun problemFor(firmware: Firmware?, board: Board): String? {
        if (firmware == null) return null
        checked?.let { if (it.first === firmware && it.second == board) return it.third }
        return firmware.problemFor(board).also { checked = Triple(firmware, board, it) }
    }

    private fun render(s: UiState) {
        if (s.firmware !== shownFirmware) dropStaleHandChoice(s.firmware)
        val board = resolveBoard(s.firmware)
        this.board = board
        b.boardButton.text = manualBoard?.let { "Chosen by hand: ${it.label}  ·  change" } ?: "Choose board by hand (optional)"
        showDevice()
        askAboutLookalike()
        askBundleTarget(s)
        val erasable = board?.family == ChipFamily.ESP32 || (board?.family == ChipFamily.NRF52840 && s.firmware?.kind != Firmware.Kind.NRF_BOOTLOADER)
        b.eraseCheck.visibility = if (erasable) View.VISIBLE else View.GONE
        b.espOptions.visibility = if (board?.family == ChipFamily.ESP32) View.VISIBLE else View.GONE
        b.nrfHint.visibility = if (board?.family == ChipFamily.NRF52840) View.VISIBLE else View.GONE

        if (s.firmware !== shownFirmware) {
            shownFirmware = s.firmware
            val keep = b.offsetSpinner.selectedItemPosition.coerceAtLeast(0)
            b.offsetSpinner.adapter = adapter(offsetLabels(s.firmware))
            b.offsetSpinner.setSelection(keep)
        }
        val firmware = s.firmware
        b.fileText.text = if (firmware == null) "No file chosen"
            else "%s\n%,d bytes, %s%s".format(firmware.name, firmware.bytes.size, firmware.kind.label, bootloaderNote(firmware))
        var problem = when {
            firmware == null -> null
            board == null -> firmware.problemFor(Boards.otherEsp32)      // a file of no kind this app knows
            else -> problemFor(firmware, board)
        }
        if (problem == null && erasable && b.eraseCheck.isChecked && board?.family == ChipFamily.NRF52840 && board.appStart !in org.mobilemeshflasher.core.nrf.NrfEraser.worksAt) {
            problem = "Erasing needs to know the board's model, and it could not be recognised from USB. Choose the board by hand, or untick the erase option."
        }
        // Extra files only make sense beside a full ESP32 image, whose partition table says where they go.
        val fullEspImage = board?.family == ChipFamily.ESP32 && firmware?.kind == Firmware.Kind.ESP_IMAGE && problem == null &&
            org.mobilemeshflasher.core.esp.EspImage(firmware.bytes, firmware.name).partitions.isNotEmpty()
        b.extrasRow.visibility = if (fullEspImage) View.VISIBLE else View.GONE
        b.clearExtrasButton.visibility = if (s.extras.isNotEmpty()) View.VISIBLE else View.GONE
        if (fullEspImage && s.extras.isNotEmpty()) {
            val (plan, planProblem) = espPlan(s)
            b.extrasText.visibility = View.VISIBLE
            b.extrasText.text = plan?.drop(1)?.joinToString("\n") { "+ ${it.label} at 0x%X".format(it.offset) } ?: s.extras.joinToString("\n") { "+ ${it.name}" }
            if (planProblem != null) problem = planProblem
        } else {
            b.extrasText.visibility = View.GONE
        }
        b.problemText.text = problem ?: ""
        b.problemText.visibility = if (problem != null) View.VISIBLE else View.GONE

        b.flashButton.isEnabled = !s.busy && firmware != null && problem == null
        b.flashButton.text = when {
            board?.family == ChipFamily.RP2 -> "Copy to the board's drive"
            firmware?.kind == Firmware.Kind.NRF_BOOTLOADER -> "Update bootloader"
            else -> "Flash"
        }
        // An nRF52 .uf2 can also go on the board the way a laptop does it: copied onto the bootloader's drive.
        val driveAlternative = board?.family == ChipFamily.NRF52840 && firmware != null && problem == null && firmware.canCopyToDrive(board)
        b.driveButton.visibility = if (driveAlternative) View.VISIBLE else View.GONE
        b.driveButton.isEnabled = !s.busy
        b.picoHint.visibility = if (board?.family == ChipFamily.RP2) View.VISIBLE else View.GONE
        for (v in listOf(b.boardButton, b.browseButton, b.offsetSpinner, b.eraseCheck, b.baudSpinner, b.flashSizeSpinner, b.refreshButton, b.settingsButton, b.consoleButton, b.addExtraButton, b.clearExtrasButton)) v.isEnabled = !s.busy
        b.progressBar.progress = s.progress
        b.statusText.text = s.status
        b.logText.text = s.log
        if (s.busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Step 1: what is on the cable, and what the app takes it to be. */
    private fun showDevice() {
        val known = vm.usb.boards()
        val board = resolveBoard(vm.state.value.firmware).also { this.board = it }
        val lines = known.map { "Found: " + vm.usb.describe(it) }.toMutableList()
        if (known.isEmpty()) {
            lines += "No board found on USB. Plug it in with a USB-OTG adapter or a USB-C data cable. If it is plugged in and not listed, put it in its bootloader: ESP32, hold BOOT and tap RESET; nRF52, double-tap RESET."
        }
        when {
            board == null -> {}
            manualFromQuestion -> lines += "Board: ${board.label} (you said it is a ${lookalike?.second?.label ?: "different board"})"
            manualBoard != null -> lines += "Board: ${board.label} (chosen by hand)"
            board.family == ChipFamily.ESP32 -> lines += "ESP32-family board. USB does not say which model it is, so the app cannot name it: use firmware made for your board. The exact chip and flash size are read when flashing starts, and firmware built for another chip is refused."
            board.family == ChipFamily.RP2 -> lines += "Pico board: flashed through its USB drive, which says which chip it has."
            board === Boards.otherNrf52 && known.isEmpty() -> lines += "This file is for an nRF52 board. Its model is worked out when one is plugged in."
            board === Boards.otherNrf52 -> lines += "nRF52 board, model not recognised. Update packages (.zip) work as they are. Choose the board by hand to have a .uf2 checked against it or to use the erase option."
            board.id == "bootloader-file" -> lines += "This bootloader is for: ${board.label}"
            lookalike != null -> lines += "Recognised as: ${board.label} (you confirmed it is a ${lookalike?.second?.label?.substringBefore(',')})"
            else -> lines += "Recognised as: ${board.label}"
        }
        if (board != null && known.isNotEmpty() && known.none { vm.usb.couldBe(it, board.family) }) {
            lines += "That is not the kind of board chosen by hand. Check the choice."
        }
        b.deviceText.text = lines.joinToString("\n")
    }

    // ---- copying onto a board's bootloader drive ------------------------------------------------

    private fun startDriveCopy() {
        val board = board ?: return
        val firmware = vm.state.value.firmware ?: return
        if (!firmware.canCopyToDrive(board)) return
        val how = if (board.family == ChipFamily.RP2) {
            "1. Unplug the Pico. Hold its BOOTSEL button and plug it into the phone.\n2. Android offers a drive called RPI-RP2 or RP2350."
        } else {
            "1. With the board plugged into the phone, double-tap its RESET button.\n2. Android offers a drive named after the board."
        }
        AlertDialog.Builder(this)
            .setTitle("Copy to the board's drive")
            .setMessage("$how\n3. On the next screen, open that drive and tap “Use this folder”.\n\nThe app checks the drive is the right board before copying anything.")
            .setPositiveButton("Choose drive") { _, _ -> pickDrive.launch(null) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun checkDrive(tree: android.net.Uri) {
        val board = board ?: return
        val firmware = vm.state.value.firmware ?: return
        lifecycleScope.launch {
            val infoText = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.readDriveInfo(tree) }
            val verdict = org.mobilemeshflasher.core.Uf2Drive.check(infoText, board, firmware)
            if (verdict.refusal != null) {
                vm.log("Drive not used: ${verdict.refusal}")
                AlertDialog.Builder(this@MainActivity).setTitle("Not copied").setMessage(verdict.refusal).setPositiveButton("OK", null).show()
                return@launch
            }
            val info = org.mobilemeshflasher.core.DriveInfo.parse(infoText.orEmpty())
            vm.log("Drive: ${info.model ?: "?"} (${info.boardId ?: "?"}), bootloader ${info.bootloader ?: "?"}")
            val text = StringBuilder("Copy ${firmware.name}\nto the drive of “${info.model ?: info.boardId}”?")
            text.append("\n\nBootloader on the board now: ${info.bootloader ?: "not stated"}")
            if (firmware.kind == Firmware.Kind.NRF_BOOTLOADER) {
                text.append("\n\nThis replaces the board's bootloader. Keep it powered and the cable still until the app says it is done. The board's firmware is normally kept.")
            }
            verdict.warning?.let { text.append("\n\nCHECK THIS: $it") }
            text.append("\n\nThe app cannot know that this file is the one meant for your exact board. Use at your own risk.")
            AlertDialog.Builder(this@MainActivity)
                .setTitle(if (firmware.kind == Firmware.Kind.NRF_BOOTLOADER) "Are you sure you have the right bootloader?" else "Are you sure you have the right firmware?")
                .setMessage(text)
                .setPositiveButton("Yes, copy it") { _, _ -> vm.copyToDrive(board, tree) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun espOptions(): EspOptions {
        val offset = when (b.offsetSpinner.selectedItemPosition) { 1 -> 0x0L; 2 -> 0x10000L; else -> null }
        return EspOptions(
            offset, b.eraseCheck.isChecked, bauds[b.baudSpinner.selectedItemPosition.coerceAtLeast(0)],
            flashSizes[b.flashSizeSpinner.selectedItemPosition.coerceAtLeast(0)], manualBoard != null,
        )
    }

    /** A bootloader update is the one operation here that can leave a board unusable, so it gets its own warning. */
    private fun confirmBootloader(firmware: Firmware, board: Board) {
        val image = try {
            firmware.dfuImage(board)
        } catch (e: Exception) {
            Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
            return
        }
        val text = StringBuilder()
        text.append("Replace the bootloader with\n${image.version ?: firmware.name}?")
        text.append(if (manualFromQuestion) "\n\nBoard: ${board.label} (you said it is a ${lookalike?.second?.label})" else if (manualBoard != null) "\n\nBoard chosen by hand: ${board.label}" else "\n\nThis file is a bootloader for: ${board.label}. Only continue if that is the board on the cable.")
        // Running firmware says which board family it is; if that family does not take this bootloader, say so.
        val attached = vm.usb.find(ChipFamily.NRF52840)
        val seen = attached?.let { Boards.detectNrf52(it.productName) }
        val wanted = bootloaderBoardId(firmware)
        if (manualFromQuestion) {
            text.append("\n\nThe board calls itself “${attached?.productName}” because it carries the other board's bootloader. That is expected, and is what this update replaces.")
        } else if (seen != null && seen.bootloaders.isNotEmpty() && seen.bootloaders.none { it.boardId == wanted }) {
            text.append("\n\nCHECK THIS: the board on USB calls itself “${attached.productName}”, which looks like ${seen.label}, and that takes ${seen.bootloaders.joinToString(" or ") { it.boardId }}, not $wanted.")
        }
        fileNameWarning(firmware)?.let { text.append("\n\nCHECK THIS: $it") }
        text.append("\n\n• A bootloader for the wrong board, or a cable pulled at the wrong moment, can leave the board needing a debug probe to recover.")
        text.append("\n• Use a good cable, keep the board powered, and do not touch it until the app says it is done.")
        text.append("\n• The board's firmware is erased by this update. Afterwards an OTAFIX bootloader stays off USB, waiting for a Bluetooth update: the app will ask you to double-tap RESET, and then you flash firmware. Saved settings are normally kept.")
        AlertDialog.Builder(this)
            .setTitle("Are you sure you have the right bootloader?")
            .setMessage(text)
            .setPositiveButton("Yes, update bootloader") { _, _ -> vm.flash(board, espOptions()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmFlash() {
        val firmware = vm.state.value.firmware ?: return
        val board = board ?: return
        val options = espOptions()
        val text = StringBuilder("Write ${firmware.name}\nto ${board.label}?")
        val sure = if (board.family == ChipFamily.ESP32 && manualBoard == null)
            "The app cannot tell which ESP32 board this is. It checks the chip, not the board, so firmware for another board with the same chip would be written too."
        else "The app checks what it can, but it cannot know that this file is the one meant for your exact board."
        text.append("\n\n$sure Use at your own risk.")
        if (firmware.kind == Firmware.Kind.NRF_BOOTLOADER) {
            confirmBootloader(firmware, board)
            return
        }
        if (board.family == ChipFamily.ESP32) {
            val offset = options.offset ?: org.mobilemeshflasher.core.esp.EspImage(firmware.bytes, firmware.name).autoOffset
            text.append("\n\nWrite address: 0x%X. The chip is identified first; firmware built for a different chip is refused.".format(offset))
            espPlan(vm.state.value).first?.drop(1)?.takeIf { it.isNotEmpty() }?.let { extra ->
                text.append("\n\nAlso written:\n" + extra.joinToString("\n") { "• ${it.label} at 0x%X".format(it.offset) })
            }
            if (options.eraseFirst) text.append("\n\nThe whole flash will be erased first. Every setting and identity on the board is lost.")
        } else {
            text.append("\n\nThe board's current firmware is replaced. Keep the cable still until it finishes.")
            if (options.eraseFirst) text.append("\n\nEverything on the chip is erased first: old firmware, settings, identity and contacts. The board goes off USB for about 20 seconds while it erases. A separate flash chip, where a few boards keep a companion's contacts, is not reached.")
        }
        fileNameWarning(firmware)?.let { text.append("\n\nCHECK THIS: $it") }
        AlertDialog.Builder(this)
            .setTitle("Are you sure you have the right firmware?")
            .setMessage(text)
            .setPositiveButton("Yes, flash it") { _, _ -> vm.flash(board, options) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        const val REPO_URL = "https://github.com/Duvdivan/MobileMeshFlasher"
        private const val PREF_RISK_SHOWN = "risk_notice_shown"
        private const val RISK_NOTICE_RUNS = 3
        private const val RISK_TEXT =
            "This app writes firmware and bootloaders to radio boards. That can go wrong, and when it does the app " +
            "cannot always put it right.\n\n" +
            "• Firmware made for a different board can leave yours not working, or driving its radio wrongly, until the right firmware is flashed.\n" +
            "• A bootloader for the wrong board, or a cable pulled during a bootloader update, can leave a board that only a debug probe can recover.\n" +
            "• The app checks what it can: the chip, the flash size, and the board where USB reveals it. It often cannot tell exactly which board you have, and it cannot know whether a file is right for it.\n" +
            "• Erasing a board removes its settings, identity and contacts for good.\n\n" +
            "You are responsible for choosing the right file for your exact board. The app is free, open-source software provided as it is, with no warranty of any kind; its authors are not liable for damaged boards or lost data."
    }
}
