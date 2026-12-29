package org.mobilemeshflasher.app.online

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.mobilemeshflasher.core.Firmware
import org.mobilemeshflasher.core.FirmwareBundle
import org.mobilemeshflasher.core.FirmwareFeed
import org.mobilemeshflasher.core.FlashException
import org.mobilemeshflasher.core.Offer
import org.mobilemeshflasher.core.conduit.ConduitCatalog
import org.mobilemeshflasher.core.conduit.ConduitClaim
import org.mobilemeshflasher.core.conduit.ConduitFeed
import org.mobilemeshflasher.core.conduit.ConduitPreset
import org.mobilemeshflasher.core.offer
import org.mobilemeshflasher.core.PartAccess
import org.mobilemeshflasher.core.Publisher
import org.mobilemeshflasher.core.Release
import org.mobilemeshflasher.core.ReleaseFile
import org.mobilemeshflasher.core.ZipArchive
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** What is known of a publisher's latest firmware. */
sealed class Shelf {
    object Loading : Shelf()
    class Ready(val offers: List<Offer>) : Shelf()
    class Failed(val why: String) : Shelf()
}

/** A firmware file fetched for one board, with any files that go with it. */
class Fetched(val main: Firmware, val extras: List<Firmware>, val notes: List<String>, /** It was on the phone already. */ val kept: Boolean)

/**
 * The publishers' latest stable firmware: what there is, and fetching it. A file that has been fetched stays on the
 * phone for a while, so that one fetched at home can be flashed where there is no signal.
 */
