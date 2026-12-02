package com.auratv.launcher.screensaver

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.service.dreams.DreamService
import android.text.format.DateFormat
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import com.auratv.launcher.AuraApp
import com.auratv.launcher.ui.MinuteTicker
import com.auratv.launcher.ui.Style
import com.auratv.launcher.util.Bg
import com.auratv.launcher.util.Dp
import com.auratv.launcher.util.dp
import com.auratv.launcher.util.sizeDp
import com.auratv.launcher.wallpaper.DecodeSize
import com.auratv.launcher.wallpaper.WallpaperCatalog
import com.auratv.launcher.wallpaper.WallpaperView

/**
 * Aura's screensaver: the photo of the day (Bing or NASA, cached by [ScreensaverPhotos]) with a slow
 * Ken Burns pan, a new photo every [ROTATE_MS], and the clock and date in Aura's style. Falls back
 * to Aura's built-in wallpapers when nothing is cached (offline, first run).
 *
 * Android starts it after the idle time set in Settings → Device Preferences → Screen saver; video
 * apps keep the screen awake, so it never interrupts playback.
 */
class AuraDreamService : DreamService() {

    private lateinit var wall: WallpaperView
    private lateinit var title: TextView
    private lateinit var credit: TextView
    private lateinit var clock: TextClock
    private lateinit var date: TextClock
    /**
     * The TCL TV stops sending the system's minute tick after a standby, which froze Home's clock;
     * the screensaver's TextClocks would freeze the same way, so they get Home's own [MinuteTicker].
     */
    private val clockTicker = MinuteTicker {
        // Re-setting a TextClock's format makes it re-read the time.
        if (::clock.isInitialized) for (c in listOf(clock, date)) c.format12Hour = c.format12Hour
    }
    private val catalog by lazy { WallpaperCatalog(this) }
    private var items: List<Pair<String, ScreensaverPhotos.Cached?>> = emptyList()
    private var index = 0
    private var token = 0
    private var failures = 0
    private val next = Runnable { showNext(animate = true) }

    // Video clips: a clip, then PHOTOS_BETWEEN photos, then the next clip.
    private lateinit var fade: View
    private var clips: List<VideoClips.Clip> = emptyList()
    private var clipIndex = 0
    private var photosSinceClip = PHOTOS_BETWEEN // start with a clip when there is one
    private var videosOk = true
    private var playingClip = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        Dp.init(this)
        val prefs = (application as AuraApp).prefs
        Style.load(prefs)

