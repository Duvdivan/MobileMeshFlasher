package org.mobilemeshflasher.core

import java.io.ByteArrayOutputStream

fun golden(name: String): ByteArray =
    (object {}.javaClass.getResourceAsStream("/golden/$name") ?: error("missing golden file $name")).readBytes()

fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

/** Time that only moves when asked, so protocol pauses cost nothing in tests. */
class FakeClock : Clock {
    private var t = 0L
    var slept = 0L
    override fun now(): Long = t++           // each look at the clock costs a millisecond, so deadlines still pass
    override fun sleep(ms: Long) { t += ms; slept += ms }
}

/** [node], but one that is busy for a while on certain commands: it does what it is told, and gives its answers late and in order. [stalls] is by how a command starts, in milliseconds. */
class LateLink(private val node: SerialLink, private val clock: FakeClock, private val stalls: MutableMap<String, Long>) : SerialLink by node {
    private var until = 0L
    override fun write(data: ByteArray) {
        val sent = String(data, Charsets.UTF_8)
        stalls.keys.firstOrNull { sent.startsWith(it) }?.let { until = maxOf(until, clock.now()) + stalls.remove(it)!! }
        node.write(data)
    }
    override fun read(buffer: ByteArray, timeoutMs: Int): Int {
        val n = if (clock.now() < until) 0 else node.read(buffer, timeoutMs)
        if (n == 0) clock.sleep(timeoutMs.toLong())
        return n
    }
}

/** Records everything written; [onWrite] decides what the "board" answers. */
open class FakeLink(private val onWrite: (ByteArray) -> ByteArray = { ByteArray(0) }) : SerialLink {
    val written = ByteArrayOutputStream()
    val writes = mutableListOf<ByteArray>()
    val events = mutableListOf<String>()
    private var pending = ByteArray(0)

    override fun write(data: ByteArray) {
        written.write(data)
        writes += data
        pending += onWrite(data)
    }

    override fun read(buffer: ByteArray, timeoutMs: Int): Int {
        val n = minOf(buffer.size, pending.size)
        pending.copyInto(buffer, 0, 0, n)
        pending = pending.copyOfRange(n, pending.size)
        return n
    }

    override fun setBaudRate(baud: Int) { events += "baud=$baud" }
    override fun setDtr(on: Boolean) { events += "dtr=$on" }
    override fun setRts(on: Boolean) { events += "rts=$on" }
    override fun discardInput() { pending = ByteArray(0) }
}

/** The four boards the earlier tests were written around, looked up in the generated catalogue. */
object TestBoards {
    val rak4631 = Boards.byId("rak-wisblock-wismesh-rak-4631")!!
    val rak3401 = Boards.byId("rak-wismesh-1w-booster-3401-13302")!!
    val heltecV3 = Boards.byId("heltec-v3")!!
    val heltecV4 = Boards.byId("heltec-v4")!!
}
