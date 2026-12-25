package org.mobilemeshflasher.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.launch
import org.mobilemeshflasher.app.databinding.ActivityConfigBinding
import org.mobilemeshflasher.core.meshcore.ConfigField
import org.mobilemeshflasher.core.meshcore.ConfigFile
import org.mobilemeshflasher.core.meshcore.FieldKind
import org.mobilemeshflasher.core.meshcore.MeshCoreFields
import org.mobilemeshflasher.core.meshcore.NodeConfig
import org.mobilemeshflasher.core.meshcore.Reading
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The settings form for a MeshCore repeater, room server or sensor, built from what the node reports. */
class ConfigActivity : AppCompatActivity() {
    private lateinit var b: ActivityConfigBinding
    private val vm: ConfigViewModel by viewModels()

    /** The input for each setting currently on screen: an EditText, or a Spinner for a choice. */
    private val inputs = linkedMapOf<String, View>()
    private var shownGeneration = -1
    private var pendingSave: String? = null

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) load(uri) }
    private val createFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = pendingSave
        pendingSave = null
        if (uri != null && json != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                vm.log("Saved the settings on screen to a file.")
                toast("Saved")
            } catch (e: Exception) {
                toast("Could not save: ${e.message}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityConfigBinding.inflate(layoutInflater)
        setContentView(b.root)
        vm.simulate = BuildConfig.DEBUG && intent.getBooleanExtra("simulate", false)

        b.connectButton.setOnClickListener { vm.connect() }
        b.loadButton.setOnClickListener { openFile.launch(arrayOf("*/*")) }
        b.saveButton.setOnClickListener { save() }
        b.writeButton.setOnClickListener { confirmWrite(restart = false) }
        b.writeRebootButton.setOnClickListener { confirmWrite(restart = true) }
        b.clockButton.setOnClickListener { vm.setClock() }
        b.advertButton.setOnClickListener { vm.advert() }
        b.rebootButton.setOnClickListener {
            AlertDialog.Builder(this).setTitle("Restart node").setMessage("Restart the node now? Changes not yet written are lost.")
                .setPositiveButton("Restart") { _, _ -> vm.restart() }.setNegativeButton("Cancel", null).show()
        }
        b.configCopyLog.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Mobile Mesh Flasher settings log", vm.state.value.log))
            toast("Log copied")
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { vm.state.collect { render(it) } }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun render(s: ConfigState) {
        b.configStatus.text = s.status
        b.configProgress.progress = s.progress
        b.configLog.text = s.log
        b.connectButton.text = if (s.connected) "Read settings again" else "Connect and read settings"
        val show = if (s.connected) View.VISIBLE else View.GONE
        for (v in listOf(b.infoCard, b.fileRow, b.formContainer, b.actionRows)) v.visibility = show
        for (v in listOf(b.connectButton, b.loadButton, b.saveButton, b.writeButton, b.writeRebootButton, b.clockButton, b.advertButton, b.rebootButton)) {
            v.isEnabled = !s.busy
        }
        s.info?.let { info ->
            b.infoText.text = listOfNotNull(
                "Firmware: ${info.firmware ?: "unknown"}",
                "Board: ${info.board ?: "unknown"}",
                "Role: ${info.roleText ?: "unknown"}",
                info.bootloader?.let { "Bootloader: $it" },
                info.publicKey?.let { "Public key: $it" },
            ).joinToString("\n")
        }
        if (s.connected && s.generation != shownGeneration) {
            shownGeneration = s.generation
            buildForm(s)
        }
    }

    // ---- the form ------------------------------------------------------------------------------

    private fun label(text: String, style: Int, top: Int = 0) = TextView(this).apply {
        setTextAppearance(style)
        this.text = text
        setPadding(0, dp(top), 0, 0)
    }

    private fun buildForm(s: ConfigState) {
        b.formContainer.removeAllViews()
        inputs.clear()
        val missing = mutableListOf<String>()
        for ((section, fields) in s.fields.groupBy { it.section }) {
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }
            column.addView(label(section, R.style.Type_Section))
            var shown = 0
            for (field in fields) {
                val reading = s.readings[field.key]
                if (reading == Reading.Unsupported) { missing += field.label; continue }
                val current = (reading as? Reading.Value)?.value
                column.addView(label(field.label, R.style.Type_Muted, top = 12))
                val input = if (field.kind == FieldKind.CHOICE) choice(field, current) else textInput(field, current)
                inputs[field.key] = input
                column.addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                if (field.key == "radio") {
                    column.addView(MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                        text = "Choose a regional preset"
                        setOnClickListener { choosePreset() }
                    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                }
                shown++
            }
            if (shown == 0) continue
            val card = MaterialCardView(this).apply { addView(column) }
            b.formContainer.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
        if (missing.isNotEmpty()) {
            b.formContainer.addView(label("Not offered by this firmware: ${missing.joinToString(", ")}.", R.style.Type_Muted, top = 12))
        }
    }

    private fun textInput(field: ConfigField, current: String?) = EditText(this).apply {
        setText(current ?: "")
        hint = field.hint.ifEmpty { if (current == null && field.kind != FieldKind.SECRET) "not read from the node" else "" }
        textSize = 15f
        setSingleLine(true)
        inputType = when (field.kind) {
            FieldKind.NUMBER -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            FieldKind.SECRET -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
    }

    /** A choice the node holds that is not in the usual list is kept as an option, never silently replaced. */
    private fun choice(field: ConfigField, current: String?): Spinner {
        val options = buildList {
            if (current == null) add(NOT_READ)
            addAll(field.choices)
            if (current != null && current !in field.choices) add(current)
        }
        return Spinner(this).apply {
            adapter = ArrayAdapter(this@ConfigActivity, android.R.layout.simple_spinner_item, options).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(options.indexOf(current ?: NOT_READ).coerceAtLeast(0))
            minimumHeight = dp(48)
        }
    }

    /** What the form currently says, by setting key. A choice left on "not read" is absent. */
    private fun formValues(): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for ((key, view) in inputs) when (view) {
            is EditText -> out[key] = view.text.toString()
            is Spinner -> (view.selectedItem as? String)?.takeIf { it != NOT_READ }?.let { out[key] = it }
        }
        return out
    }

    private fun setValue(key: String, value: String): Boolean {
        when (val view = inputs[key] ?: return false) {
            is EditText -> view.setText(value)
            is Spinner -> {
                @Suppress("UNCHECKED_CAST")
                val adapter = view.adapter as ArrayAdapter<String>
                var at = (0 until adapter.count).firstOrNull { adapter.getItem(it) == value }
                if (at == null) { adapter.add(value); at = adapter.count - 1 }
                view.setSelection(at)
            }
        }
        return true
    }

    private fun choosePreset() {
        val presets = MeshCoreFields.presets
        AlertDialog.Builder(this)
            .setTitle("Regional preset")
            .setItems(presets.map { "${it.title}\n${it.radio}" }.toTypedArray()) { _, which ->
                setValue("radio", presets[which].radio)
                toast("Filled in ${presets[which].title}. Check it matches your local mesh, then write.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- writing -------------------------------------------------------------------------------

    private fun confirmWrite(restart: Boolean) {
        val s = vm.state.value
        val changes = NodeConfig.changesBetween(formValues(), s.readings, s.fields)
        if (changes.isEmpty()) {
            if (restart) vm.restart() else toast("Nothing on the form differs from the node.")
            return
        }
        NodeConfig.problemIn(changes)?.let { why ->
            AlertDialog.Builder(this).setTitle("Cannot write").setMessage(why).setPositiveButton("OK", null).show()
            return
        }
        val lines = changes.joinToString("\n") { (field, value) ->
            val before = (s.readings[field.key] as? Reading.Value)?.value
            when {
                field.kind == FieldKind.SECRET -> "• ${field.label}: will be changed"
                before == null -> "• ${field.label}: “$value”"
                else -> "• ${field.label}: “$before” → “$value”"
            }
        }
        val tail = if (restart) "\n\nThe node restarts afterwards." else if (changes.any { it.first.rebootToApply }) "\n\nThe radio change takes effect after a restart." else ""
        AlertDialog.Builder(this)
            .setTitle("Write ${changes.size} setting(s)")
            .setMessage(lines + tail)
            .setPositiveButton("Write") { _, _ -> vm.write(changes, restart) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- files ---------------------------------------------------------------------------------

    private fun save() {
        val values = formValues().toMutableMap()
        val typedPassword = values["password"].orEmpty().isNotEmpty()
        fun write(includePassword: Boolean) {
            if (!includePassword) values.remove("password")
            val info = vm.state.value.info
            val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
            pendingSave = ConfigFile(values, info?.roleText, info?.firmware, stamp).toJson()
            val base = values["name"].orEmpty().replace(Regex("[^A-Za-z0-9._ -]"), "").trim().ifEmpty { "node" }
            createFile.launch("$base.meshconfig.json")
        }
        if (!typedPassword) { values.remove("password"); write(false); return }
        AlertDialog.Builder(this)
            .setTitle("Include the admin password?")
            .setMessage("You typed a new admin password. Saving it puts it in the file as plain text, readable by anyone who gets the file.")
            .setPositiveButton("Include it") { _, _ -> write(true) }
            .setNegativeButton("Leave it out") { _, _ -> write(false) }
            .show()
    }

    private fun load(uri: Uri) {
        val file = try {
            val text = contentResolver.openInputStream(uri)?.use { input ->
                val bytes = input.readBytes()
                if (bytes.size > 1024 * 1024) throw IllegalStateException("the file is too large to be a configuration")
                String(bytes, Charsets.UTF_8)
            } ?: throw IllegalStateException("the file could not be opened")
            ConfigFile.parse(text)
        } catch (e: Exception) {
            AlertDialog.Builder(this).setTitle("Cannot load").setMessage(e.message ?: "The file could not be read.").setPositiveButton("OK", null).show()
            return
        }
        val s = vm.state.value
        val skipped = mutableListOf<String>()
        var applied = 0
        for ((key, value) in file.settings) {
            if (setValue(key, value)) applied++ else skipped += MeshCoreFields.byKey(key)?.label ?: key
        }
        val differing = NodeConfig.changesBetween(formValues(), s.readings, s.fields).size
        val message = StringBuilder("Filled in $applied setting(s) from the file; $differing differ from this node. Nothing is written until you press Write.")
        if (skipped.isNotEmpty()) message.append("\n\nNot offered by this node's firmware, so left out: ${skipped.joinToString(", ")}.")
        val nodeRole = s.info?.roleText
        if (file.role != null && nodeRole != null && file.role != nodeRole) {
            message.append("\n\nNote: the file was saved from a ${file.role}; this node is a $nodeRole.")
        }
        if ("name" in file.settings) message.append("\n\nThe node name came from the file too. Change it if this is a different node.")
        vm.log("Loaded a settings file: $applied filled in, $differing differ from the node.")
        AlertDialog.Builder(this).setTitle("Settings loaded").setMessage(message).setPositiveButton("OK", null).show()
    }

    companion object {
        private const val NOT_READ = "(not read)"
    }
}
