package org.mobilemeshflasher.app.flash

import android.os.SystemClock

enum class StepState { WAITING, RUNNING, DONE, FAILED }

/** One step of a flashing run, as the screen lists it. */
data class FlashStep(
    val title: String,
    /** Roughly how many seconds the step takes; it sets the step's share of the progress and the first guess at the time left. */
    val seconds: Float,
    val state: StepState = StepState.WAITING,
    /** What it is doing now, or what it found: "writing", "ESP32-S3, 16 MB". */
    val detail: String? = null,
    /** How far through it is, 0 to 1; null while that cannot be told. */
    val fraction: Float? = null,
    val startedAt: Long = 0,
)

enum class Outcome { SUCCESS, UNSURE, FAILED }

/** What is worth doing once a run has ended. */
enum class NextStep { NOTHING, NODE_SETTINGS, CONDUIT, MESHCORE_APP, MESHTASTIC_APP, FLASH_FIRMWARE }

/** A flashing run, from its first step to its result. */
data class FlashRun(
    val title: String,
    val steps: List<FlashStep>,
    val startedAt: Long,
    /** Something the person should know, or do, right now. */
    val hint: String? = null,
    /** The hint asks for something to be done: "double-tap RESET". */
    val hintIsRequest: Boolean = false,
    /** Why this is not the first go at it. */
    val retry: String? = null,
    /** False once stopping would leave a board that cannot be recovered over USB. */
    val canStop: Boolean = true,
    val outcome: Outcome? = null,
    val result: String? = null,
    val next: NextStep = NextStep.NOTHING,
    val endedAt: Long = 0,
    /** It ended, or was cut off, while the app was closed; what was set up for it is gone. */
    val restored: Boolean = false,
) {
    val current: FlashStep? get() = steps.firstOrNull { it.state == StepState.RUNNING }

    /** The whole run's progress, 0 to 1. */
    val fraction: Float get() {
        if (outcome == Outcome.SUCCESS) return 1f
        val total = steps.sumOf { it.seconds.toDouble() }
        if (total <= 0) return 0f
        return (steps.sumOf { s ->
            s.seconds.toDouble() * when (s.state) { StepState.DONE -> 1.0; StepState.WAITING -> 0.0; else -> (s.fraction ?: 0f).toDouble() }
        } / total).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Seconds left at [now], or null while it is too early to say. The step under way is timed by how it is
     * going; the ones after it by their usual length.
     */
    fun secondsLeft(now: Long): Int? {
        val step = current ?: return null
        val spent = (now - step.startedAt) / 1000f
        val f = step.fraction
        val here = when {
            f == null -> (step.seconds - spent).coerceAtLeast(1f)
            f < 0.04f || spent < 1.5f -> step.seconds * (1 - f)
            else -> spent * (1 - f) / f
        }
        return (here + steps.dropWhile { it !== step }.drop(1).sumOf { it.seconds.toDouble() }).toInt()
    }
}

/** Thrown inside a run when the person asked for it to stop. */
class StoppedException : org.mobilemeshflasher.core.FlashException("Stopped.")

/** Keeps a [FlashRun] up to date as a job goes through its steps. */
class RunTracker(private val change: ((FlashRun) -> FlashRun) -> Unit, private val log: (String) -> Unit, private val stopRequested: () -> Boolean) {
    /** True once something has been written to the board, so stopping or failing leaves it incomplete. */
    @Volatile var hasWritten = false
    @Volatile private var committed = false

    private fun now() = SystemClock.elapsedRealtime()

    fun check() { if (!committed && stopRequested()) throw StoppedException() }

    fun log(line: String) { log.invoke(line); check() }

    fun plan(steps: List<FlashStep>) = change { it.copy(steps = steps) }

    /** Corrects the usual length of a step once more is known. */
    fun resize(title: String, seconds: Float) = change { run -> run.copy(steps = run.steps.map { if (it.title == title) it.copy(seconds = seconds) else it }) }

    /** Marks everything before the step called [title] as done and starts it. */
    fun begin(title: String, detail: String? = null, fraction: Float? = null) {
        check()
        change { run ->
            val at = run.steps.indexOfFirst { it.title == title }
            run.copy(hint = null, hintIsRequest = false, steps = run.steps.mapIndexed { i, s ->
                when {
                    i < at && s.state != StepState.DONE -> s.copy(state = StepState.DONE, fraction = 1f)
                    i == at -> s.copy(state = StepState.RUNNING, detail = detail, fraction = fraction, startedAt = now())
                    else -> s
                }
            })
        }
    }

    /** Puts every step back to waiting, for another go at the whole thing, and says [why]. */
    fun again(why: String) = change { run ->
        run.copy(steps = run.steps.map { it.copy(state = StepState.WAITING, detail = null, fraction = null) }, retry = why)
    }

    private fun current(edit: (FlashStep) -> FlashStep) =
        change { run -> run.copy(steps = run.steps.map { if (it.state == StepState.RUNNING) edit(it) else it }) }

    fun progress(fraction: Float, detail: String? = null) {
        check()
        current { it.copy(fraction = fraction.coerceIn(0f, 1f), detail = detail ?: it.detail) }
    }

    fun detail(text: String) = current { it.copy(detail = text) }

    fun done(detail: String? = null) = current { it.copy(state = StepState.DONE, fraction = 1f, detail = detail ?: it.detail) }

    fun hint(text: String?, request: Boolean = false) = change { it.copy(hint = text, hintIsRequest = request) }

    /** From here on the run may not be stopped. */
    fun pastStopping() { committed = true; change { it.copy(canStop = false) } }

    fun finish(outcome: Outcome, result: String, next: NextStep = NextStep.NOTHING) = change { run ->
        run.copy(
            outcome = outcome, result = result, next = next, hint = null, endedAt = now(), canStop = false,
            steps = run.steps.map { s ->
                when {
                    outcome == Outcome.FAILED && s.state == StepState.RUNNING -> s.copy(state = StepState.FAILED)
                    outcome != Outcome.FAILED && s.state != StepState.DONE -> s.copy(state = StepState.DONE, fraction = 1f)
                    else -> s
                }
            },
        )
    }
}
