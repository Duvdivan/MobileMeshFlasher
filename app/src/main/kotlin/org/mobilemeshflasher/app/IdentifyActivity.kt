package org.mobilemeshflasher.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.launch
import org.mobilemeshflasher.core.Board
import org.mobilemeshflasher.core.BoardGuide
import org.mobilemeshflasher.core.ChipFamily
import org.mobilemeshflasher.core.esp.EspChip

/**
 * A guide to working out which board is on the cable. It asks the board what it can, narrows the two
 * projects' lists to the boards that fit, lets the user narrow further by maker, and then points at
 * pictures and at what to look for. It never writes to the board.
 */
class IdentifyActivity : AppCompatActivity() {
    private val vm: IdentifyViewModel by viewModels()
    private lateinit var root: LinearLayout
    private var maker: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_identify)
        root = findViewById(R.id.identifyRoot)
        // Debug builds can be shown a board without one on the cable: --es simulate "ESP32_S3,8,10C4EA60"
        if (BuildConfig.DEBUG) intent.getStringExtra("simulate")?.split(',')?.let { p ->
            vm.showFor(EspChip.valueOf(p[0]), p.getOrNull(1)?.toIntOrNull(), p.getOrNull(2)?.toLongOrNull(16), readFromBoard = true)
        }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { vm.state.collect { render(it) } } }
    }

    override fun onResume() { super.onResume(); vm.look() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, style: Int = R.style.Type_Body, top: Int = 0) = TextView(this).apply {
        setTextAppearance(style); text = s; setPadding(0, dp(top), 0, 0)
    }

    private fun button(label: String, enabled: Boolean, onClick: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label; isAllCaps = false; isEnabled = enabled; setOnClickListener { onClick() }
        }

    private fun card(title: String, build: LinearLayout.() -> Unit) {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        column.addView(text(title, R.style.Type_Section))
        column.build()
        root.addView(MaterialCardView(this).apply { addView(column) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
    }

    private fun makerOf(b: Board) = b.maker.trim().split(' ').firstOrNull().orEmpty().ifEmpty { "Other" }

    private fun render(s: IdentifyState) {
        root.removeAllViews()
        root.addView(text("Identify my board", R.style.Type_Heading))
        root.addView(text("USB rarely names a board outright. This guide asks the board what it can, shortens the list to the boards that fit, and then you finish by looking at it. Nothing here writes to the board.", R.style.Type_Muted, top = 4))
        if (s.status.isNotEmpty()) root.addView(text(s.status, R.style.Type_Body, top = 10))

        card("What the cable says") {
            addView(text(if (s.devices.isEmpty()) "No board found on USB." else s.devices.joinToString("\n") { "Found: $it" }, R.style.Type_Muted, top = 4))
            addView(button("Look again", !s.busy) { vm.look() })
        }

        card("Step 1: ask the board") {
            when (s.family) {
                ChipFamily.NRF52840 -> {
                    addView(text(if (s.sameName.isEmpty()) "This nRF52 board announces itself as “${s.usbName ?: "nothing"}”, a name no board in the lists uses. Go by the checklist below."
                        else "This board announces itself as “${s.usbName}”. ${s.sameName.size} boards in the lists announce that name. They are flashed the same way but take different firmware, so which one you have still matters.", R.style.Type_Muted, top = 4))
                }
                ChipFamily.RP2 -> addView(text("A Pico-family board. Its drive says which chip it has (RP2040 or RP2350) when you copy a file to it.", R.style.Type_Muted, top = 4))
                else -> {
                    addView(text("An ESP32 board only announces its USB chip. Reading the chip tells its exact type and flash size, which rules out every board built on something else. The board restarts once.", R.style.Type_Muted, top = 4))
                    addView(button("Read the chip (writes nothing)", !s.busy) { vm.readChip() })
                    addView(text("No board to hand, or it will not answer? Pick the chip, if you know it:", R.style.Type_Muted, top = 8))
                    val chips = listOf<EspChip?>(null) + EspChip.entries
                    addView(Spinner(this@IdentifyActivity).apply {
                        adapter = ArrayAdapter(this@IdentifyActivity, android.R.layout.simple_spinner_item, chips.map { it?.label ?: "Choose a chip" }).apply {
                            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                        }
                        onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, position: Int, id: Long) {
                                chips[position]?.let { vm.showFor(it, null, null, readFromBoard = false) }
                            }
                            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
                        }
                    })
                }
            }
            s.chipFound?.let { addView(text(it, R.style.Type_Body, top = 10)) }
            addView(text("If the board is running MeshCore repeater, room server or sensor firmware, the firmware can say what it was built for:", R.style.Type_Muted, top = 10))
            addView(button("Ask the firmware", !s.busy) { vm.askFirmware() })
            s.firmwareSays?.let { addView(text(it, R.style.Type_Body, top = 6)) }
        }

        val boards: List<Pair<Board, String>> =
            if (s.family == ChipFamily.NRF52840) s.sameName.map { it to "" }
            else s.candidates.map { c -> c.board to ((if (c.strength == BoardGuide.Strength.MATCHES) "Fits: " else "Possible: ") + c.notes.joinToString("; ")) }
        if (boards.isEmpty()) {
            if (s.chipFound != null) card("No board fits") { addView(text("No board in the lists has that chip with that much flash or less. It may be a board neither project lists.", R.style.Type_Muted, top = 4)) }
        } else {
            val makers = boards.map { makerOf(it.first) }.distinct().sorted()
            if (maker != null && maker !in makers) maker = null
            card("Step 2: who made it?") {
                addView(text("The maker's name or logo is nearly always printed on the board or its shield. ${boards.size} boards fit so far.", R.style.Type_Muted, top = 4))
                val options = listOf<String?>(null) + makers
                addView(Spinner(this@IdentifyActivity).apply {
                    adapter = ArrayAdapter(this@IdentifyActivity, android.R.layout.simple_spinner_item,
                        options.map { m -> if (m == null) "Any maker (${boards.size})" else "$m (${boards.count { makerOf(it.first) == m }})" }).apply {
                        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    }
                    setSelection(options.indexOf(maker).coerceAtLeast(0))
                    onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, position: Int, id: Long) {
                            if (options[position] != maker) { maker = options[position]; render(vm.state.value) }
                        }
                        override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
                    }
                })
            }
            val shown = boards.filter { maker == null || makerOf(it.first) == maker }
            card("Step 3: compare with your board (${shown.size})") {
                addView(text("Tap a board for pictures. Best fits are first.", R.style.Type_Muted, top = 4))
                for ((board, why) in shown) {
                    val name = board.label + if (board.aliases.isNotEmpty()) "  (also: ${board.aliases.joinToString(", ")})" else ""
                    addView(LinearLayout(this@IdentifyActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, dp(10), 0, dp(10)); isClickable = true
                        setBackgroundResource(android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId)
                        addView(text(name))
                        if (why.isNotEmpty()) addView(text(why, R.style.Type_Muted).apply { textSize = 12f })
                        addView(text(if (board.pictures.isEmpty()) "Search for pictures" else "Pictures", R.style.Type_Muted).apply { textSize = 12f; setTextColor(0xFF60A5FA.toInt()) })
                        setOnClickListener { pictures(board) }
                    })
                    addView(View(this@IdentifyActivity).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
                }
                if (s.family != ChipFamily.NRF52840 && BoardGuide.espBoardsWithoutChip.isNotEmpty()) {
                    addView(text("Not placed, because their chip is not published: " + BoardGuide.espBoardsWithoutChip.joinToString(", ") { it.label } + ".", R.style.Type_Muted, top = 10).apply { textSize = 12f })
                }
            }
        }

        card("How to be sure") {
            BoardGuide.checklist.forEachIndexed { i, line -> addView(text("${i + 1}. $line", R.style.Type_Muted, top = 6)) }
        }
        root.addView(text("This guide shortens the list from published data, which has gaps. It cannot confirm a board: that is for you to do before flashing.", R.style.Type_Muted, top = 14).apply { textSize = 12f })
    }

    /** Pictures are not kept in the app: they belong to their projects and makers, so they open in the browser. */
    private fun pictures(board: Board) {
        val items = board.pictures.map { "Meshtastic's drawing: $it" to BoardGuide.pictureUrl(it) } + ("Search the web for pictures of it" to BoardGuide.pictureSearchUrl(board))
        AlertDialog.Builder(this).setTitle(board.label)
            .setItems(items.map { it.first }.toTypedArray()) { _, which ->
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(items[which].second))) }
                catch (e: Exception) { Toast.makeText(this, "No browser found.", Toast.LENGTH_LONG).show() }
            }
            .setNegativeButton("Close", null).show()
    }
}
