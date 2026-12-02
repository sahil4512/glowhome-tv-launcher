package com.auratv.launcher.screensaver

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The screensaver's video clips: up to [MAX_CLIPS] short pieces (≤ [BUDGET_BYTES] in all) of NASA
 * Earth Views and filtered Commons time-lapses ([VideoFeeds]), stored in app storage and played
 * from there, so Wi-Fi is quiet while they play.
 *
 * Work happens only while the screensaver is on screen: [refreshIfStale] is called when it starts
 * and [cancel] when it stops (an unfinished piece is thrown away). Nothing runs from Home, no alarm,
 * no job, no service: when the screensaver isn't showing this costs nothing.
 */
object VideoClips {

    data class Clip(val file: File, val title: String, val credit: String, val seconds: Int, val zoom: Float)

    private const val TAG = "AuraVideoClips"
    private const val MAX_CLIPS = 6
    private const val NEW_PER_REFRESH = 3
    private const val BUDGET_BYTES = 150L * 1024 * 1024
    private const val REFRESH_MS = 24 * 60 * 60 * 1000L
    private const val COMMONS_REFRESH_MS = 7 * 24 * 60 * 60 * 1000L
    const val USER_AGENT = "GlowHomeTV-Screensaver (https://github.com/sahil4512/glowhome-tv-launcher)"

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "aura-clips").apply { priority = Thread.MIN_PRIORITY } }
    private val running = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private val waiters = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    private fun dir(ctx: Context) = File(ctx.filesDir, "screensaver/video").apply { mkdirs() }
    private fun index(ctx: Context) = File(dir(ctx), "index.json")
    private fun commonsFile(ctx: Context) = File(dir(ctx), "commons-sources.json")
    private fun stampFile(ctx: Context) = File(dir(ctx), "refreshed")

    /** Clips on disk, newest first. */
    fun cached(ctx: Context): List<Clip> = try {
        val arr = JSONArray(index(ctx).readText())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            File(dir(ctx), o.getString("file")).takeIf { it.isFile }?.let {
                Clip(it, o.optString("title"), o.optString("credit"), o.optInt("seconds", 60), o.optDouble("zoom", 1.0).toFloat())
            }
        }
    } catch (_: Exception) { emptyList() }

    /** Stops a running download (the screensaver closed). */
    fun cancel() { stopped.set(true) }

    /** Downloads new pieces if the last refresh was over a day ago. Call only while the screensaver shows. */
    fun refreshIfStale(ctx: Context, done: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        val fresh = System.currentTimeMillis() - stampFile(app).lastModified() < REFRESH_MS
        if (fresh && cached(app).isNotEmpty()) { done?.invoke(); return }
        done?.let { waiters += it }
        stopped.set(false)
        if (!running.compareAndSet(false, true)) return
        io.execute {
            try { refresh(app) } catch (e: Exception) { Log.w(TAG, "refresh failed: ${e.message}") }
            finally {
                running.set(false)
                val ready = waiters.toList(); waiters.removeAll(ready)
                ready.forEach { com.auratv.launcher.util.Bg.main.post(it) }
            }
        }
    }

    private fun refresh(app: Context) {
        val caps = caps(app)
        Log.i(TAG, "device: $caps")
        val have = cachedEntries(app)
        val haveIds = have.map { it.optString("source") }.toSet()
        val commons = commonsSources(app)
        // NASA first, then time-lapses; prefer videos that aren't on the TV yet.
        val order = (VideoFeeds.NASA.shuffled().take(1) + commons.shuffled()).sortedBy { it.id in haveIds }
        var added = 0
        val fresh = ArrayList<JSONObject>()
        for (src in order) {
            if (added >= NEW_PER_REFRESH || stopped.get()) break
            val r = VideoProfile.pick(src.renditions, caps) ?: continue
            val start = VideoFeeds.pieceStart(src.durationSec, VideoFeeds.PIECE_SEC, Math.random())
            val ext = if (r.mime.contains("vp9")) "webm" else "mp4"
            val name = "v_" + (src.id + start).hashCode().toUInt().toString(16) + "." + ext
            val t0 = System.currentTimeMillis()
            val res = try {
                ClipCutter.cut(r.url, start, VideoFeeds.PIECE_SEC, File(dir(app), name), USER_AGENT) { stopped.get() }
            } catch (e: Exception) { Log.w(TAG, "cut ${src.id}: ${e.message}"); null } ?: continue
            Log.i(TAG, "saved ${res.seconds}s ${res.width}x${res.height} ${r.fps}fps ${res.bytes / 1024} KB in " +
                "${(System.currentTimeMillis() - t0) / 1000}s: ${src.title} (from ${start}s)")
            fresh += JSONObject().put("file", name).put("title", src.title).put("credit", src.credit)
                .put("seconds", res.seconds).put("zoom", src.zoom.toDouble()).put("source", src.id).put("bytes", res.bytes)
            added++
        }
        if (fresh.isEmpty()) return
        // Newest first; keep within the count and size budget.
        val all = fresh + have
        val keep = ArrayList<JSONObject>()
        var bytes = 0L
        for (o in all) {
            val b = o.optLong("bytes", File(dir(app), o.optString("file")).length())
            if (keep.size >= MAX_CLIPS || bytes + b > BUDGET_BYTES) continue
            keep += o; bytes += b
        }
        val arr = JSONArray().apply { keep.forEach { put(it) } }
        index(app).writeText(arr.toString())
        val names = keep.map { it.optString("file") }.toSet() + setOf("index.json", "commons-sources.json", "refreshed")
        dir(app).listFiles()?.forEach { if (it.name !in names) it.delete() }
        stampFile(app).apply { if (!exists()) createNewFile(); setLastModified(System.currentTimeMillis()) }
        Log.i(TAG, "clips: ${keep.size}, ${bytes / 1024 / 1024} MB")
    }

    private fun cachedEntries(app: Context): List<JSONObject> = try {
        val arr = JSONArray(index(app).readText())
        (0 until arr.length()).map { arr.getJSONObject(it) }.filter { File(dir(app), it.optString("file")).isFile }
    } catch (_: Exception) { emptyList() }

    /** Filtered Commons time-lapses, searched at most weekly (one request per query, gently). */
    private fun commonsSources(app: Context): List<VideoFeeds.Source> {
        val f = commonsFile(app)
        if (f.isFile && System.currentTimeMillis() - f.lastModified() < COMMONS_REFRESH_MS) {
            return try { fromJson(JSONArray(f.readText())) } catch (_: Exception) { emptyList() }
        }
        val found = LinkedHashMap<String, VideoFeeds.Source>()
        for (q in VideoFeeds.COMMONS_QUERIES) {
            if (stopped.get()) break
            val c = URL(VideoFeeds.commonsSearchUrl(q)).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000; c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", USER_AGENT)
                if (c.responseCode == 429) { Log.w(TAG, "commons: too many requests, trying again tomorrow"); break }
                if (c.responseCode !in 200..299) continue
                VideoFeeds.parseCommons(c.inputStream.bufferedReader().use { it.readText() }).forEach { found[it.id] = it }
            } catch (e: Exception) { Log.w(TAG, "commons '$q': ${e.message}") } finally { c.disconnect() }
            Thread.sleep(1_500)
        }
        Log.i(TAG, "commons: ${found.size} time-lapses passed the filter")
        if (found.isNotEmpty()) f.writeText(toJson(found.values).toString())
        return found.values.toList().ifEmpty { if (f.isFile) try { fromJson(JSONArray(f.readText())) } catch (_: Exception) { emptyList() } else emptyList() }
    }

    private fun toJson(list: Collection<VideoFeeds.Source>) = JSONArray().apply {
        for (s in list) put(JSONObject().put("id", s.id).put("title", s.title).put("credit", s.credit)
            .put("duration", s.durationSec).put("zoom", s.zoom.toDouble()).put("renditions", JSONArray().apply {
                for (r in s.renditions) put(JSONObject().put("url", r.url).put("mime", r.mime).put("w", r.width)
                    .put("h", r.height).put("fps", r.fps).put("bps", r.bitsPerSec))
            }))
    }

    private fun fromJson(arr: JSONArray) = (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        val rs = o.getJSONArray("renditions")
        VideoFeeds.Source(o.getString("id"), o.optString("title"), o.optString("credit"), o.optInt("duration"),
            (0 until rs.length()).map { j ->
                val r = rs.getJSONObject(j)
                VideoFeeds.Rendition(r.getString("url"), r.getString("mime"), r.getInt("w"), r.getInt("h"), r.optInt("fps"), r.optInt("bps"))
            }, o.optDouble("zoom", 1.0).toFloat())
    }

    /** What this TV can show: screen size, low-RAM flag, and its hardware video decoders. */
    fun caps(ctx: Context): VideoProfile.Caps {
        val dm = ctx.resources.displayMetrics
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
        // Real TVs always have hardware video decoders; an emulator has none, so it may use software ones.
        val codecs = decoders.filter { isHardware(it) && it.supportedTypes.any { t -> t.startsWith("video/") } }.ifEmpty { decoders }
        return VideoProfile.Caps(maxOf(dm.widthPixels, dm.heightPixels), minOf(dm.widthPixels, dm.heightPixels), am.isLowRamDevice) { mime, w, h, fps ->
            codecs.any { info ->
                info.supportedTypes.any { it.equals(mime, true) } && try {
                    info.getCapabilitiesForType(mime).videoCapabilities?.areSizeAndRateSupported(w, h, fps.toDouble()) == true
                } catch (_: Exception) { false }
            }
        }
    }

    private fun isHardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated
        else !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")
}
