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
        override fun onReceive(context: Context, intent: Intent) = showDevice()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.baudSpinner.adapter = adapter(bauds.map { "$it baud" })
        b.offsetSpinner.adapter = adapter(offsetLabels(null))
        b.flashSizeSpinner.adapter = adapter(flashSizes.map { if (it == null) "Read it from the chip (recommended)" else "${it shr 20} MB, if the chip cannot say" })
        board = getPreferences(Context.MODE_PRIVATE).getString(PREF_BOARD, null)?.let { Boards.byId(it) }
        b.boardButton.setOnClickListener { chooseBoard() }

        b.refreshButton.setOnClickListener { showDevice() }
        b.settingsButton.setOnClickListener { startActivity(Intent(this, ConfigActivity::class.java)) }
        b.consoleButton.setOnClickListener { startActivity(Intent(this, ConsoleActivity::class.java)) }
        b.browseButton.setOnClickListener { pickFile.launch(arrayOf("*/*")) }
        b.flashButton.setOnClickListener { if (board?.family == ChipFamily.RP2) startDriveCopy() else confirmFlash() }
        b.driveButton.setOnClickListener { startDriveCopy() }
        b.addExtraButton.setOnClickListener { pickExtra.launch(arrayOf("*/*")) }
        b.clearExtrasButton.setOnClickListener { vm.clearExtras() }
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
        showDevice()
    }

    override fun onDestroy() {
        unregisterReceiver(usbChanged)
        super.onDestroy()
    }

    /**
     * A searchable list of every board. When something is plugged in, boards of its kind come first:
     * the app can tell an ESP32 board from an nRF52 one by its USB id, but not which model it is.
     */
    private fun chooseBoard() {
        val plugged = vm.usb.devices().mapNotNull { vm.usb.familyOf(it) }.distinct().singleOrNull()
        val ordered = Boards.all.sortedBy { if (plugged != null && it.family != plugged) 1 else 0 }
        val view = layoutInflater.inflate(R.layout.dialog_board_picker, null)
        val list = view.findViewById<android.widget.ListView>(R.id.boardList)
        val search = view.findViewById<android.widget.EditText>(R.id.boardSearch)
        var shown = ordered
        fun show(filter: String) {
            val words = filter.lowercase().split(' ').filter { it.isNotBlank() }
            shown = ordered.filter { b -> words.all { it in b.label.lowercase() || it in b.maker.lowercase() || it in b.source.lowercase() } }
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, shown.map { describe(it) })
        }
        show("")
        val dialog = AlertDialog.Builder(this).setTitle("Choose board").setView(view).setNegativeButton("Cancel", null).create()
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = show(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        list.setOnItemClickListener { _, _, position, _ ->
            board = shown[position]
            getPreferences(Context.MODE_PRIVATE).edit().putString(PREF_BOARD, shown[position].id).apply()
            dialog.dismiss()
            render(vm.state.value)
        }
        dialog.show()
    }

    private fun describe(board: Board): String = board.label + when (board.family) {
        ChipFamily.ESP32 -> "  ·  ESP32"
        ChipFamily.NRF52840 -> "  ·  nRF52"
        ChipFamily.RP2 -> "  ·  Pico"
    } + if (board.source.isNotEmpty()) "  ·  ${board.source} list" else ""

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
        val board = board
        b.boardButton.text = board?.let { describe(it) } ?: "Choose board"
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
            board == null -> if (firmware != null) "Choose the board this file is for." else null
            firmware == null -> null
            else -> problemFor(firmware, board)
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

    private fun showDevice() {
        val known = vm.usb.boards()
        val chosen = board
        val mismatch = chosen != null && known.isNotEmpty() && known.none { vm.usb.couldBe(it, chosen.family) }
        b.deviceText.text = when {
            known.isEmpty() -> "No board found on USB. Plug it in with a USB-OTG adapter or a USB-C data cable. If it is plugged in and not listed, put it in its bootloader: ESP32, hold BOOT and tap RESET; nRF52, double-tap RESET."
            else -> known.joinToString("\n") { "Found: " + vm.usb.describe(it) } +
                if (mismatch) "\nThat is not the kind of board chosen above. Check the board choice." else ""
        }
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
            AlertDialog.Builder(this@MainActivity)
                .setTitle(if (firmware.kind == Firmware.Kind.NRF_BOOTLOADER) "Update bootloader" else "Copy firmware")
                .setMessage(text)
                .setPositiveButton("Copy") { _, _ -> vm.copyToDrive(board, tree) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun espOptions(): EspOptions {
        val offset = when (b.offsetSpinner.selectedItemPosition) { 1 -> 0x0L; 2 -> 0x10000L; else -> null }
        return EspOptions(
            offset, b.eraseCheck.isChecked, bauds[b.baudSpinner.selectedItemPosition.coerceAtLeast(0)],
            flashSizes[b.flashSizeSpinner.selectedItemPosition.coerceAtLeast(0)],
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
        text.append("Replace the bootloader on ${board.label} with\n${image.version ?: firmware.name}?")
        val attached = vm.usb.find(ChipFamily.NRF52840)?.productName.orEmpty()
        val other = listOf("4631", "3401").firstOrNull { it in attached && it !in board.label && board.label.startsWith("RAK") }
        if (other != null) {
            text.append("\n\nCHECK THIS: the board on USB calls itself “$attached”, but you chose ${board.label}. Only continue if you are sure which board it is.")
        }
        text.append("\n\n• A bootloader for the wrong board, or a cable pulled at the wrong moment, can leave the board needing a debug probe to recover.")
        text.append("\n• Use a good cable, keep the board powered, and do not touch it until the app says it is done.")
        text.append("\n• The board's firmware is erased by this update. Flash firmware again afterwards; saved settings are normally kept.")
        AlertDialog.Builder(this)
            .setTitle("Update bootloader")
            .setMessage(text)
            .setPositiveButton("Update bootloader") { _, _ -> vm.flash(board, espOptions()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmFlash() {
        val firmware = vm.state.value.firmware ?: return
        val board = board ?: return
        val options = espOptions()
        val text = StringBuilder("Write ${firmware.name}\nto ${board.label}?")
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
        }
        AlertDialog.Builder(this)
            .setTitle("Flash firmware")
            .setMessage(text)
            .setPositiveButton("Flash") { _, _ -> vm.flash(board, options) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        private const val PREF_BOARD = "board_id"
    }
}
