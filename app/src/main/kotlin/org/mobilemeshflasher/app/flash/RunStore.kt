package org.mobilemeshflasher.app.flash

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Keeps how the last flash went in a file, until it has been read. Android closes an app that was swiped away the
 * moment its flash ends, and the answer to "did it work?" must not go with it. A flash that was itself cut off, by
 * the phone switching off say, is recognised by having no answer.
 */
class RunStore(context: Context) {
    private val file = File(context.filesDir, "last_run.json")

    fun begun(title: String) = write(JSONObject().put(TITLE, title))

    fun ended(run: FlashRun, log: List<String>) = write(
        JSONObject().put(TITLE, run.title).put(OUTCOME, run.outcome?.name).put(RESULT, run.result).put(NEXT, run.next.name).put(TOOK, run.endedAt - run.startedAt)
            .put(STEPS, JSONArray(run.steps.map { JSONObject().put(TITLE, it.title).put(STATE, it.state.name).put(DETAIL, it.detail) }))
            .put(LOG, JSONArray(log)),
    )

    fun clear() { file.delete() }

    private fun write(what: JSONObject) = try { file.writeText(what.toString()) } catch (_: Exception) {}

    /** The run nobody has seen the end of, and its log; null if there is none. */
    fun unread(): Pair<FlashRun, List<String>>? = try {
        if (!file.exists()) null else JSONObject(file.readText()).let { o ->
            val title = o.getString(TITLE)
            if (!o.has(OUTCOME)) FlashRun(title, emptyList(), 0, canStop = false, outcome = Outcome.FAILED, restored = true,
                result = "The app was closed while it was flashing this file, so the board may have only part of it. Choose the file and flash it again.") to emptyList()
            else FlashRun(
                title, o.getJSONArray(STEPS).objects().map { FlashStep(it.getString(TITLE), 1f, StepState.valueOf(it.getString(STATE)), it.optString(DETAIL).ifEmpty { null }, 1f) }, 0,
                canStop = false, outcome = Outcome.valueOf(o.getString(OUTCOME)), result = o.optString(RESULT), next = NextStep.valueOf(o.getString(NEXT)), endedAt = o.getLong(TOOK), restored = true,
            ) to o.getJSONArray(LOG).let { a -> (0 until a.length()).map(a::getString) }
        }
    } catch (_: Exception) {
        null                                   // written by another version, or half written: nothing worth showing
    }

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

    private companion object {
        const val TITLE = "title"
        const val OUTCOME = "outcome"
        const val RESULT = "result"
        const val NEXT = "next"
        const val TOOK = "took"
        const val STEPS = "steps"
        const val STATE = "state"
        const val DETAIL = "detail"
        const val LOG = "log"
    }
}
