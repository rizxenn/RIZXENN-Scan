package com.rizxenn.chessscan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Satu baris hasil analisis untuk ditampilkan di panel. */
class LineData(
    val rank: Int,
    val move: String,
    val score: String,
    val chance: Float,
    val win: Float,
    val draw: Float,
    val loss: Float
)

/** Batang menang / seri / kalah. */
class WdlBar(context: Context) : View(context) {
    private var w = 0f
    private var dr = 0f
    private var l = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun set(win: Float, draw: Float, loss: Float) {
        w = win; dr = draw; l = loss
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val total = (w + dr + l).takeIf { it > 0.01f } ?: 100f
        val h = height.toFloat()
        val r = h / 2f
        paint.color = Ui.STROKE
        rect.set(0f, 0f, width.toFloat(), h)
        canvas.drawRoundRect(rect, r, r, paint)
        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), h)
        val ww = width * (w / total)
        val dw = width * (dr / total)
        paint.color = Ui.GREEN
        canvas.drawRoundRect(RectF(0f, 0f, ww + r, h), r, r, paint)
        paint.color = Color.rgb(100, 116, 139)
        canvas.drawRect(ww, 0f, ww + dw, h, paint)
        paint.color = Ui.RED
        canvas.drawRoundRect(RectF(ww + dw - r, 0f, width.toFloat(), h), r, r, paint)
        // tumpang tindih ujung bulat: gambar ulang tengah supaya sambungan rapi
        paint.color = Color.rgb(100, 116, 139)
        canvas.drawRect(ww, 0f, ww + dw, h, paint)
        canvas.restore()
    }
}

private class LineRow(context: Context) : LinearLayout(context) {
    private val badge = TextView(context)
    private val move = TextView(context)
    private val score = TextView(context)
    private val chance = TextView(context)
    private val bar = WdlBar(context)

    init {
        orientation = VERTICAL
        background = Ui.rounded(context, Ui.BG, 10f, Ui.STROKE)
        val p = Ui.dp(context, 8f)
        setPadding(p, Ui.dp(context, 6f), p, Ui.dp(context, 7f))

        val top = LinearLayout(context)
        top.orientation = HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL

        badge.gravity = Gravity.CENTER
        badge.setTextColor(Color.WHITE)
        badge.textSize = 11f
        badge.typeface = Typeface.DEFAULT_BOLD
        val bs = Ui.dp(context, 20f)
        top.addView(badge, LayoutParams(bs, bs))

        move.setTextColor(Ui.TEXT)
        move.textSize = 16f
        move.typeface = Typeface.DEFAULT_BOLD
        val mlp = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        mlp.leftMargin = Ui.dp(context, 8f)
        top.addView(move, mlp)

        score.setTextColor(Ui.MUTED)
        score.textSize = 12f
        score.setPadding(0, 0, Ui.dp(context, 8f), 0)
        top.addView(score)

        chance.textSize = 16f
        chance.typeface = Typeface.DEFAULT_BOLD
        chance.minWidth = Ui.dp(context, 52f)
        chance.gravity = Gravity.END
        top.addView(chance)
        addView(top)

        val blp = LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 5f))
        blp.topMargin = Ui.dp(context, 5f)
        addView(bar, blp)
    }

    fun bind(d: LineData) {
        val col = Ui.rankColor(d.rank)
        badge.text = (d.rank + 1).toString()
        badge.background = Ui.rounded(context, col, 6f)
        move.text = d.move
        score.text = d.score
        chance.text = String.format(java.util.Locale.US, "%.0f%%", d.chance)
        chance.setTextColor(col)
        bar.set(d.win, d.draw, d.loss)
    }
}

/** Panel mengambang: header (seret / lipat / tutup), 3 baris analisis, status, tombol. */
class PanelView(context: Context) : LinearLayout(context) {
    var onAtur: () -> Unit = {}
    var onToggle: () -> Unit = {}
    var onCalibrate: () -> Unit = {}
    var onClose: () -> Unit = {}
    var onFlip: () -> Unit = {}
    var onArrow: () -> Unit = {}
    var onOpponent: () -> Unit = {}
    var onStrength: () -> Unit = {}
    var onProfile: () -> Unit = {}
    var onCollapseChanged: (Boolean) -> Unit = {}

    private fun dp(v: Float) = Ui.dp(context, v)

    val header = LinearLayout(context)
    private val dot = View(context)
    private val title = TextView(context)
    private val summary = TextView(context)
    private val chevron = TextView(context)
    private val closeBtn = TextView(context)

    private val body = LinearLayout(context)
    private val linesBox = LinearLayout(context)
    private val statusText = TextView(context)
    private val rows = Array(3) { LineRow(context) }

