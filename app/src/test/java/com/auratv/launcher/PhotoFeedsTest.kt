package com.auratv.launcher

import com.auratv.launcher.screensaver.PhotoFeeds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoFeedsTest {
    @Test fun bingParsesUrlTitleAndCredit() {
        val json = """{"images":[{"startdate":"20261102","url":"/th?id=OHR.LakeBled_EN-US123_1920x1080.jpg&rf=x.jpg",
            "copyright":"Lake Bled, Slovenia (© Jane Doe/Getty Images)","title":"Island on a lake"},
            {"startdate":"20261101","url":"/th?id=OHR.Dunes_1920x1080.jpg","copyright":"Dunes of Namibia (© A. Person)"}]}"""
        val p = PhotoFeeds.parseBing(json)
        assertEquals(2, p.size)
        assertEquals("https://www.bing.com/th?id=OHR.LakeBled_EN-US123_1920x1080.jpg&rf=x.jpg", p[0].url)
        assertEquals("Island on a lake", p[0].title)
        assertEquals("Jane Doe/Getty Images", p[0].credit) // the screensaver adds the "©" itself
        assertEquals("Dunes of Namibia", p[1].title) // no "title": taken from the copyright line
    }

    @Test fun bingEmptyOrBroken() {
        assertTrue(PhotoFeeds.parseBing("""{"images":[]}""").isEmpty())
        assertTrue(PhotoFeeds.parseBing("""{}""").isEmpty())
    }

    @Test fun nasaSkipsVideosAndPrefersScreenSizedUrl() {
        val json = """[{"date":"2026-11-01","media_type":"image","title":"M31","url":"https://apod.nasa.gov/a.jpg","hdurl":"https://apod.nasa.gov/a_big.jpg","copyright":"\nSomeone\n"},
            {"date":"2026-11-02","media_type":"video","title":"Clip","url":"https://youtube.com/x"},
            {"date":"2026-11-03","media_type":"image","title":"Moon","hdurl":"https://apod.nasa.gov/m.jpg"}]"""
        val p = PhotoFeeds.parseNasa(json)
        assertEquals(listOf("Moon", "M31"), p.map { it.title }) // newest first, video dropped
        assertEquals("https://apod.nasa.gov/a.jpg", p[1].url)
        assertEquals("Someone", p[1].credit)
        assertEquals("NASA", p[0].credit) // public-domain NASA images have no copyright field
    }

    @Test fun wikipediaTakesA1920ThumbAndSkipsPortraits() {
        val land = """{"image":{"title":"File:Pez ballesta.jpg",
            "thumbnail":{"source":"https://upload.wikimedia.org/wikipedia/commons/thumb/7/7a/Pez.jpg/960px-Pez.jpg?utm_source=x","width":640},
            "image":{"source":"https://upload.wikimedia.org/x.jpg","width":5174,"height":3449},
            "description":{"text":"Orange-lined triggerfish (Balistapus undulatus), Red Sea, Egypt. This fish..."},
            "artist":{"text":"<a href=\"x\">Diego Delso</a>"},"license":{"type":"CC BY-SA 4.0"}}}"""
        val p = PhotoFeeds.parseWikipedia(land, "2026/11/03")!!
        assertEquals("https://upload.wikimedia.org/wikipedia/commons/thumb/7/7a/Pez.jpg/1920px-Pez.jpg", p.url)
        assertEquals("Orange-lined triggerfish", p.title)
        assertEquals("Diego Delso · CC BY-SA 4.0", p.credit)
        val portrait = land.replace("\"width\":5174,\"height\":3449", "\"width\":2000,\"height\":3000")
        assertEquals(null, PhotoFeeds.parseWikipedia(portrait))
        // A 720p TV asks for 1280 px.
        assertEquals("https://upload.wikimedia.org/wikipedia/commons/thumb/7/7a/Pez.jpg/1280px-Pez.jpg",
            PhotoFeeds.parseWikipedia(land, "2026/11/03", 1280)!!.url)
    }

    @Test fun nasaApodLogoPlaceholderIsDropped() {
        // What api.nasa.gov/planetary/apod returned for every day in late November 2026.
        val logo = "https://science.nasa.gov/wp-content/themes/nasa-child/assets/images/nasa-logo@2x.png"
        val json = """[{"date":"2026-11-28","media_type":"image","title":"NASA Science","url":"$logo","hdurl":"$logo"},
            {"date":"2026-11-29","media_type":"image","title":"NASA Science","url":"$logo"}]"""
        assertTrue(PhotoFeeds.parseNasa(json).isEmpty())
    }

    @Test fun nasaLibraryPicksSmallestLandscapeRenditionAtLeastTarget() {
        // Trimmed from a real images-api.nasa.gov search response.
        val json = """{"collection":{"items":[
          {"data":[{"nasa_id":"iss072e159172","title":"iss072e159172","description":"iss072e159172 (Oct. 30, 2024) --- The aurora borealis blankets the Earth in this photograph from the International Space Station. More text.","date_created":"2024-10-30T00:00:00Z"}],
           "links":[{"href":"https://images-assets.nasa.gov/image/a/a~orig.jpg","rel":"canonical","width":5568,"height":3712},
                    {"href":"https://images-assets.nasa.gov/image/a/a~large.jpg","rel":"alternate","width":1920,"height":1280},
                    {"href":"https://images-assets.nasa.gov/image/a/a~medium.jpg","rel":"alternate","width":1280,"height":853},
                    {"href":"https://images-assets.nasa.gov/image/a/a~small.jpg","rel":"alternate","width":640,"height":427}]},
          {"data":[{"nasa_id":"iss040e1","title":"Square","description":"A square galaxy."}],
           "links":[{"href":"https://images-assets.nasa.gov/image/b/b~medium.jpg","width":1280,"height":1280}]},
          {"data":[{"nasa_id":"iss040e2","title":"Only small","description":"x"}],
           "links":[{"href":"https://images-assets.nasa.gov/image/c/c~small.jpg","width":640,"height":360},
                    {"href":"https://images-assets.nasa.gov/image/c/c~orig.jpg","width":6000,"height":4000}]},
          {"data":[{"nasa_id":"iss034e068341","title":"Earth Observations taken by Expedition 34 crewmember","description":"Earth Observations taken by Expedition 34 crewmember."}],
           "links":[{"href":"https://images-assets.nasa.gov/image/d/d~large.jpg","width":1920,"height":1277}]},
          {"data":[{"nasa_id":"KSC-02pd1234","title":"Delta II second stage","description":"KENNEDY SPACE CENTER, FLA. -- The covered Delta II second stage."}],
           "links":[{"href":"https://images-assets.nasa.gov/image/e/e~large.jpg","width":1920,"height":1280}]}
        ]}}"""
        val p = PhotoFeeds.parseNasaLibrary(json, 1280)
        assertEquals(2, p.size) // square, small-only (orig is never used) and non-Space-Station are skipped
        assertEquals("https://images-assets.nasa.gov/image/a/a~medium.jpg", p[0].url)
        assertEquals("The aurora borealis blankets the Earth in this photograph from the…", p[0].title)
        assertEquals("NASA", p[0].credit)
        assertEquals("2024-10-30", p[0].date)
        assertEquals("https://images-assets.nasa.gov/image/d/d~large.jpg", p[1].url) // only one big enough
        assertEquals("Earth from the Space Station", p[1].title) // generic title replaced
        // A 1080p screen takes the 1920 rendition.
        assertEquals("https://images-assets.nasa.gov/image/a/a~large.jpg", PhotoFeeds.parseNasaLibrary(json, 1920)[0].url)
    }

    @Test fun captionsDecodeHtmlCodes() {
        // Seen on the TCL: a NASA caption with Windows-1252 quote codes.
        assertEquals("This view featuring the Aurora Australis or “southern lights”",
            PhotoFeeds.nasaTitle("iss028e1", "This view featuring the Aurora Australis or &#0147;southern lights&#0148;. More."))
        assertEquals("Tom & Jerry’s “café” — <b>", PhotoFeeds.cleanText("Tom &amp; Jerry&#8217;s &quot;café&quot;".replace("&quot;café&quot;", "&#x201C;café&#x201D;") + " &mdash; &lt;b&gt;"))
        assertEquals("&bogus; stays", PhotoFeeds.cleanText("&bogus; stays"))
    }

    @Test fun creditLines() {
        assertEquals("Public domain", PhotoFeeds.creditLine("Public domain"))
        assertEquals("NASA", PhotoFeeds.creditLine("NASA"))
        assertEquals("CC BY-SA 4.0", PhotoFeeds.creditLine("CC BY-SA 4.0"))
        assertEquals("Dominicus Johannes Bergsma. · CC BY-SA 4.0", PhotoFeeds.creditLine("Dominicus Johannes Bergsma. · CC BY-SA 4.0"))
        assertEquals("Someone · CC0", PhotoFeeds.creditLine("Someone · CC0"))
        assertEquals("© Tandem Stock/Adobe Stock", PhotoFeeds.creditLine("Tandem Stock/Adobe Stock"))
        assertEquals("", PhotoFeeds.creditLine(" "))
    }

    @Test fun nasaTitles() {
        assertEquals("A green and red aurora streaks through Earth's atmosphere",
            PhotoFeeds.nasaTitle("iss072e147641", "iss072e147641 (Nov. 9, 2024) -- A green and red aurora streaks through Earth's atmosphere."))
        assertEquals("Dark Matter Core Defies Explanation", PhotoFeeds.nasaTitle("Dark Matter Core Defies Explanation", ""))
        assertEquals("Earth from the Space Station", PhotoFeeds.nasaTitle("iss052e007904", ""))
        assertEquals("The Rion-Antirion Bridge", PhotoFeeds.nasaTitle("ISS010-E-14645",
            "ISS010-E-14645 (23 January 2005) --- The Rion-Antirion Bridge. It spans the Gulf of Corinth."))
        assertEquals("Earth from the Space Station", PhotoFeeds.nasaTitle("iss047e012345",
            "This image was taken by members of Expedition 47 on board the International Space Station."))
        assertEquals("Earth from the Space Station", PhotoFeeds.nasaTitle("Earth Observation",
            "Earth Observation taken during a night pass by the Expedition 40 crew aboard the ISS."))
        assertTrue(PhotoFeeds.nasaLibraryUrl("aurora space station", 3).endsWith("q=aurora%20space%20station&media_type=image&page_size=100&page=3"))
    }

    @Test fun wikipediaDatesReachBackAYear() {
        val now = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .parse("2026-12-01 12:00")!!.time
        val d = PhotoFeeds.wikipediaDates(now, 12, kotlin.random.Random(7))
        assertEquals(12, d.size)
        assertEquals(listOf("2026/12/01", "2026/11/30"), d.take(2))
        assertEquals(12, d.toSet().size)
        assertTrue(d.all { it >= "2025/12/01" && it <= "2026/12/01" })
        // Most of the set lies further back than the old 14-day window.
        assertTrue(d.count { it < "2026/11/17" } >= 8)
        // Another day's draw is a different set.
        val e = PhotoFeeds.wikipediaDates(now, 12, kotlin.random.Random(8))
        assertTrue(d.drop(2).intersect(e.drop(2).toSet()).size <= 3)
    }

    @Test fun freshFirstPrefersUnseen() {
        val items = listOf("a", "b", "c", "d", "b", "e")
        assertEquals(listOf("b", "d", "e", "a"), PhotoFeeds.freshFirst(items, setOf("a", "c"), 4) { it })
        assertEquals(listOf("a", "b"), PhotoFeeds.freshFirst(items, setOf("a", "b", "c", "d", "e"), 2) { it }) // all seen: original order
        assertEquals(5, PhotoFeeds.freshFirst(items, emptySet(), 10) { it }.size) // duplicates dropped
    }
}
