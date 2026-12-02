package com.auratv.launcher.screensaver

import org.json.JSONObject

/**
 * Where the screensaver's video clips come from, and which ones it is allowed to use. Pure (org.json
 * only), so every rule is unit tested.
 *
 * - NASA: a fixed list of "Earth Views" videos from the Space Station (public domain, no talking or
 *   on-screen text). They are long (up to 44 min), so each download is a short piece from a random
 *   point, which keeps them fresh.
 * - Wikimedia Commons: nature time-lapses found by search, kept only if they pass [passes]. The owner
 *   liked Mount Bromo and NASA and disliked other time-lapses (city walks, ISS composites at 720p), so
 *   the rules are strict: a time-lapse of sky or landscape, 1080p+, widescreen, freely licensed.
 */
object VideoFeeds {

    /** One downloadable copy of a video. [fps] 0 = unknown (Commons doesn't say; its time-lapses are 24–30). */
    data class Rendition(val url: String, val mime: String, val width: Int, val height: Int, val fps: Int, val bitsPerSec: Int)

    data class Source(val id: String, val title: String, val credit: String, val durationSec: Int,
                      val renditions: List<Rendition>, val zoom: Float = 1f)

    // ---------------- NASA ----------------

    private fun nasa(id: String, title: String, durationSec: Int, origBps: Int): Source {
        val e = id.replace(" ", "%20")
        val base = "https://images-assets.nasa.gov/video/$e/$e"
        return Source("nasa:$id", title, "NASA", durationSec, listOf(
            Rendition("$base~medium.mp4", "video/avc", 1280, 720, 30, 2_200_000),
            Rendition("$base~orig.mp4", "video/avc", 1280, 720, 60, origBps),
        ))
    }

    /** Measured with ffprobe (2026-11-30): medium = H.264 720p30 ~2.2 Mbps, orig = H.264 720p60. */
    val NASA: List<Source> = listOf(
        nasa("NHQ_2020_1221_Earth Views", "Earth from the International Space Station", 2640, 18_000_000),
        nasa("NHQ_2019_0626_Earth Views from the ISS", "Earth from the International Space Station", 2640, 18_000_000),
        nasa("Earth Views from the International Space Station", "Earth from the International Space Station", 200, 9_000_000),
    )

    // ---------------- Wikimedia Commons ----------------

    /** Searches whose results then go through [passes]; one request each, at most weekly. */
    val COMMONS_QUERIES = listOf("timelapse sky", "timelapse clouds", "timelapse aurora", "timelapse sunset",
        "timelapse mountain", "timelapse milky way stars", "time-lapse landscape")

    fun commonsSearchUrl(query: String) = "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
        "&generator=search&gsrnamespace=6&gsrlimit=50&gsrsearch=" +
        java.net.URLEncoder.encode("filetype:video $query", "UTF-8").replace("+", "%20") +
        "&prop=videoinfo&viprop=size%7Cderivatives%7Cextmetadata&viextmetadatafilter=LicenseShortName%7CArtist"

    private val TIMELAPSE = Regex("time[\\s_-]?lapse|zeitraffer", RegexOption.IGNORE_CASE)
    private val NATURE = Regex("\\b(sky|skies|stars?|star ?trails?|milky ?way|auroras?|aurora borealis|northern lights|" +
        "clouds?|wolken|sunsets?|sunrises?|moonset|moonrise|mountains?|volcano|bromo|fog|mist|sea|ocean|lake|forest|" +
        "desert|storm|night|dawn|dusk|harbou?r|alps|glacier|valley|canyon|coast)\\b", RegexOption.IGNORE_CASE)
    private val EXCLUDED = Regex("\\b(walk|hike|hiking|bik(e|ing)|ski|waterskiing|building|construction|city|street|traffic|" +
        "airport|train|car|ship|boat|cruise|fire|wildfires?|wikipedia|wikimedia|interview|people|crowd|canal|livestock|" +
        "enclosure|cable car|concert|festival|timelapse of the|labels|cira)\\b", RegexOption.IGNORE_CASE)
    private val FREE = Regex("^(CC BY(-SA)? [0-9.]+|CC0|Public domain)", RegexOption.IGNORE_CASE)

