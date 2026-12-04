package com.example.fishhelper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.reflect.KProperty

class IntPref(private val sp: SharedPreferences, private val key: String, private val def: Int) {
    operator fun getValue(t: Any?, p: KProperty<*>): Int = sp.getInt(key, def)
    operator fun setValue(t: Any?, p: KProperty<*>, v: Int) {
        sp.edit().putInt(key, v).apply()
    }
}

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("fish", Context.MODE_PRIVATE)
    var lakeX by IntPref(sp, "lakeX", -1)
    var lakeY by IntPref(sp, "lakeY", -1)
    var bagX by IntPref(sp, "bagX", -1)
    var bagY by IntPref(sp, "bagY", -1)
    var castHoldMs by IntPref(sp, "castHoldMs", 1050)
    var jitterPx by IntPref(sp, "jitterPx", 40)
    var biteTimeoutSec by IntPref(sp, "biteTimeoutSec", 45)
    var thresholdPct by IntPref(sp, "thresholdPct", 12)
    var afterCatchMs by IntPref(sp, "afterCatchMs", 1500)
    var reelGapMs by IntPref(sp, "reelGapMs", 150)
    var maxReelTaps by IntPref(sp, "maxReelTaps", 15)
}

@Suppress("DEPRECATION")
class ScreenCapture(ctx: Context, private val projection: MediaProjection) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dpi = ctx.resources.configuration.densityDpi
    private var w = 0
    private var h = 0
    private var reader: ImageReader? = null
    private var vd: VirtualDisplay? = null
    private var last: Bitmap? = null

    init {
        val s = realSize()
        w = s.first; h = s.second
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        vd = projection.createVirtualDisplay(
            "fish", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface, null, null
        )
    }

    private fun realSize(): Pair<Int, Int> {
        val dm = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        return Pair(dm.widthPixels, dm.heightPixels)
    }

    private fun syncSize() {
        val s = realSize()
        if (s.first == w && s.second == h) return
        w = s.first; h = s.second
        val old = reader
        val nr = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        vd?.resize(w, h, dpi)
        vd?.surface = nr.surface
        reader = nr
        old?.close()
        last = null
    }

    @Synchronized
    fun grab(): Bitmap? {
        syncSize()
        var img: Image? = null
        try { img = reader?.acquireLatestImage() } catch (_: Exception) {}
        if (img != null) {
            try {
                val p = img.planes[0]
                val rowPadding = p.rowStride - p.pixelStride * w
                val full = Bitmap.createBitmap(w + rowPadding / p.pixelStride, h, Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(p.buffer)
                last = if (rowPadding == 0) full else Bitmap.createBitmap(full, 0, 0, w, h)
            } finally {
                img.close()
            }
        }
        return last
    }

    fun release() {
        try { vd?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
    }
}

object Matcher {
    class Hit(val x: Int, val y: Int, val score: Float)
    private class Gray(val w: Int, val h: Int, val d: IntArray)

    private fun gray(b: Bitmap, s: Int): Gray {
        val bw = b.width
        val bh = b.height
        val px = IntArray(bw * bh)
        b.getPixels(px, 0, bw, 0, 0, bw, bh)
        val w = bw / s
        val h = bh / s
        val out = IntArray(w * h)
        val area = s * s
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0
                for (dy in 0 until s) {
                    var i = (y * s + dy) * bw + x * s
                    for (dx in 0 until s) {
                        val c = px[i++]
                        sum += (((c shr 16) and 255) * 30 + ((c shr 8) and 255) * 59 + (c and 255) * 11) / 100
                    }
                }
                out[y * w + x] = sum / area
            }
        }
        return Gray(w, h, out)
    }

    private fun sad(a: Gray, t: Gray, ox: Int, oy: Int, limit: Long): Long {
        var sum = 0L
        for (y in 0 until t.h) {
            var ai = (oy + y) * a.w + ox
            var ti = y * t.w
            for (x in 0 until t.w) {
                sum += abs(a.d[ai++] - t.d[ti++])
            }
            if (sum >= limit) return sum
        }
        return sum
    }

    fun find(screen: Bitmap, tpl: Bitmap, thr: Float): Hit? {
        val s = when {
            min(tpl.width, tpl.height) >= 32 -> 4
            min(tpl.width, tpl.height) >= 16 -> 2
            else -> 1
        }
        val sg = gray(screen, s)
        val tg = gray(tpl, s)
        if (tg.w < 2 || tg.h < 2 || tg.w > sg.w || tg.h > sg.h) return null

        var best = Long.MAX_VALUE
        var bx = 0
        var by = 0
        for (y in 0..(sg.h - tg.h)) {
            for (x in 0..(sg.w - tg.w)) {
                val v = sad(sg, tg, x, y, best)
                if (v < best) { best = v; bx = x; by = y }
            }
        }
        var score = best.toFloat() / (tg.w * tg.h * 255f)
        var px = bx * s
        var py = by * s

        if (s > 1) {
            if (score > thr * 2) return null
            val sf = gray(screen, 1)
            val tf = gray(tpl, 1)
            var b2 = Long.MAX_VALUE
            var nx = px
            var ny = py
            val y0 = max(0, py - s * 2)
            val y1 = min(sf.h - tf.h, py + s * 2)
            val x0 = max(0, px - s * 2)
            val x1 = min(sf.w - tf.w, px + s * 2)
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val v = sad(sf, tf, x, y, b2)
                    if (v < b2) { b2 = v; nx = x; ny = y }
                }
            }
            if (b2 == Long.MAX_VALUE) return null
            score = b2.toFloat() / (tf.w * tf.h * 255f)
            px = nx; py = ny
        }
        if (score > thr) return null
        return Hit(px + tpl.width / 2, py + tpl.height / 2, score)
    }
}

class TapService : AccessibilityService() {
    companion object {
        @Volatile var instance: TapService? = null
    }

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun press(x: Int, y: Int, durMs: Long): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, maxOf(1L, durMs)))
            .build()
        val latch = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        Handler(Looper.getMainLooper()).post {
            val started = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { ok.set(true); latch.countDown() }
                override fun onCancelled(d: GestureDescription?) { latch.countDown() }
            }, null)
            if (!started) latch.countDown()
        }
        latch.await(durMs + 3000, TimeUnit.MILLISECONDS)
        return ok.get()
    }
}
