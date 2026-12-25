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
        b.keyButton.setOnClickListener { identityKeyMenu() }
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
        for (v in listOf(b.connectButton, b.loadButton, b.saveButton, b.writeButton, b.writeRebootButton, b.clockButton, b.advertButton, b.rebootButton, b.keyButton)) {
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
        s.newPublicKey?.let { public ->
            vm.keyShown()
            AlertDialog.Builder(this).setTitle("Identity key changed")
                .setMessage("The node accepted the key.\n\nNew public key:\n$public\n\nIt takes effect when the node restarts. Other nodes and apps will then see this as a new node: anything that knew the old public key (contacts, saved logins, neighbour lists) has to learn the new one.")
                .setPositiveButton("Restart node now") { _, _ -> vm.restart() }.setNegativeButton("Later", null).show()
        }
        s.revealedKey?.let { key ->
            vm.keyShown()
            showIdentityKey(key)
        }
        if (s.connected && s.generation != shownGeneration) {
            shownGeneration = s.generation
            buildForm(s)
            advisePathHash(s)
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
                if (field.kind == FieldKind.CHOICE && field.hint.isNotEmpty()) {
                    // A list has nowhere to show a hint, so it goes underneath; in amber when the node is on the setting advised against.
                    column.addView(label(field.hint, R.style.Type_Muted).apply {
                        textSize = 12f
                        if (field.key == org.mobilemeshflasher.core.meshcore.PathHash.KEY && org.mobilemeshflasher.core.meshcore.PathHash.isOneByte(reading)) setTextColor(0xFFFBBF24.toInt())
                    })
                }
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
        // Each preset is a row of its own: the name, then its radio settings smaller and dimmer beneath,
        // with room and a rule between one preset and the next.
        val adapter = object : android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, presets.map { it.title }) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(24), dp(14), dp(24), dp(14))
                    addView(TextView(context).apply { setTextAppearance(R.style.Type_Body) })
                    addView(TextView(context).apply { setTextAppearance(R.style.Type_Mono); typeface = android.graphics.Typeface.MONOSPACE; setPadding(0, dp(3), 0, 0); alpha = 0.7f })
                }
                val preset = presets[position]
                val parts = preset.radio.split(',')
                (row.getChildAt(0) as TextView).text = preset.title
                (row.getChildAt(1) as TextView).text =
                    if (parts.size == 4) "${parts[0]} MHz  ·  ${parts[1]} kHz  ·  SF${parts[2]}  ·  CR${parts[3]}" else preset.radio
                return row
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Regional preset")
            .setAdapter(adapter) { _, which ->
                setValue("radio", presets[which].radio)
                toast("Filled in ${presets[which].title}. Check it matches your local mesh, then write.")
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.listView.divider = android.graphics.drawable.ColorDrawable(0x33FFFFFF)
        dialog.listView.dividerHeight = dp(1)
        dialog.show()
    }

    // ---- path hash advice ---------------------------------------------------------------------

    /** The node this advice was last shown for, so each node is asked about once and not after every write. */
    private var pathHashAdvisedFor: String? = null

    /** A node still on MeshCore's default 1-byte path hash gets a strong nudge towards 2 or 3 bytes. */
    private fun advisePathHash(s: ConfigState) {
        val advice = org.mobilemeshflasher.core.meshcore.PathHash
        val field = s.fields.firstOrNull { it.key == advice.KEY } ?: return
        if (!advice.isOneByte(s.readings[advice.KEY])) return
        val node = s.info?.publicKey ?: "unknown node"
        if (pathHashAdvisedFor == node) return
        pathHashAdvisedFor = node
        fun switchTo(value: String) = vm.write(listOf(field to value), restart = false)
        AlertDialog.Builder(this).setTitle(advice.TITLE).setMessage(advice.ADVICE)
            .setPositiveButton(advice.better[0].second) { _, _ -> switchTo(advice.better[0].first) }
            .setNeutralButton(advice.better[1].second) { _, _ -> switchTo(advice.better[1].first) }
            .setNegativeButton("Keep 1 byte", null)
            .show()
    }

    // ---- identity key --------------------------------------------------------------------------

    private fun identityKeyMenu() {
        val options = arrayOf("Generate a new random key", "Enter a key", "Show this node's key, to back it up")
        AlertDialog.Builder(this).setTitle("Identity key")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> confirmNewKey(org.mobilemeshflasher.core.meshcore.IdentityKey.generate(ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }), generated = true)
                    1 -> enterKey()
                    else -> AlertDialog.Builder(this).setTitle("Show identity key")
                        .setMessage("The private key is the node's identity. Anyone who has it can pose as this node. It is shown on screen only: not written to the log, and never put in a saved settings file.")
                        .setPositiveButton("Show") { _, _ -> vm.revealIdentityKey() }.setNegativeButton("Cancel", null).show()
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun enterKey() {
        val input = EditText(this).apply {
            hint = "128 hex characters"
            typeface = android.graphics.Typeface.MONOSPACE
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
        }
        val box = LinearLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) }
        AlertDialog.Builder(this).setTitle("Enter a key")
            .setMessage("Paste a MeshCore private key: 128 hex characters, as another node shows with “Show this node's key” or `get prv.key`.")
            .setView(box)
            .setPositiveButton("Continue") { _, _ ->
                val problem = org.mobilemeshflasher.core.meshcore.IdentityKey.problemWith(input.text.toString())
                if (problem != null) toast(problem) else confirmNewKey(input.text.toString(), generated = false)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmNewKey(key: String, generated: Boolean) {
        val what = if (generated) "Give this node a new, random identity?" else "Give this node the identity in the key you entered?"
        AlertDialog.Builder(this).setTitle("Change identity key")
            .setMessage("$what\n\nIts public key changes, so other nodes and apps will see it as a different node. The key it has now is replaced; back it up first if you may want it again.\n\nThe node checks the key and keeps its old one if it refuses.")
            .setPositiveButton("Change key") { _, _ -> vm.setIdentityKey(key) }.setNegativeButton("Cancel", null).show()
    }

    private fun showIdentityKey(key: String) {
        val text = TextView(this).apply {
            setTextAppearance(R.style.Type_Mono); typeface = android.graphics.Typeface.MONOSPACE
            this.text = key.chunked(32).joinToString("\n"); setTextIsSelectable(true); setPadding(dp(24), dp(12), dp(24), 0)
        }
        AlertDialog.Builder(this).setTitle("This node's private key").setView(text)
            .setPositiveButton("Copy") { _, _ ->
                val clip = ClipData.newPlainText("MeshCore private key", key)
                // ask Android not to show the key in its clipboard preview
                clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
                toast("Private key copied. Paste it somewhere safe, then clear the clipboard.")
            }
            .setNegativeButton("Close", null).show()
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