class Downloads(context: Context, private val web: Web) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val folder = File(context.cacheDir, "firmware")
    private val _shelves = MutableStateFlow<Map<Publisher, Shelf>>(emptyMap())
    val shelves: StateFlow<Map<Publisher, Shelf>> = _shelves
    private val _kept = MutableStateFlow(folder.list().orEmpty().toSet())
    /** The [Offer.key]s of what is on the phone. */
    val kept: StateFlow<Set<String>> = _kept
    private val jobs = mutableMapOf<Publisher, Job>()

    /** Finds out what [publisher] has, unless that is known or being asked. */
    @Synchronized
    fun look(publisher: Publisher, again: Boolean = false) {
        if (jobs[publisher]?.isActive == true || (!again && _shelves.value[publisher] is Shelf.Ready)) return
        _shelves.update { it + (publisher to Shelf.Loading) }
        jobs[publisher] = scope.launch {
            val shelf = try {
                val offers = offersOf(publisher)
                if (offers.isEmpty()) Shelf.Failed("Its list has no finished release in a form this app knows.") else Shelf.Ready(offers)
            } catch (e: FlashException) {
                Shelf.Failed(e.message!!)
            } catch (e: JSONException) {
                Shelf.Failed("Its list came in a form this app does not understand.")
            } catch (e: IOException) {
                Shelf.Failed(if (e is AnswerException || e is NotAllowedException) e.message!! else "The internet, or the server, could not be reached.")
            }
            _shelves.update { it + (publisher to shelf) }
        }
    }

    private fun offersOf(publisher: Publisher): List<Offer> = when (publisher) {
        Publisher.MESHCORE -> FirmwareFeed.meshCore(releases(publisher, 9))
        Publisher.ZEPHCORE -> FirmwareFeed.zephCore(releases(publisher, 3))
        Publisher.OTAFIX -> FirmwareFeed.otafix(releases(publisher, 4))
        Publisher.OBSERVER -> FirmwareFeed.observer(observerReleases())
        Publisher.CONDUIT -> conduits().boards.map { it.offer() }
        Publisher.MESHTASTIC -> {
            // test releases come thick and fast, so the stable one can be well down the list; GitHub knows it as the latest
            val release = FirmwareFeed.meshtasticRelease(listOf(release(JSONObject(github("https://api.github.com/repos/${publisher.repo}/releases/latest")))))
            val manifest = release?.let(FirmwareFeed::manifestOf)
            if (release == null || manifest == null) emptyList() else {
                val targets = JSONObject(String(web.get(manifest.url, staleWillDo = true), Charsets.UTF_8)).getJSONArray("targets").objects()
                FirmwareFeed.meshtastic(release, targets.map { it.getString("board") to it.getString("platform") })
            }
        }
    }

    @Volatile private var conduitList: ConduitCatalog? = null

    /** What MeshOMatic says about Conduits: the boards, their limits, and what it wants read first. Asked for once. Call off the main thread. */
    fun conduits(): ConduitCatalog = conduitList ?: ConduitFeed.catalog(String(web.get(ConduitFeed.CATALOG, staleWillDo = true), Charsets.UTF_8)).also { conduitList = it }
    fun conduitPresets(): List<ConduitPreset> = ConduitFeed.presets(String(web.get(ConduitFeed.PRESETS, staleWillDo = true), Charsets.UTF_8))

    /** Whether MeshOMatic has heard from the Conduit with [publicKey], and whether it has an owner yet. Null for an answer that makes no sense. Only when the person asks: it tells the site which Conduit it is about. */
    fun conduitClaim(publicKey: String): ConduitClaim? = ConduitFeed.claim(String(web.get(ConduitFeed.claimUrl(publicKey), headers = mapOf("Cache-Control" to "no-cache")), Charsets.UTF_8))

    /** A Conduit comes in pieces, each checked against the sum the site lists for it. */
    private fun conduit(offer: Offer, progress: (Long, Long) -> Unit): Fetched {
        val all = conduits()
        val board = all.boards.first { it.id == offer.word }
        val parts = ConduitFeed.parts(String(web.get(ConduitFeed.partsUrl(board.id, board.channel)), Charsets.UTF_8))
        val whole = parts.sumOf { it.size.toLong() }
        var before = 0L
        val pieces = parts.map { p -> web.download(p.url, MOST) { done, _ -> progress(before + done, whole) }.also { before += it.size } }
        return Fetched(Firmware(offer.file.name, ConduitFeed.join(parts, pieces), all.notice), emptyList(), emptyList(), false)
    }

    private fun github(url: String) = String(web.get(url, staleWillDo = true, mapOf("Accept" to "application/vnd.github+json")), Charsets.UTF_8)

    private fun releases(p: Publisher, count: Int): List<Release> = JSONArray(github("https://api.github.com/repos/${p.repo}/releases?per_page=$count")).objects().filter { !it.optBoolean("draft") }.map(::release)

    private fun release(o: JSONObject) = Release(o.getString("tag_name"), o.optString("published_at").take(10), o.optBoolean("prerelease"), o.getJSONArray("assets").objects().map { a ->
        ReleaseFile(a.getString("name"), a.optLong("size"), a.getString("browser_download_url"), a.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"))
    })

    private fun observerReleases(): List<Release> = JSONArray(String(web.get(OBSERVER_LIST, staleWillDo = true), Charsets.UTF_8)).objects().map { o ->
        Release(o.getString("version"), "", false, o.getJSONArray("files").objects().map { ReleaseFile(it.getString("name"), 0, it.getString("url")) })
    }

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

    /** Fetches [offer], or takes it from the phone if it is there. [progress] gets the bytes so far and in all, 0 for not known. Call off the main thread. */
    fun fetch(offer: Offer, progress: (Long, Long) -> Unit): Fetched {
        recall(offer)?.let { return it }
        val fetched = if (offer.publisher == Publisher.CONDUIT) conduit(offer, progress) else if (offer.target != null) fromZip(offer, offer.target!!, progress) else {
            val bytes = web.download(offer.file.url, MOST, progress)
            offer.file.sha256?.let { wanted ->
                val got = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                if (!got.equals(wanted, ignoreCase = true)) throw IOException("The file does not match the checksum its publisher gives for it, so it was thrown away. Try again.")
            }
            Fetched(Firmware(offer.file.name, bytes), emptyList(), emptyList(), false)
        }
        keep(offer, fetched)
        return fetched
    }

    /** Takes one board's files out of a release zip that stays on the server: some 6 MB instead of 170. */
    private fun fromZip(offer: Offer, target: String, progress: (Long, Long) -> Unit): Fetched {
        var got = 0L
        val zip = ZipArchive(PartAccess(offer.file.size) { from, length -> web.part(offer.file.url, from, length) { n -> got += n; progress(got, 0) } })
        val bundle = FirmwareBundle.open(zip, offer.file.name) ?: throw FlashException("The release zip holds no firmware this app recognises.")
        val pick = bundle.select(target)
        return Fetched(pick.main, pick.extras, pick.notes, false)
    }

    // ---- on the phone ------------------------------------------------------------------------------------

    /** A download is a folder: its files, and a list that gives their order and any notes. The list is written last, so half a download is never taken for a whole one. */
    private fun keep(offer: Offer, f: Fetched) = try {
        val dir = File(folder, offer.key).apply { deleteRecursively(); mkdirs() }
        val files = listOf(f.main) + f.extras
        files.forEachIndexed { i, x -> File(dir, "$i").writeBytes(x.bytes) }
        File(dir, LIST).writeText(JSONObject().put("files", JSONArray(files.map { it.name })).put("notes", JSONArray(f.notes)).put("notice", f.main.notice).toString())
        // the oldest go once there is a good deal
        val all = folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }
        var total = 0L
        for (d in all) { total += d.listFiles().orEmpty().sumOf { it.length() }; if (total > ROOM && d != dir) d.deleteRecursively() }
        _kept.value = folder.list().orEmpty().toSet()
    } catch (_: IOException) {
        // no room to keep it: it can still be flashed now
    }

    private fun recall(offer: Offer): Fetched? = try {
        val dir = File(folder, offer.key)
        val list = JSONObject(File(dir, LIST).readText())
        val names = list.getJSONArray("files").let { a -> (0 until a.length()).map(a::getString) }
        val files = names.mapIndexed { i, name -> Firmware(name, File(dir, "$i").readBytes(), if (i == 0) list.optString("notice").ifEmpty { null } else null) }
        Fetched(files.first(), files.drop(1), list.getJSONArray("notes").let { a -> (0 until a.length()).map(a::getString) }, true)
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val OBSERVER_LIST = "https://observer-fw.gessaman.com/releases"
        const val LIST = "list.json"
        const val MOST = 32L * 1024 * 1024
        const val ROOM = 150L * 1024 * 1024
    }
}
