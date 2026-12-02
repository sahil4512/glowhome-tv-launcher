package com.auratv.launcher.screensaver

import com.auratv.launcher.screensaver.VideoFeeds.Rendition

/**
 * Which copy of a video this TV should download, decided from the TV itself (pure, unit tested).
 *
 * - Size: the screen's own size class. A 720p screen gets 720p (a 1080p copy only when no 720p one
 *   exists: Commons sometimes has none); a 1080p+ screen gets up to 1080p. Never above the decoder's limit.
 * - Frame rate: 60 fps only on TVs that are not low-memory devices and only when that copy is at most
 *   [MAX_60FPS_BPS] (60 fps doubles the data for a calm screensaver).
 * - The TV must decode it in hardware ([Caps.decodes]), so nothing is downloaded that would stutter.
 */
object VideoProfile {

    const val MAX_60FPS_BPS = 10_000_000

    /** [decodes] answers "can a hardware decoder play mime at w×h@fps?" (MediaCodecList on the TV). */
    class Caps(val screenWidth: Int, val screenHeight: Int, val lowRam: Boolean,
               val decodes: (mime: String, width: Int, height: Int, fps: Int) -> Boolean) {
        /** 720 for screens up to 720p, 1080 above. */
        val targetHeight: Int get() = if (minOf(screenWidth, screenHeight) > 800) 1080 else 720
        val allow60: Boolean get() = !lowRam
        override fun toString() = "screen ${screenWidth}x$screenHeight, target ${targetHeight}p, ${if (allow60) "60" else "30"} fps max" +
            if (lowRam) " (low-RAM TV)" else ""
    }

    fun pick(renditions: List<Rendition>, caps: Caps): Rendition? {
        val usable = renditions.filter { r ->
            r.height in 720..1080 &&
                (r.fps <= 30 || (caps.allow60 && r.bitsPerSec <= MAX_60FPS_BPS)) &&
                caps.decodes(r.mime, r.width, r.height, if (r.fps > 0) r.fps else 30)
        }
        if (usable.isEmpty()) return null
        val atTarget = usable.filter { it.height == caps.targetHeight }
        val pool = atTarget.ifEmpty {
            // No copy at the screen's size: the nearest one (smaller first on a 1080p screen, larger on 720p).
            val below = usable.filter { it.height < caps.targetHeight }
            if (caps.targetHeight == 1080 && below.isNotEmpty()) below else usable
        }
        // Prefer the higher frame rate that survived the rules, then the lower bitrate.
        return pool.sortedWith(compareByDescending<Rendition> { it.fps }.thenBy { it.bitsPerSec }).first()
    }
}