        wall = WallpaperView(this).apply {
            cinematic = true
            intensity = 1
            speed = 0.8f
            parallaxEnabled = false
        }
        val shade = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(190, 0, 0, 0), Color.argb(60, 0, 0, 0), Color.TRANSPARENT))
        }
        val is24 = when (prefs.clockFormat) { 1 -> false; 2 -> true; else -> DateFormat.is24HourFormat(this) }
        clock = TextClock(this).apply {
            sizeDp(64f); typeface = Style.LIGHT; includeFontPadding = false; setTextColor(Color.WHITE)
            val f = if (is24) "HH:mm" else "h:mm"
            format12Hour = f; format24Hour = f
        }
        date = TextClock(this).apply {
            sizeDp(13f); typeface = Style.MEDIUM; letterSpacing = 0.2f; isAllCaps = true; setTextColor(Color.argb(220, 255, 255, 255))
            format12Hour = "EEEE  d MMMM"; format24Hour = "EEEE  d MMMM"
        }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(clock)
            addView(date, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 8.dp })
        }
        title = TextView(this).apply {
            sizeDp(14f); typeface = Style.MEDIUM; setTextColor(Color.WHITE); gravity = Gravity.END
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        credit = TextView(this).apply {
            sizeDp(11f); typeface = Style.REGULAR; setTextColor(Color.argb(190, 255, 255, 255)); gravity = Gravity.END
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            addView(title, LinearLayout.LayoutParams(-2, -2))
            addView(credit, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 4.dp })
        }
        // Black layer faded in and out between a clip and a photo (a SurfaceView can't fade itself).
        fade = View(this).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(wall, FrameLayout.LayoutParams(-1, -1))
            addView(fade, FrameLayout.LayoutParams(-1, -1))
            addView(shade, FrameLayout.LayoutParams(-1, 220.dp, Gravity.BOTTOM))
            // Clock on the left, the photo's title and credit on the right taking the remaining width.
            addView(LinearLayout(this@AuraDreamService).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                addView(left, LinearLayout.LayoutParams(-2, -2))
                addView(right, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 48.dp; bottomMargin = 4.dp })
            }, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { leftMargin = 56.dp; rightMargin = 56.dp; bottomMargin = 44.dp })
        }
        setContentView(root)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        val prefs = (application as AuraApp).prefs
        load()
        clips = VideoClips.cached(this)
        clockTicker.start()
        wall.onShown()
        showNext(animate = false)
        // Downloads happen only now, while the screensaver shows (never from Home): photos, then clips.
        // New ones join the rotation on the next change.
        ScreensaverPhotos.refreshIfStale(this, prefs) { if (isDreaming()) load() }
        VideoClips.refreshIfStale(this) { if (isDreaming()) clips = VideoClips.cached(this) }
    }

    private fun showNext(animate: Boolean) {
        Bg.main.removeCallbacks(next)
        if (videosOk && clips.isNotEmpty() && photosSinceClip >= PHOTOS_BETWEEN) {
            photosSinceClip = 0
            fadeThrough(animate) { playClip(clips[clipIndex++ % clips.size]) }
        } else {
            photosSinceClip++
            if (playingClip) fadeThrough(true) { playingClip = false; wall.hideVideo(); showPhoto(animate = false) }
            else showPhoto(animate)
        }
    }

    /** Fades to black, runs [then], and fades back in (plain [then] for the first item). */
    private fun fadeThrough(animate: Boolean, then: () -> Unit) {
        if (!animate) { then(); return }
        fade.animate().alpha(1f).setDuration(500).withEndAction {
            if (!isDreaming()) return@withEndAction
            then()
            fade.animate().alpha(0f).setStartDelay(250).setDuration(700).start()
        }.start()
    }

    private fun playClip(clip: VideoClips.Clip) {
        playingClip = true
        title.text = VideoFeeds.tidyTitle(clip.title) // also tidies titles saved before the cleaner existed
        credit.text = PhotoFeeds.creditLine(clip.credit)
        Log.i("AuraScreensaver", "showing clip: ${clip.credit} | ${clip.title} (${clip.seconds}s)")
        wall.showVideo(clip.file.path, object : com.auratv.launcher.wallpaper.VideoLoopPlayer.Listener {
            override fun onVideoSize(width: Int, height: Int) {}
            override fun onStruggling(dropPercent: Int) {
                // This TV can't keep up: photos only for the rest of this session.
                Log.w("AuraScreensaver", "video dropping $dropPercent% of frames: photos only")
                videosOk = false
                showNext(animate = true)
            }
            override fun onError(message: String) {
                Log.w("AuraScreensaver", "clip failed ($message): ${clip.file.name}")
                showNext(animate = true)
            }
        }, clip.zoom)
        Bg.main.postDelayed(next, clip.seconds.coerceIn(15, 90) * 1000L)
    }

    private fun isDreaming() = ::wall.isInitialized && wall.isAttachedToWindow

    private fun load() {
        val photos = ScreensaverPhotos.cached(this)
        val prefs = (application as AuraApp).prefs
        items = if (photos.isNotEmpty() && ScreensaverPhotos.source(prefs) != ScreensaverPhotos.SOURCE_AURA) {
            photos.map { ("file:" + it.file.path) to it } // photos not shown yet come first
        } else {
            catalog.all(prefs.importedWallpapers).map { it.id to null }.shuffled()
        }
        // Start from the top each time the list is (re)read, so new photos show before repeats.
        index = 0
    }

    private fun showPhoto(animate: Boolean) {
        Bg.main.removeCallbacks(next)
        val item = items.getOrNull(index) ?: return
        index = (index + 1) % items.size.coerceAtLeast(1)
        val t = ++token
        val (w, h) = DecodeSize.forScreen(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        Bg.decode.execute {
            val bmp: Bitmap? = catalog.decode(item.first, w, h)
            Bg.main.post {
                if (t != token || !isDreaming()) return@post
                if (bmp != null) {
                    wall.setImage(bmp, animate = true, zoom = animate, durationMs = if (animate) 1800 else 600)
                    // Cleaned here too: captions cached before the parser decoded HTML codes.
                    title.text = PhotoFeeds.cleanText(item.second?.title.orEmpty())
                    credit.text = PhotoFeeds.creditLine(item.second?.credit.orEmpty())
                    failures = 0
                    item.second?.let { ScreensaverPhotos.markSeen(this, it.file) }
                    Log.i("AuraScreensaver", "showing: ${item.second?.credit.orEmpty()} | ${item.second?.title ?: item.first}")
                } else if (++failures <= items.size) {
                    // The photo is gone (a refresh replaced the cache): re-read the list and move on
                    // now, instead of leaving the old picture up for another minute.
                    Log.i("AuraScreensaver", "could not show ${item.first}; reloading the list")
                    load()
                    Bg.main.postDelayed(next, 1_000)
                    return@post
                }
                Bg.main.postDelayed(next, ROTATE_MS)
            }
        }
    }

    override fun onDreamingStopped() {
        Bg.main.removeCallbacks(next)
        clockTicker.stop()
        VideoClips.cancel() // nothing keeps downloading once the screensaver is gone
        token++
        playingClip = false
        if (::wall.isInitialized) { wall.hideVideo(); wall.onHidden(); wall.releaseImages() }
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        Bg.main.removeCallbacks(next)
        clockTicker.stop()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val ROTATE_MS = 60_000L
        private const val PHOTOS_BETWEEN = 2
    }
}
