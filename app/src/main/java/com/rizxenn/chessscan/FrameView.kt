package com.rizxenn.chessscan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Overlay layar penuh: kotak yang dipas-kan ke papan + panah langkah terbaik.
 * ADJUST  = kotak bisa digeser/diubah ukurannya (menangkap sentuhan), ada kisi 8x8.
 * PASS    = tembus sentuhan; hanya siku kecil di luar papan dan panah.
 */
class FrameView(context: Context) : View(context) {
    enum class Mode { ADJUST, PASS }

    var mode = Mode.PASS
        set(value) {
            field = value
            invalidate()
        }

    /** Kotak papan dalam koordinat view. */
    val rect = RectF()

    /** Sampai 3 panah: (dari, ke) indeks petak 0..63 di layar; urutan = peringkat. */
    private var arrows: List<IntArray> = emptyList()
    var showArrow = true
    var suppressArrow = false
    var suppressAll = false
    var borderColor = Color.rgb(0, 200, 255)
        set(value) {
            field = value
            invalidate()
        }

    private val d = resources.displayMetrics.density
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 0, 200, 255); strokeWidth = 1f * d; style = Paint.Style.STROKE
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3f * d; style = Paint.Style.STROKE
    }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2.5f * d; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 255, 255); style = Paint.Style.FILL
    }
    private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 150, 200); strokeWidth = 2f * d; style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 14f * d; textAlign = Paint.Align.CENTER
        setShadowLayer(4f * d, 0f, 0f, Color.BLACK)
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 255, 170, 0); style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT
    }
    private val arrowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 255, 170, 0); style = Paint.Style.FILL
    }

    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; isFakeBoldText = true
    }

    private var drag = 0 // 0 tidak ada, 1 geser, 2 TL, 3 TR, 4 BL, 5 BR
    private var lastX = 0f
    private var lastY = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (rect.isEmpty() && w > 0 && h > 0) {
            val side = min(w, h) * 0.86f
            rect.set((w - side) / 2f, (h - side) / 2f, (w + side) / 2f, (h + side) / 2f)
        }
    }

    /** Kotak papan dalam koordinat layar (piksel). */
    fun screenRect(): RectF {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        return RectF(rect.left + loc[0], rect.top + loc[1], rect.right + loc[0], rect.bottom + loc[1])
    }

    /** Pasang kotak dari koordinat layar. */
    fun setScreenRect(l: Float, t: Float, r: Float, b: Float) {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        rect.set(l - loc[0], t - loc[1], r - loc[0], b - loc[1])
        invalidate()
    }

    fun setArrows(list: List<IntArray>) {
        arrows = list.filter { it.size == 2 && it[0] in 0..63 && it[1] in 0..63 }.take(3)
        invalidate()
    }

    fun clearArrows() = setArrows(emptyList())

    fun hasArrows() = arrows.isNotEmpty()

    /** Petak layar (baris*8+kolom) yang tertutup panah/lencana kita sendiri; bacaannya tidak boleh dipercaya. */
    fun coveredCells(): BooleanArray {
        val out = BooleanArray(64)
        for (a in arrows) {
            val x0 = a[0] % 8 + 0.5f
            val y0 = a[0] / 8 + 0.5f
            val x1 = a[1] % 8 + 0.5f
            val y1 = a[1] / 8 + 0.5f
            val len = kotlin.math.hypot(x1 - x0, y1 - y0).coerceAtLeast(0.01f)
            val px = -(y1 - y0) / len
            val py = (x1 - x0) / len
            val n = (len / 0.15f).toInt() + 1
            for (i in 0..n) {
                val t = i.toFloat() / n
                for (o in floatArrayOf(-0.22f, 0f, 0.22f)) {
                    val cx = x0 + (x1 - x0) * t + px * o
                    val cy = y0 + (y1 - y0) * t + py * o
                    val c = cx.toInt()
                    val r = cy.toInt()
                    if (c in 0..7 && r in 0..7) out[r * 8 + c] = true
                }
            }
            out[a[0]] = true
            out[a[1]] = true
        }
        return out
    }

    override fun onDraw(canvas: Canvas) {
        if (suppressAll) return
        val r = rect
        if (r.isEmpty()) return
        if (mode == Mode.ADJUST) {
            val s = r.width() / 8f
            for (i in 1..7) {
                canvas.drawLine(r.left + i * s, r.top, r.left + i * s, r.bottom, gridPaint)
                canvas.drawLine(r.left, r.top + i * s, r.right, r.top + i * s, gridPaint)
            }
            borderPaint.color = borderColor
            canvas.drawRect(r, borderPaint)
            for (p in corners()) {
                canvas.drawCircle(p[0], p[1], 13f * d, handleFill)
                canvas.drawCircle(p[0], p[1], 13f * d, handleRing)
            }
            canvas.drawText("Pas-kan kotak ke papan, lalu tekan ON", r.centerX(), max(24f * d, r.top - 14f * d), textPaint)
        } else {
            bracketPaint.color = borderColor
            val g = 4f * d
            val len = 18f * d
            val l = r.left - g
            val t = r.top - g
            val rr = r.right + g
            val b = r.bottom + g
            canvas.drawLine(l, t, l + len, t, bracketPaint); canvas.drawLine(l, t, l, t + len, bracketPaint)
            canvas.drawLine(rr, t, rr - len, t, bracketPaint); canvas.drawLine(rr, t, rr, t + len, bracketPaint)
            canvas.drawLine(l, b, l + len, b, bracketPaint); canvas.drawLine(l, b, l, b - len, bracketPaint)
            canvas.drawLine(rr, b, rr - len, b, bracketPaint); canvas.drawLine(rr, b, rr, b - len, bracketPaint)
            if (showArrow && !suppressArrow) {
                // gambar dari peringkat terendah dulu supaya yang terbaik ada di paling atas
                for (i in arrows.indices.reversed()) drawArrow(canvas, arrows[i][0], arrows[i][1], i)
            }
        }
    }

    private fun drawArrow(canvas: Canvas, from: Int, to: Int, rank: Int) {
        val s = rect.width() / 8f
        val col = Ui.rankColor(rank)
        val alpha = if (rank == 0) 235 else 205
        val c = Color.argb(alpha, Color.red(col), Color.green(col), Color.blue(col))
        arrowPaint.color = c
        arrowFill.color = c
        // sedikit geser supaya panah yang berbagi petak asal tidak tumpang tindih penuh
        val off = if (rank == 0) 0f else (if (rank == 1) -0.07f else 0.07f) * s
        val x0 = rect.left + (from % 8 + 0.5f) * s
        val y0 = rect.top + (from / 8 + 0.5f) * s
        val x1 = rect.left + (to % 8 + 0.5f) * s
        val y1 = rect.top + (to / 8 + 0.5f) * s
        val ang = atan2(y1 - y0, x1 - x0)
        val px = -sin(ang)
        val py = cos(ang)
        val ax = x0 + px * off
        val ay = y0 + py * off
        val bx2 = x1 + px * off
        val by2 = y1 + py * off
        val thick = if (rank == 0) 0.085f else 0.058f
        val head = (if (rank == 0) 0.34f else 0.28f) * s
        val hw = (if (rank == 0) 0.30f else 0.24f) * s
        val bx = bx2 - head * cos(ang)
        val by = by2 - head * sin(ang)
        arrowPaint.strokeWidth = max(2.5f * d, thick * s)
        canvas.drawLine(ax, ay, bx, by, arrowPaint)
        val path = Path()
        path.moveTo(bx2, by2)
        path.lineTo(bx + px * hw / 2f, by + py * hw / 2f)
        path.lineTo(bx - px * hw / 2f, by - py * hw / 2f)
        path.close()
        canvas.drawPath(path, arrowFill)
        // lencana nomor di petak tujuan
        val rr = 0.15f * s
        val cx = bx2 - cos(ang) * 0.0f + px * 0f
        badgeBg.color = Color.argb(240, Color.red(col), Color.green(col), Color.blue(col))
        canvas.drawCircle(cx + 0.26f * s, by2 - 0.26f * s, rr, badgeBg)
        badgeText.textSize = rr * 1.45f
        canvas.drawText((rank + 1).toString(), cx + 0.26f * s, by2 - 0.26f * s + rr * 0.5f, badgeText)
    }

    private fun corners(): List<FloatArray> = listOf(
        floatArrayOf(rect.left, rect.top), floatArrayOf(rect.right, rect.top),
        floatArrayOf(rect.left, rect.bottom), floatArrayOf(rect.right, rect.bottom)
    )

    private fun hit(x: Float, y: Float): Int {
        val reach = 34f * d
        val cs = corners()
        for (i in cs.indices) if (abs(x - cs[i][0]) < reach && abs(y - cs[i][1]) < reach) return 2 + i
        return if (rect.contains(x, y)) 1 else 0
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (mode != Mode.ADJUST) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drag = hit(e.x, e.y)
                lastX = e.x
                lastY = e.y
                return drag != 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (drag == 1) {
                    rect.offset(e.x - lastX, e.y - lastY)
                } else if (drag >= 2) {
                    resizeCorner(e.x, e.y)
                }
                lastX = e.x
                lastY = e.y
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drag = 0
        }
        return true
    }

    private fun resizeCorner(x: Float, y: Float) {
        val left = drag == 2 || drag == 4
        val top = drag == 2 || drag == 3
        val ax = if (left) rect.right else rect.left
        val ay = if (top) rect.bottom else rect.top
        val side = max(max(abs(x - ax), abs(y - ay)), 80f * d)
        val nl = if (left) ax - side else ax
        val nr = if (left) ax else ax + side
        val nt = if (top) ay - side else ay
        val nb = if (top) ay else ay + side
        rect.set(nl, nt, nr, nb)
    }
}
