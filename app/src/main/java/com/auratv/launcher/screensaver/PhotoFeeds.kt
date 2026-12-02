package com.auratv.launcher.screensaver

import org.json.JSONArray
import org.json.JSONObject

/**
 * Parsers for the daily-photo feeds. Pure (org.json only), so they are unit tested against real
 * responses.
 */
object PhotoFeeds {

    data class Photo(val url: String, val title: String, val credit: String, val date: String)

    /** Windows-1252 characters that old NASA captions write as "&#0147;" etc. (128–159 aren't text in Unicode). */
    private val CP1252 = mapOf(130 to '‚', 132 to '„', 133 to '…', 139 to '‹', 145 to '‘', 146 to '’',
        147 to '“', 148 to '”', 150 to '–', 151 to '—', 155 to '›', 153 to '™')
    private val NAMED = mapOf("amp" to "&", "quot" to "\"", "apos" to "'", "lt" to "<", "gt" to ">", "nbsp" to " ",
        "ndash" to "–", "mdash" to "—", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "hellip" to "…")

    /** Decodes HTML character codes in captions ("&#0147;southern lights&#0148;", "&amp;"). */
    fun cleanText(s: String): String = Regex("&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);").replace(s) { m ->
        val code = m.groupValues[1]
        when {
            code.startsWith("#x") || code.startsWith("#X") -> code.substring(2).toIntOrNull(16)?.let(::charFor)
            code.startsWith("#") -> code.substring(1).toIntOrNull()?.let(::charFor)
            else -> NAMED[code]
        } ?: m.value
    }.replace(Regex("\\s+"), " ").trim()

    private fun charFor(cp: Int): String? = when {
        cp in 128..159 -> CP1252[cp]?.toString()
        cp in 1..0x10FFFF -> String(Character.toChars(cp))
        else -> null
    }

    /**
     * The credit line under the caption. "©" only when the credit names an owner with no licence:
     * NASA photos, public-domain and Creative Commons pictures are not "©".
     */
    fun creditLine(credit: String): String {
        val c = credit.trim()
        if (c.isEmpty()) return ""
        val free = c == "NASA" || Regex("\\b(CC0|CC BY|CC-BY|public domain|PD)\\b", RegexOption.IGNORE_CASE).containsMatchIn(c)
        return if (free) c else "© $c"
    }

    /** Bing's homepage archive: the last [n] daily images (newest first), 1920×1080. */
    fun bingUrl(n: Int = 8, market: String = "en-US") =
        "https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=$n&mkt=$market"

    fun parseBing(json: String): List<Photo> {
        val images = JSONObject(json).optJSONArray("images") ?: return emptyList()
        val out = ArrayList<Photo>()
        for (i in 0 until images.length()) {
            val o = images.optJSONObject(i) ?: continue
            val path = o.optString("url").takeIf { it.isNotEmpty() } ?: continue
            val url = if (path.startsWith("http")) path else "https://www.bing.com$path"
            // "Lake Bled, Slovenia (© Photographer/Agency)"
            val copyright = o.optString("copyright")
            val cut = copyright.indexOf(" (©")
            val title = o.optString("title").takeIf { it.isNotEmpty() }
                ?: if (cut > 0) copyright.substring(0, cut) else copyright
            val credit = if (cut > 0) copyright.substring(cut + 3).trimEnd(')').trim() else "" // without the "©"
            out += Photo(url, title, credit, o.optString("startdate"))
        }
        return out
    }

    /** Wikipedia's featured picture for one day (UTC date "yyyy/MM/dd"); free, no key, CC-licensed. */
    fun wikipediaUrl(date: String) = "https://en.wikipedia.org/api/rest_v1/feed/featured/$date"

    /**
     * The day's picture, as a 1920-px-wide Wikimedia thumbnail. Portrait pictures are skipped: on a
     * TV they would be cropped to a sliver.
     */
    fun parseWikipedia(json: String, date: String = "", width: Int = 1920): Photo? {
        val img = JSONObject(json).optJSONObject("image") ?: return null
        val full = img.optJSONObject("image")
        val w = full?.optInt("width") ?: 0
        val h = full?.optInt("height") ?: 0
        if (w <= 0 || h <= 0 || w < h * 1.25) return null
        val thumb = img.optJSONObject("thumbnail")?.optString("source")?.substringBefore('?') ?: return null
        val url = Regex("/\\d+px-").find(thumb)?.let { thumb.replaceRange(it.range, "/${width}px-") } ?: return null
        val desc = cleanText(img.optJSONObject("description")?.optString("text").orEmpty())
        val title = desc.substringBefore(". ").substringBefore(" (").trim().ifEmpty {
            cleanText(img.optString("title").removePrefix("File:").substringBeforeLast('.'))
        }
        // Artist fields are free text (sometimes a whole note); keep the first line, briefly.
        val artist = img.optJSONObject("artist")?.optString("text").orEmpty().replace(Regex("<[^>]*>"), "")
            .lineSequence().firstOrNull().orEmpty().let(::cleanText).let { if (it.length > 48 || it.startsWith("NOTE", true)) "" else it }
        val license = img.optJSONObject("license")?.optString("type").orEmpty()
        val credit = listOf(artist, license).filter { it.isNotEmpty() }.joinToString(" · ")
        return Photo(url, title, credit, date)
    }

    /** NASA Astronomy Picture of the Day, for the [days] days ending today (DEMO_KEY: 50 calls/day per IP). */
    fun nasaUrl(startDate: String, apiKey: String = "DEMO_KEY") =
        "https://api.nasa.gov/planetary/apod?api_key=$apiKey&start_date=$startDate&thumbs=false"

