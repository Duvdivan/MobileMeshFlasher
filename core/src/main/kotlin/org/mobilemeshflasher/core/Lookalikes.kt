package org.mobilemeshflasher.core

/**
 * Boards that announce the same name on USB but need different firmware, so the user has to say which
 * one is on the cable.
 *
 * One pair is known. RAK3401 boards (the 1 W core) have been found shipped carrying the RAK4631's
 * bootloader, and Meshtastic's RAK3401 firmware announces the RAK4631's name as well, so a RAK3401 can
 * look exactly like a RAK4631 in its bootloader and in firmware. The two take different firmware and
 * different bootloader updates. Seen on several new RAK3401 boards, 2026-12.
 *
 * It only goes that way round. Nothing puts the RAK3401's name on a RAK4631 by itself, so a RAK3401 bootloader
 * settles the question, and so does firmware that says it was built for a RAK3401.
 */
object Lookalikes {
    class Choice(
        val label: String,
        /** The board to treat it as, or null to keep what the USB name gave. */
        val board: Board?,
        /** The model number that firmware and bootloader files for this board carry in their names. */
        val fileWord: String,
    )

    class Question(val title: String, val text: String, val choices: List<Choice>)

    /** Who answered. */
    enum class By { PERSON, /** The person, the last time this very board was plugged in. */ MEMORY, /** The board's own bootloader. */ BOOTLOADER }

    /** A question that has been answered. */
    class Answer(val question: Question, val choice: Choice, val by: By = By.PERSON) {
        /** The answer without its explanation: "RAK4631". */
        val short: String get() = choice.label.substringBefore(',')
    }

    private const val FIRMWARE_NAME = "wiscore rak4631 board"
    private val rakNames = setOf(FIRMWARE_NAME, "wisblock rak4631")

    private val rak3401: Board? by lazy {
        Boards.all.firstOrNull { b -> b.bootloaders.any { it.boardId == "WisBlock-RAK3401-Board" } }
    }

    /** The question to put to the user about a board announcing itself as [productName], or null if there is none. */
    fun questionFor(productName: String?): Question? {
        if (productName?.trim()?.lowercase() !in rakNames) return null
        val other = rak3401 ?: return null
        return Question(
            "RAK4631 or RAK3401?",
            (if (productName?.trim()?.lowercase() == FIRMWARE_NAME) "The firmware on this board calls it “${productName.trim()}”. That is the firmware's word, not the board's: some firmware made for the RAK3401, the 1 W core, uses the same name."
            else "This board's bootloader calls it “${productName?.trim()}”. RAK3401 boards, the 1 W core, are often shipped with that same bootloader.") +
                " The two need different firmware, so which is it?",
            listOf(
                Choice("RAK4631, or a board built on one", null, "4631"),
                Choice("RAK3401 (1 W)", other, "3401"),
            ),
        )
    }

    /** The choice that a bootloader calling itself [bootloaderName] proves, or null if it proves nothing. */
    fun settledBy(question: Question, bootloaderName: String?): Choice? =
        question.choices.firstOrNull { c -> c.board?.bootloaders?.any { it.model.isNotEmpty() && it.model.equals(bootloaderName?.trim(), ignoreCase = true) } == true }

    /** The choice proved by firmware that says it was built for [hardware], such as "RAK3401"; or null if that proves nothing. */
    fun settledByFirmware(question: Question, hardware: String?): Choice? =
        question.choices.firstOrNull { c -> c.board != null && hardware != null && c.fileWord in hardware && question.choices.none { it !== c && it.fileWord in hardware } }

    /**
     * Why a flash has to stop, now that the board has restarted into a bootloader calling itself [bootloaderName]
     * and that contradicts [answer]; or null.
     */
    fun contradiction(answer: Answer, bootloaderName: String?): String? {
        val proved = settledBy(answer.question, bootloaderName) ?: return null
        if (proved === answer.choice) return null
        return "You said this board is a ${answer.short}, but its bootloader says “${bootloaderName?.trim()}”, so it is a ${proved.label}. Nothing was sent. Choose firmware for the ${proved.fileWord} and try again. If you are certain it is a ${answer.short}, pick it from the list of boards instead. The board is waiting in its bootloader: press RESET once to return to its firmware."
    }

    /**
     * A warning when [fileName] names the other board of the pair than the one the user said they have,
     * or null. A file name proves nothing by itself, so this is a prompt to look, not a refusal.
     */
    fun fileNameConflict(fileName: String, answer: Answer): String? {
        val said = answer.choice
        val other = answer.question.choices.firstOrNull { it !== said && it.fileWord in fileName && said.fileWord !in fileName } ?: return null
        return "The file name mentions ${other.fileWord}, but you said this board is a ${answer.short}. Firmware for the other board will not run its radio properly."
    }
}