    val btnAtur = btn("ATUR") { onAtur() }
    val btnOn = btn("ON") { onToggle() }
    val btnCal = btn("KALIBRASI") { onCalibrate() }
    val btnFlip = btn("BALIK") { onFlip() }
    val btnArrow = btn("PANAH") { onArrow() }
    val btnOpp = btn("LAWAN") { onOpponent() }
    val btnStrength = btn("KUAT") { onStrength() }
    val btnProfile = btn("PROFIL 1") { onProfile() }

    var collapsed = false
        private set

    init {
        orientation = VERTICAL
        background = Ui.rounded(context, Color.argb(244, 17, 26, 43), 16f, Ui.STROKE)
        setPadding(dp(10f), dp(8f), dp(10f), dp(10f))
        minimumWidth = dp(284f)

        // header
        header.orientation = HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        dot.background = Ui.rounded(context, Ui.ACCENT, 5f)
        header.addView(dot, LayoutParams(dp(10f), dp(10f)))
        title.text = "RIZXENN"
        title.setTextColor(Ui.TEXT)
        title.textSize = 14f
        title.typeface = Typeface.DEFAULT_BOLD
        title.letterSpacing = 0.08f
        val tlp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        tlp.leftMargin = dp(8f)
        header.addView(title, tlp)
        summary.setTextColor(Ui.MUTED)
        summary.textSize = 12f
        summary.maxLines = 1
        summary.visibility = View.GONE
        val slp = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        slp.leftMargin = dp(10f)
        header.addView(summary, slp)
        val spacer = View(context)
        header.addView(spacer, LayoutParams(0, 1, 1f).also { })
        chevron.text = "▾"
        closeBtn.text = "✕"
        for (t in arrayOf(chevron, closeBtn)) {
            t.setTextColor(Ui.MUTED)
            t.textSize = 16f
            t.gravity = Gravity.CENTER
            t.background = Ui.rounded(context, Ui.BTN, 8f)
        }
        chevron.setOnClickListener { setCollapsed(!collapsed) }
        closeBtn.setOnClickListener { onClose() }
        val clp = LayoutParams(dp(32f), dp(28f))
        clp.leftMargin = dp(6f)
        header.addView(chevron, clp)
        header.addView(closeBtn, LayoutParams(dp(32f), dp(28f)).also { it.leftMargin = dp(6f) })
        addView(header)

        // body
        body.orientation = VERTICAL
        linesBox.orientation = VERTICAL
        for (r in rows) {
            val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(6f)
            r.visibility = View.GONE
            linesBox.addView(r, lp)
        }
        body.addView(linesBox)

        statusText.setTextColor(Ui.MUTED)
        statusText.textSize = 12f
        statusText.text = "RIZXENN Scan siap"
        statusText.setPadding(dp(2f), dp(8f), dp(2f), dp(4f))
        body.addView(statusText)

        body.addView(row(btnAtur, btnOn, btnCal))
        body.addView(row(btnArrow, btnOpp, btnStrength))
        body.addView(row(btnFlip, btnProfile))
        val blp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        blp.topMargin = dp(6f)
        addView(body, blp)
        setButtonColor(btnOn, Ui.GREEN)
    }

    fun setCollapsed(c: Boolean) {
        collapsed = c
        body.visibility = if (c) View.GONE else View.VISIBLE
        summary.visibility = if (c) View.VISIBLE else View.GONE
        chevron.text = if (c) "▴" else "▾"
        onCollapseChanged(c)
    }

    fun toggleCollapsed() = setCollapsed(!collapsed)

    fun setDot(color: Int) {
        dot.background = Ui.rounded(context, color, 5f)
    }

    fun setStatus(text: String) {
        statusText.text = text
    }

    fun setSummary(text: String) {
        summary.text = text
    }

    fun showLines(list: List<LineData>) {
        for (i in rows.indices) {
            if (i < list.size) {
                rows[i].bind(list[i])
                rows[i].visibility = View.VISIBLE
            } else rows[i].visibility = View.GONE
        }
    }

    fun clearLines() = showLines(emptyList())

    private fun row(vararg bs: Button): LinearLayout {
        val r = LinearLayout(context)
        r.orientation = HORIZONTAL
        for (b in bs) {
            val lp = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            lp.setMargins(dp(2f), dp(3f), dp(2f), dp(0f))
            r.addView(b, lp)
        }
        return r
    }

    private fun btn(label: String, click: () -> Unit): Button {
        val b = Button(context)
        b.text = label
        b.textSize = 11f
        b.isAllCaps = false
        b.typeface = Typeface.DEFAULT_BOLD
        b.setTextColor(Ui.TEXT)
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = 0
        b.minimumHeight = 0
        b.setPadding(dp(6f), dp(8f), dp(6f), dp(8f))
        b.background = Ui.rounded(context, Ui.BTN, 10f)
        b.setOnClickListener { click() }
        return b
    }

    fun setButtonColor(b: Button, color: Int) {
        b.background = Ui.rounded(context, color, 10f)
    }
}
