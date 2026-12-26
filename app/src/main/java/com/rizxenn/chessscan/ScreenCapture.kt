package com.rizxenn.chessscan

import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/** Potongan layar dalam ARGB. [x0],[y0] = posisi pojok kiri-atas potongan di layar. */
class RegionPixels(val px: IntArray, val w: Int, val h: Int, val x0: Int, val y0: Int)

/**
 * Menangkap layar lewat MediaProjection. Frame terbaru selalu disimpan,
 * karena VirtualDisplay hanya mengirim frame baru saat isi layar berubah.
 */
class ScreenCapture(private val projection: MediaProjection) {
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    private val lock = Any()
    private var held: Image? = null

    @Volatile
    var frameCounter = 0L
        private set
    var width = 0
        private set
    var height = 0
        private set

    fun ensure(w: Int, h: Int, dpi: Int) {
        if (w == width && h == height && display != null) return
        release()
        val t = HandlerThread("rizxenn-capture")
        t.start()
        thread = t
        val handler = Handler(t.looper)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ rd ->
            val img = try {
                rd.acquireLatestImage()
            } catch (e: Exception) {
                null
            }
            if (img != null) {
                synchronized(lock) {
                    held?.close()
                    held = img
                    frameCounter++
                }
            }
        }, handler)
        reader = r
        width = w
        height = h
        display = projection.createVirtualDisplay(
            "rizxenn-scan", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler
        )
    }

    /** Salin potongan [x0,x1) x [y0,y1) dari frame terbaru. */
    fun grab(x0: Int, y0: Int, x1: Int, y1: Int): RegionPixels? {
        synchronized(lock) {
            val img = held ?: return null
            val plane = img.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixStride = plane.pixelStride
            val cx0 = x0.coerceIn(0, img.width - 1)
            val cy0 = y0.coerceIn(0, img.height - 1)
            val cx1 = x1.coerceIn(cx0 + 1, img.width)
            val cy1 = y1.coerceIn(cy0 + 1, img.height)
            val w = cx1 - cx0
            val h = cy1 - cy0
            if (w < 16 || h < 16) return null
            val out = IntArray(w * h)
            val row = ByteArray(w * pixStride)
            for (y in 0 until h) {
                buf.position((cy0 + y) * rowStride + cx0 * pixStride)
                buf.get(row, 0, w * pixStride)
                var o = y * w
                var i = 0
                for (x in 0 until w) {
                    val r = row[i].toInt() and 255
                    val g = row[i + 1].toInt() and 255
                    val b = row[i + 2].toInt() and 255
                    out[o++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    i += pixStride
                }
            }
            return RegionPixels(out, w, h, cx0, cy0)
        }
    }

    /** Tunggu sampai ada frame baru setelah [counter]. True kalau datang sebelum waktu habis. */
    fun waitForFrameAfter(counter: Long, timeoutMs: Long): Boolean {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (frameCounter > counter) return true
            try {
                Thread.sleep(8)
            } catch (e: InterruptedException) {
                return false
            }
        }
        return frameCounter > counter
    }

    fun release() {
        synchronized(lock) {
            held?.close()
            held = null
        }
        display?.release()
        display = null
        reader?.close()
        reader = null
        thread?.quitSafely()
        thread = null
        width = 0
        height = 0
    }
}