    fun parseNasa(json: String): List<Photo> {
        val arr = if (json.trimStart().startsWith("[")) JSONArray(json) else JSONArray().put(JSONObject(json))
        val out = ArrayList<Photo>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("media_type") != "image") continue // some days are videos
            // "url" is a screen-sized image; "hdurl" can be many megabytes.
            val url = o.optString("url").takeIf { it.startsWith("http") } ?: o.optString("hdurl").takeIf { it.startsWith("http") } ?: continue
            // Since APOD moved to science.nasa.gov (late 2026) the API can answer every day with NASA's
            // logo titled "NASA Science"; never show that as a photo.
            if (url.contains("nasa-logo") || o.optString("title") == "NASA Science") continue
            val credit = o.optString("copyright").replace('\n', ' ').trim().ifEmpty { "NASA" }
            out += Photo(url, o.optString("title"), credit, o.optString("date"))
        }
        return out.sortedByDescending { it.date }.distinctBy { it.url }
    }

    /** NASA Image and Video Library search (free, no key; NASA photos are public domain). */
    fun nasaLibraryUrl(query: String, page: Int) =
        "https://images-api.nasa.gov/search?q=" + java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20") +
            "&media_type=image&page_size=100&page=$page"

    /**
     * Landscape photos from a library search. Each item lists a few renditions with their sizes
     * (thumb/small/medium/large/orig); this picks the smallest one at least [targetWidth] wide, never
     * "~orig" (often 20+ MB), so a 720p TV downloads a 1280-px picture rather than a 1920-px one.
     */
    fun parseNasaLibrary(json: String, targetWidth: Int = 1280): List<Photo> {
        val items = JSONObject(json).optJSONObject("collection")?.optJSONArray("items") ?: return emptyList()
        val out = ArrayList<Photo>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val data = item.optJSONArray("data")?.optJSONObject(0) ?: continue
            // Only Space Station crew photos ("iss034e068341", "ISS010-E-14645"): the searches also
            // match rocket hardware and press shots.
            if (!data.optString("nasa_id").startsWith("iss", ignoreCase = true)) continue
            val links = item.optJSONArray("links") ?: continue
            var bestUrl: String? = null
            var bestW = Int.MAX_VALUE
            for (j in 0 until links.length()) {
                val l = links.optJSONObject(j) ?: continue
                val href = l.optString("href")
                val w = l.optInt("width"); val h = l.optInt("height")
                if (!href.startsWith("http") || w <= 0 || h <= 0 || href.contains("~orig")) continue
                if (w < h * 1.25) continue // portrait or square: cropped to a sliver on a TV
                if (w < targetWidth * 0.95) continue
                if (w < bestW) { bestUrl = href; bestW = w }
            }
            val url = bestUrl ?: continue
            out += Photo(url, nasaTitle(data.optString("title"), data.optString("description")), "NASA",
                data.optString("date_created").take(10))
        }
        return out
    }

    /**
     * A short caption. Library titles are often just a frame id ("iss062e113596") or "Earth
     * Observations taken by Expedition 34 crewmember", so the description's first sentence is used
     * when it says more.
     */
    fun nasaTitle(title: String, description: String): String {
        val desc = cleanText(description)
            .replace(Regex("^\\s*[\\w-]+\\s*\\([^)]*\\)\\s*-+\\s*"), "") // "iss072e159172 (Oct. 30, 2024) --- ", "ISS010-E-14645 (23 January 2005) --- "
            .trim()
        @Suppress("NAME_SHADOWING") val title = cleanText(title)
        val first = desc.split(Regex("(?<=[a-z0-9)”’\"'])\\. ")).firstOrNull().orEmpty().trimEnd('.').trim()
        val generic = Regex("^(iss[\\w-]*|earth observations?\\b.*|this (image|photo|photograph) was taken\\b.*|.*\\btaken (by|during)\\b.*\\bexpedition\\b.*)$",
            RegexOption.IGNORE_CASE)
        val t = when {
            first.isNotEmpty() && !generic.matches(first) -> first
            title.isNotBlank() && !generic.matches(title.trim()) -> title.trim()
            else -> "Earth from the Space Station"
        }
        if (t.length <= 70) return t
        val cut = t.lastIndexOf(' ', 68)
        return t.substring(0, if (cut > 30) cut else 68) + "…"
    }

    // ---------------- variety ----------------

    /**
     * Which Wikipedia "picture of the day" dates to fetch (yyyy/MM/dd, UTC): today and yesterday, then
     * random distinct days from the past year. The last 14 days changed by only one picture a day, so
     * most of the set repeated; a year back gives about 365 pictures to draw from.
     */
    fun wikipediaDates(nowMs: Long, count: Int, random: kotlin.random.Random): List<String> {
        val fmt = java.text.SimpleDateFormat("yyyy/MM/dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val backs = listOf(0, 1) + (2..365).shuffled(random).take((count - 2).coerceAtLeast(0))
        return backs.take(count).map { fmt.format(java.util.Date(nowMs - it * 86_400_000L)) }
    }

    /** Up to [n] of [items], the ones whose [key] isn't in [seen] first (order kept), then seen ones to fill up. */
    fun <T> freshFirst(items: List<T>, seen: Set<String>, n: Int, key: (T) -> String): List<T> {
        val (fresh, old) = items.distinctBy(key).partition { key(it) !in seen }
        return (fresh + old).take(n)
    }
}