    /** Why a Commons video is rejected, or null when it may be downloaded. */
    fun rejectReason(name: String, width: Int, height: Int, durationSec: Double, license: String, hasVp9: Boolean): String? = when {
        !TIMELAPSE.containsMatchIn(name) -> "not a time-lapse"
        !NATURE.containsMatchIn(name) -> "not sky or landscape"
        EXCLUDED.containsMatchIn(name) -> "excluded subject: " + EXCLUDED.find(name)!!.value
        height < 1080 || width < height * 1.7f -> "too small or not widescreen (${width}x$height)"
        durationSec < 40 || durationSec > 900 -> "length ${durationSec.toInt()} s"
        !FREE.containsMatchIn(license.trim()) -> "licence '$license'"
        !hasVp9 -> "no 720p/1080p VP9 copy"
        else -> null
    }

    fun passes(name: String, width: Int, height: Int, durationSec: Double, license: String, hasVp9: Boolean) =
        rejectReason(name, width, height, durationSec, license, hasVp9) == null

    /** Commons search results that pass the filter, with their VP9 copies (720p and up). */
    fun parseCommons(json: String): List<Source> {
        val pages = JSONObject(json).optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        val out = ArrayList<Source>()
        for (key in pages.keys()) {
            val p = pages.optJSONObject(key) ?: continue
            val vi = p.optJSONArray("videoinfo")?.optJSONObject(0) ?: continue
            val title = p.optString("title").removePrefix("File:")
            val name = title.substringBeforeLast('.').replace('_', ' ')
            val w = vi.optInt("width"); val h = vi.optInt("height"); val dur = vi.optDouble("duration", 0.0)
            val meta = vi.optJSONObject("extmetadata")
            val license = meta?.optJSONObject("LicenseShortName")?.optString("value").orEmpty()
            val artist = PhotoFeeds.cleanText(meta?.optJSONObject("Artist")?.optString("value").orEmpty().replace(Regex("<[^>]*>"), ""))
                .let { if (it.length > 40) "" else it }
            val ders = vi.optJSONArray("derivatives")
            val vp9 = ArrayList<Rendition>()
            for (i in 0 until (ders?.length() ?: 0)) {
                val d = ders!!.optJSONObject(i) ?: continue
                val key2 = d.optString("transcodekey")
                if (!key2.endsWith(".vp9.webm")) continue
                val dh = d.optInt("height")
                if (dh < 720) continue
                vp9 += Rendition(d.optString("src"), "video/x-vnd.on2.vp9", d.optInt("width"), dh, 0, d.optInt("bandwidth"))
            }
            if (!passes(name, w, h, dur, license, vp9.isNotEmpty())) continue
            out += Source("commons:$title", tidyTitle(name),
                listOf(artist, license).filter { it.isNotEmpty() }.joinToString(" · "), dur.toInt(), vp9,
                zoom = 1.03f) // hides thin baked-in borders (Mount Bromo has one)
        }
        return out.sortedBy { it.id }
    }

    // ---------------- captions ----------------

    private val MONTHS = "January|February|March|April|May|June|July|August|September|October|November|December"
    private val TL_WORD = Regex("\\b(time[\\s_-]?lapse)\\b", RegexOption.IGNORE_CASE)

