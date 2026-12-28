package org.mobilemeshflasher.core

/**
 * Boards that announce the same name on USB but need different firmware, so the user has to say which
 * one is on the cable.
 *
 * One pair is known. RAK3401 boards (the 1 W core) have been found shipped carrying the RAK4631's
 * bootloader, and Meshtastic's RAK3401 firmware announces the RAK4631's name as well, so a RAK3401 can
 * look exactly like a RAK4631 in its bootloader and in firmware. The two take different firmware and
 * different bootloader updates. Seen on several new RAK3401 boards, 2026-12.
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

    /** A question that has been answered. */
    class Answer(val question: Question, val choice: Choice) {
        /** The answer without its explanation: "RAK4631". */
        val short: String get() = choice.label.substringBefore(',')
    }

    private val rakNames = setOf("wiscore rak4631 board", "wisblock rak4631")

    private val rak3401: Board? by lazy {
        Boards.all.firstOrNull { b -> b.bootloaders.any { it.boardId == "WisBlock-RAK3401-Board" } }
    }

    /** The question to put to the user about a board announcing itself as [productName], or null if there is none. */
    fun questionFor(productName: String?): Question? {
        if (productName?.trim()?.lowercase() !in rakNames) return null
        val other = rak3401 ?: return null
        return Question(
            "RAK4631 or RAK3401?",
            "This board says it is a RAK4631 (“${productName?.trim()}”). RAK3401 boards, the 1 W core, are often shipped carrying the RAK4631's bootloader and then say exactly the same thing. They need different firmware, so which is it?",
            listOf(
                Choice("RAK4631, or a board built on one", null, "4631"),
                Choice("RAK3401 (1 W)", other, "3401"),
            ),
        )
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
