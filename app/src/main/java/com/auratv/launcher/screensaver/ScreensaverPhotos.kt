package com.auratv.launcher.screensaver

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import com.auratv.launcher.settings.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The screensaver's photo cache: today's (and recent days') photos from the chosen feed, kept in
 * app storage so the screensaver starts instantly and still works offline. Refreshed at most every
 * [REFRESH_MS], off the UI thread. This is the only place Aura uses the network.
 */
object ScreensaverPhotos {

    const val SOURCE_BING = 0
    const val SOURCE_WIKIPEDIA = 1
    const val SOURCE_NASA = 2
    const val SOURCE_AURA = 3
    /** Wikipedia's pictures of the day mixed with NASA Image Library photos (no keys). */
    const val SOURCE_MIX = 4
    val SOURCE_NAMES = listOf("Bing photo of the day", "Wikipedia picture of the day", "NASA picture of the day",
        "GlowHome wallpapers (offline)", "Wikipedia + NASA photos")

    /**
     * Always the Wikipedia + NASA mix: it changes far more than one photo a day. Settings has had no
     * screensaver menu since 0.6.6, so the stored choice would otherwise stay on Bing.
     */
    @Suppress("UNUSED_PARAMETER")
    fun source(prefs: Prefs): Int = SOURCE_MIX

    /** NASA Image Library searches for the mix, with how many result pages each has (100 per page). */
    private val NASA_QUERIES = listOf("earth observation expedition" to 25, "aurora space station" to 4)

    data class Cached(val file: File, val title: String, val credit: String)

    private const val TAG = "AuraScreensaver"
    private const val REFRESH_MS = 6 * 60 * 60 * 1000L
    private const val MAX_PHOTOS = 8
    private const val MIX_PHOTOS = 20
    private const val MAX_BYTES = 6 * 1024 * 1024
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "aura-photos").apply { priority = Thread.MIN_PRIORITY } }
    private val running = AtomicBoolean(false)
    private val waiters = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    private fun dir(ctx: Context) = File(ctx.filesDir, "screensaver").apply { mkdirs() }
    private fun index(ctx: Context) = File(dir(ctx), "index.json")
    private fun seenFile(ctx: Context) = File(dir(ctx), "seen.txt")
    private fun fileName(source: Int, url: String) = "s${source}_" + url.hashCode().toUInt().toString(16) + ".jpg"

    // ---------------- photos already shown ----------------

    /** File names of photos the screensaver has shown, oldest first (at most [SEEN_MAX]). */
    private var seen: LinkedHashSet<String>? = null
    private const val SEEN_MAX = 500

    @Synchronized private fun seenSet(ctx: Context): LinkedHashSet<String> = seen ?: LinkedHashSet<String>().also { set ->
        try { seenFile(ctx).takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }?.let(set::addAll) } catch (_: Exception) {}
        seen = set
    }

    /** Remembers that [file] was shown, so refreshes and the next session pick others first. */
    @Synchronized fun markSeen(ctx: Context, file: File) {
        val set = seenSet(ctx)
        set.remove(file.name); set.add(file.name) // move to the end: most recently shown
        while (set.size > SEEN_MAX) set.remove(set.first())
        try { seenFile(ctx).writeText(set.joinToString("\n")) } catch (_: Exception) {}
    }

    /** True when the TV's screensaver setting points at Aura's (otherwise there is nothing to fetch). */
    fun isChosenScreensaver(ctx: Context): Boolean = try {
        android.provider.Settings.Secure.getString(ctx.contentResolver, "screensaver_components").orEmpty()
            .contains(ctx.packageName)
    } catch (_: Exception) { false }

    /**
     * Photos on disk for the current source: the ones not shown yet first (in the mix order), then
     * the rest, least recently shown first.
     */
    fun cached(ctx: Context): List<Cached> {
        val order = synchronized(this) { seenSet(ctx).withIndex().associate { (i, n) -> n to i } }
        return cachedInOrder(ctx).sortedBy { order[it.file.name] ?: -1 } // stable sort
    }

    private fun cachedInOrder(ctx: Context): List<Cached> = try {
        val arr = JSONArray(index(ctx).readText())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            File(dir(ctx), o.getString("file")).takeIf { it.isFile }?.let { Cached(it, o.optString("title"), o.optString("credit")) }
        }
    } catch (_: Exception) { emptyList() }

    /** Fetches new photos if the cache is old or was made for another source. Safe to call often. */
    fun refreshIfStale(ctx: Context, prefs: Prefs, force: Boolean = false, done: (() -> Unit)? = null) {
        val source = source(prefs)
        if (source == SOURCE_AURA) { done?.invoke(); return }
        val fresh = System.currentTimeMillis() - prefs.screensaverFetchedAt < REFRESH_MS && prefs.screensaverFetchedSource == source
        if (!force && fresh && cachedInOrder(ctx).isNotEmpty()) { done?.invoke(); return }
        // If a fetch is already running (Home starts one on resume), wait for it rather than drop
        // [done]: the screensaver would otherwise keep a list whose files that fetch deletes.
        done?.let { waiters += it }
        if (!running.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        // A 720p TV (the TCL) gets 1280-px pictures: half the download and decode of 1920 px, same look.
        val width = if (maxOf(app.resources.displayMetrics.widthPixels, app.resources.displayMetrics.heightPixels) <= 1280) 1280 else 1920
        io.execute {
            try {
                val photos = when (source) {
                    SOURCE_WIKIPEDIA -> wikipedia(PhotoFeeds.wikipediaDates(System.currentTimeMillis(), 10, kotlin.random.Random), width)
                    SOURCE_NASA -> {
                        val start = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(System.currentTimeMillis() - 9 * 86_400_000L))
                        PhotoFeeds.parseNasa(get(PhotoFeeds.nasaUrl(start)))
                    }
                    SOURCE_MIX -> {
                        // A random page of each NASA search, so every refresh brings different photos.
                        val nasa = NASA_QUERIES.flatMap { (q, pages) ->
                            // Up to 100 results a page: keep plenty, so unseen ones can be preferred below.
                            try { PhotoFeeds.parseNasaLibrary(get(PhotoFeeds.nasaLibraryUrl(q, 1 + kotlin.random.Random.nextInt(pages))), width).shuffled().take(MIX_PHOTOS) }
                            catch (e: Exception) { Log.w(TAG, "nasa library '$q': ${e.message}"); emptyList() }
                        }.shuffled()
                        // Today, yesterday and random days from the past year (not the last 14 days, which
                        // changed by one picture a day).
                        val seenNow = synchronized(this) { HashSet(seenSet(app)) }
                        val key = { p: PhotoFeeds.Photo -> fileName(source, p.url) }
                        val wiki = PhotoFeeds.freshFirst(wikipedia(PhotoFeeds.wikipediaDates(System.currentTimeMillis(), 12, kotlin.random.Random), width),
                            seenNow, MIX_PHOTOS / 2, key)
                        val nasaFresh = PhotoFeeds.freshFirst(nasa, seenNow, MIX_PHOTOS, key)
                        // Alternate the two so neither runs in a long streak; unseen photos first.
                        val mixed = ArrayList<PhotoFeeds.Photo>()
                        for (i in 0 until maxOf(wiki.size, nasaFresh.size)) { wiki.getOrNull(i)?.let(mixed::add); nasaFresh.getOrNull(i)?.let(mixed::add) }
                        PhotoFeeds.freshFirst(mixed, seenNow, MIX_PHOTOS, key)
                    }
                    else -> PhotoFeeds.parseBing(get(PhotoFeeds.bingUrl(MAX_PHOTOS)))
                }.take(if (source == SOURCE_MIX) MIX_PHOTOS else MAX_PHOTOS)
                val d = dir(app)
                val out = JSONArray()
                val keep = HashSet<String>()
                for (p in photos) {
                    val name = fileName(source, p.url)
                    val f = File(d, name)
                    if (!f.isFile && !download(p.url, f)) continue
                    keep += name
                    out.put(JSONObject().put("file", name).put("title", p.title).put("credit", p.credit))
                }
                if (out.length() > 0) {
                    index(app).writeText(out.toString())
                    d.listFiles()?.forEach { if (it.name != "index.json" && it.name != "seen.txt" && it.name !in keep) it.delete() }
                    prefs.screensaverFetchedAt = System.currentTimeMillis()
                    prefs.screensaverFetchedSource = source
                }
                val shownBefore = synchronized(this) { keep.count { it in seenSet(app) } }
                Log.i(TAG, "photos: ${out.length()} from ${SOURCE_NAMES[source]} (${out.length() - shownBefore} not shown before)")
            } catch (e: Exception) {
                Log.w(TAG, "photo refresh failed: ${e.message}") // offline: keep whatever is cached
            } finally {
                running.set(false)
                // Everyone who asked while this fetch ran, not just the caller that started it.
                val ready = waiters.toList()
                waiters.removeAll(ready)
                ready.forEach { com.auratv.launcher.util.Bg.main.post(it) }
            }
        }
    }

    /** Wikipedia's picture of the day for each of [dates] (yyyy/MM/dd; one request each). */
    private fun wikipedia(dates: List<String>, width: Int): List<PhotoFeeds.Photo> {
        return dates.mapNotNull { d ->
            try { PhotoFeeds.parseWikipedia(get(PhotoFeeds.wikipediaUrl(d)), d, width) } catch (e: Exception) {
                Log.w(TAG, "wikipedia $d: ${e.javaClass.simpleName}: ${e.message}"); null
            }
        }
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        c.instanceFollowRedirects = true
        // Wikimedia asks clients to name themselves with a way to find out more.
        c.setRequestProperty("User-Agent", "GlowHomeTV-Screensaver (https://github.com/sahil4512/glowhome-tv-launcher)")
        return c
    }

    private fun get(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    /** Downloads one image (at most [MAX_BYTES]) and keeps it only if it decodes. */
    private fun download(url: String, to: File): Boolean {
        val tmp = File(to.path + ".part")
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) return false
            c.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) return false
                        out.write(buf, 0, n)
                    }
                }
            }
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.path, o)
            if (o.outWidth < 320 || o.outHeight < 180) return false
            // Every source, NASA's APOD included, can hand out portrait pictures; on a TV they'd be a sliver.
            if (o.outWidth < o.outHeight * 1.25f) return false
            return tmp.renameTo(to)
        } catch (e: Exception) {
            return false
        } finally {
            tmp.delete()
            c.disconnect()
        }
    }
}