    /**
     * A short caption from a Commons file name, e.g. "Morgen Wolken Zeitraffer - Morning Clouds Timelapse
     * (Royalty Free) (Kostenlos) 4096x2304p 100FPS" → "Morning Clouds time-lapse". Drops bracketed notes,
     * resolutions, "4K/HD/FPS", "by <name>", dates, GPS coordinates and the German half of bilingual
     * names; writes "time-lapse" one way. Running it twice changes nothing (cached titles get it again).
     */
    fun tidyTitle(raw: String): String {
        var s = PhotoFeeds.cleanText(raw)
        s = s.replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), " ")                                  // (Royalty Free), [HD]
        s = s.replace(Regex("^\\d{4}-\\d{2}-\\d{2}[ _]\\d{2}-\\d{2}-\\d{2}-?"), "")              // 2012-07-29 14-54-20-
        s = s.replace(Regex("-?-?\\d{1,3}[.,]\\d{3,}[-,]\\d{1,3}[.,]\\d{3,}"), "")              // -47.651795-6.846655
        if (!s.contains(' ')) s = s.replace('-', ' ').replace('_', ' ')                     // timelapse-clouds-belfort
        // Bilingual "Wolken Zeitraffer - Clouds Timelapse": keep the English half.
        val halves = s.split(Regex("\\s+-\\s+|-\\s+"))
        if (halves.size == 2 && halves.count { it.contains("zeitraffer", true) } == 1)
            s = halves.first { !it.contains("zeitraffer", true) }
        s = s.replace(Regex("\\b\\d{3,4}\\s?x\\s?\\d{3,4}p?\\b", RegexOption.IGNORE_CASE), " ") // 4096x2304p
        s = s.replace(Regex("\\b(in\\s+)?(4K|8K|UHD|FHD|HD)\\b", RegexOption.IGNORE_CASE), " ")
        s = s.replace(Regex("\\b\\d+\\s?FPS\\b", RegexOption.IGNORE_CASE), " ")
        s = s.replace(Regex("\\bpart\\s?\\d+\\b", RegexOption.IGNORE_CASE), " ")
        s = s.replace(Regex("\\b(movie|video|clip)\\b(\\s+by\\s+.*)?$", RegexOption.IGNORE_CASE), " ")
        s = s.replace(Regex("\\s+by\\s+[A-Z][\\w.]*(\\s+[A-Z][\\w.]*)*\\s*$"), " ")              // by Justin Ng
        s = s.replace(Regex("\\s+(from|in)\\s+(($MONTHS)\\s+)?\\d{4}\\s*$", RegexOption.IGNORE_CASE), " ") // from September 2022
        s = s.replace(Regex("\\s*-\\s*\\d{4}\\s*$"), " ")                                       // - 2014
        s = s.replace(TL_WORD, "time-lapse")
        s = s.replace(Regex("\\s*-\\s*$|^\\s*-\\s*"), "").replace(Regex("(\\w)-\\s"), "$1 – ").replace(Regex("\\s+"), " ").trim()
        // "Time-lapse Sunset" / "time-lapse clouds belfort" → "Sunset time-lapse" (but keep "Time-lapse of …").
        Regex("^time-lapse\\s+(?!of\\b)(.+)$", RegexOption.IGNORE_CASE).find(s)?.let { s = it.groupValues[1] + " time-lapse" }
        if (s == s.lowercase()) s = s.split(' ').joinToString(" ") { w -> if (w == "time-lapse") w else w.replaceFirstChar { it.uppercase() } }
        if (s.startsWith("time-lapse")) s = "T" + s.substring(1)
        s = s.replaceFirstChar { it.uppercase() }
        return s.ifBlank { "Time-lapse" }
    }

    // ---------------- which piece to download ----------------

    /** Seconds per downloaded piece: long enough to enjoy, short enough to keep downloads small. */
    const val PIECE_SEC = 60

    /** A random start for a piece of [lengthSec] in a video of [durationSec], skipping the first/last 20 s (titles, fades). */
    fun pieceStart(durationSec: Int, lengthSec: Int, random: Double): Int {
        val lo = if (durationSec > lengthSec + 40) 20 else 0
        val hi = (durationSec - lengthSec - lo).coerceAtLeast(lo)
        return lo + ((hi - lo) * random.coerceIn(0.0, 1.0)).toInt()
    }
}
