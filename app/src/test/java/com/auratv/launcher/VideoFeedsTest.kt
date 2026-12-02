package com.auratv.launcher

import com.auratv.launcher.screensaver.VideoFeeds
import com.auratv.launcher.screensaver.VideoFeeds.Rendition
import com.auratv.launcher.screensaver.VideoProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoFeedsTest {

    private fun ok(name: String, w: Int = 1920, h: Int = 1080, sec: Double = 120.0, lic: String = "CC BY 3.0", vp9: Boolean = true) =
        VideoFeeds.passes(name, w, h, sec, lic, vp9)

    @Test fun filterKeepsNatureTimelapses() {
        // Real Commons titles: Mount Bromo (the owner liked it), auroras, clouds, sunsets.
        assertTrue(ok("Mount Bromo HD Timelapse Movie by Justin Ng"))
        assertTrue(ok("Northern Lights in Motion- Timelapse of a Severe G4 Storm in 4K"))
        assertTrue(ok("Cloud timelapse in New Mexico"))
        assertTrue(ok("Time-lapse of Sunset, Moonset and Sunrise at Cape Keraudren, Western Australia"))
        assertTrue(ok("Wolken Zeitraffer - Clouds Timelapse 4K HD 24FPS"))
        assertTrue(ok("Southern sky time-lapse", lic = "Public domain"))
    }

    @Test fun filterDropsWhatTheOwnerDidNotWant() {
        assertEquals("not a time-lapse", VideoFeeds.rejectReason("Aurora 2", 1920, 1080, 101.0, "CC BY 3.0", true))
        assertEquals("not sky or landscape", VideoFeeds.rejectReason("Timelapse - Australia and South Asia", 1920, 1080, 293.0, "CC BY 3.0", true))
        assertTrue(VideoFeeds.rejectReason("Walk Madeira- Boca da Corrida to Encumeada (Timelapse) mountain", 1920, 1080, 371.0, "CC BY 3.0", true)!!.startsWith("excluded"))
        assertTrue(VideoFeeds.rejectReason("Time-lapse sunset Berlin Brandenburg Airport", 1920, 1080, 41.0, "CC0", true)!!.startsWith("excluded"))
        assertTrue(VideoFeeds.rejectReason("Time-lapse from ship departing Icy Strait, Alaska, at sunset", 3840, 2160, 44.0, "CC BY 3.0", true)!!.startsWith("excluded"))
        assertTrue(VideoFeeds.rejectReason("Multi-Day Timelapse of Saharan Dust storm (CIRA 2024 - labels)", 1920, 1080, 60.0, "CC BY 3.0", true)!!.startsWith("excluded"))
        // Quality rules.
        assertFalse(ok("Clouds timelapse", 1280, 720))                // 720p only
        assertFalse(ok("Aurora timelapse", 1920, 1440))               // not widescreen
        assertFalse(ok("Milky Way Timelapse", sec = 5.0))             // too short
        assertFalse(ok("Sunset timelapse", lic = "CC BY-NC 4.0"))     // not a free licence
        assertFalse(ok("Sunset timelapse", vp9 = false))              // no VP9 copy for the TV
    }

    @Test fun parsesARealCommonsSearch() {
        val json = javaClass.getResource("/commons_timelapse_aurora.json")!!.readText()
        val list = VideoFeeds.parseCommons(json)
        assertTrue("expected a few auroras, got ${list.map { it.title }}", list.size in 2..20)
        for (s in list) {
            assertTrue(s.id, s.id.startsWith("commons:"))
            assertTrue(s.renditions.isNotEmpty())
            assertTrue(s.renditions.all { it.mime == "video/x-vnd.on2.vp9" && it.height >= 720 && it.url.startsWith("https://upload.wikimedia.org/") })
            assertTrue(s.credit, s.credit.contains("CC") || s.credit.contains("Public domain", true))
            assertEquals(1.03f, s.zoom)
        }
        assertTrue(list.none { it.title.contains("Aurora 2") })
    }

    @Test fun tidiesTheRealTimelapseTitles() {
        // The 22 Commons file names that passed the filter on 2026-11-30 (minus near-duplicates).
        val cases = linkedMapOf(
            "Morgen Wolken Zeitraffer - Morning Clouds Timelapse (Royalty Free) (Kostenlos) 4096x2304p 100FPS" to "Morning Clouds time-lapse",
            "Wolken Zeitraffer - Clouds Timelapse 4K HD 24FPS" to "Clouds time-lapse",
            "Mount Bromo HD Timelapse Movie by Justin Ng" to "Mount Bromo time-lapse",
            "Dark Skies (Timelapse HD)" to "Dark Skies",
            "Aurora Borealis Timelapse 4K UHD" to "Aurora Borealis time-lapse",
            "Northern Lights in Motion- Timelapse of a Severe G4 Storm in 4K" to "Northern Lights in Motion – time-lapse of a Severe G4 Storm",
            "Time Lapse Sunset 4K 4096x2304" to "Sunset time-lapse",
            "Sunset timelapse in Funchal - 2014" to "Sunset time-lapse in Funchal",
            "Time-lapse of Sunset, Moonset and Sunrise at Cape Keraudren, Western Australia from September 2022" to
                "Time-lapse of Sunset, Moonset and Sunrise at Cape Keraudren, Western Australia",
            "Time-lapse of sunset at Pilliga Forest, New South Wales, Australia in 2021" to "Time-lapse of sunset at Pilliga Forest, New South Wales, Australia",
            "2012-07-29 14-54-20-timelapse-clouds-belfort-part1" to "Clouds Belfort time-lapse",
            "2011-11-20 17-15-27-timelapse-clouds-belfort-47.651795-6.846655" to "Clouds Belfort time-lapse",
            "Timelapse-clouds-belfort-47.651795-6.846655" to "Clouds Belfort time-lapse",
            "2011-09-05 22-54-01-timelapse-clouds-evening" to "Clouds Evening time-lapse",
            "Cloud timelapse in New Mexico" to "Cloud time-lapse in New Mexico",
            "May 2024 aurora timelapse near Calgary" to "May 2024 aurora time-lapse near Calgary",
            "Aurora borealis timelapse" to "Aurora borealis time-lapse",
            "Southern sky time-lapse" to "Southern sky time-lapse",
            "Time-lapse of Gold Harbour, South Georgia Island" to "Time-lapse of Gold Harbour, South Georgia Island",
            "Timelapse of Swiss mountains" to "Time-lapse of Swiss mountains",
            "Earth from the International Space Station" to "Earth from the International Space Station",
        )
        for ((raw, want) in cases) {
            val got = VideoFeeds.tidyTitle(raw)
            assertEquals(raw, want, got)
            assertEquals("idempotent: $raw", got, VideoFeeds.tidyTitle(got))
        }
    }

    @Test fun nasaSourcesAndPieces() {
        assertEquals(3, VideoFeeds.NASA.size)
        val ev = VideoFeeds.NASA[0]
        assertEquals("https://images-assets.nasa.gov/video/NHQ_2020_1221_Earth%20Views/NHQ_2020_1221_Earth%20Views~medium.mp4", ev.renditions[0].url)
        assertEquals(20, VideoFeeds.pieceStart(2640, 60, 0.0))
        assertEquals(2560, VideoFeeds.pieceStart(2640, 60, 1.0))   // ends 20 s before the end
        assertEquals(0, VideoFeeds.pieceStart(50, 60, 0.7))       // shorter than a piece: from the start
        assertTrue(VideoFeeds.commonsSearchUrl("timelapse aurora").contains("gsrsearch=filetype%3Avideo%20timelapse%20aurora"))
    }

    // ---------------- which copy each TV gets ----------------

    private val nasa = VideoFeeds.NASA[0].renditions            // 720p30 2.2 Mbps, 720p60 18 Mbps
    private val nasaSmall60 = VideoFeeds.NASA[2].renditions     // 720p30, 720p60 9 Mbps
    private val bromo = listOf(Rendition("u1080", "video/x-vnd.on2.vp9", 1920, 1080, 0, 4_165_888))
    private val both = listOf(Rendition("u720", "video/x-vnd.on2.vp9", 1280, 720, 0, 2_000_000)) + bromo
    private val all = { _: String, _: Int, _: Int, _: Int -> true }

    @Test fun tclGets720p30() {
        // TCL UnionTV: 1280x720 screen, low-RAM, Realtek decoders up to 1080p.
        val tcl = VideoProfile.Caps(1280, 720, lowRam = true) { _, w, h, _ -> w <= 1920 && h <= 1088 }
        assertEquals(30, VideoProfile.pick(nasa, tcl)!!.fps)
        assertEquals(30, VideoProfile.pick(nasaSmall60, tcl)!!.fps)   // low-RAM: never 60 fps
        assertEquals(720, VideoProfile.pick(both, tcl)!!.height)      // 720p when it exists
        assertEquals(1080, VideoProfile.pick(bromo, tcl)!!.height)    // only 1080p exists: that (TCL plays it at 0 drops)
    }

    @Test fun strongerTvsGetMore() {
        val fhd = VideoProfile.Caps(1920, 1080, lowRam = false, decodes = all)
        assertEquals(30, VideoProfile.pick(nasa, fhd)!!.fps)          // 18 Mbps 60 fps copy is too heavy
        assertEquals(60, VideoProfile.pick(nasaSmall60, fhd)!!.fps)   // 9 Mbps 60 fps copy is fine
        assertEquals(1080, VideoProfile.pick(both, fhd)!!.height)
        val uhd = VideoProfile.Caps(3840, 2160, lowRam = false, decodes = all)
        assertEquals(1080, VideoProfile.pick(both, uhd)!!.height)     // never above 1080p
    }

    @Test fun nothingTheTvCannotDecode() {
        val noVp9 = VideoProfile.Caps(1920, 1080, lowRam = false) { mime, _, _, _ -> mime == "video/avc" }
        assertNull(VideoProfile.pick(bromo, noVp9))
        assertNotNull(VideoProfile.pick(nasa, noVp9))
    }
}
