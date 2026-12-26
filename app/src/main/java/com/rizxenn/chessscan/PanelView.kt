package com.rizxenn.chessscan

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Panel kontrol kecil yang mengambang. Semua aksi dikirim lewat lambda. */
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

    val status = TextView(context)
    private val rows = LinearLayout(context)
    private val d = resources.displayMetrics.density

    val btnAtur = btn("ATUR") { onAtur() }
    val btnOn = btn("ON") { onToggle() }
    val btnCal = btn("KALIBRASI") { onCalibrate() }
    val btnClose = btn("TUTUP") { onClose() }
    val btnFlip = btn("BALIK") { onFlip() }
    val btnArrow = btn("PANAH: ON") { onArrow() }
    val btnOpp = btn("LAWAN: TDK") { onOpponent() }
    val btnStrength = btn("KUAT: 2s") { onStrength() }
    val btnProfile = btn("PROFIL 1") { onProfile() }

    init {
        orientation = VERTICAL
        val bg = GradientDrawable()
        bg.setColor(Color.argb(235, 18, 24, 32))
        bg.cornerRadius = 12f * d
        background = bg
        setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())

        status.setTextColor(Color.WHITE)
        status.textSize = 14f
        status.text = "RIZXENN Scan siap"
        status.setPadding(0, 0, 0, (4 * d).toInt())
        status.minWidth = (260 * d).toInt()
        addView(status)

        rows.orientation = VERTICAL
        addView(rows)
        rows.addView(row(btnAtur, btnOn, btnCal, btnClose))
        rows.addView(row(btnFlip, btnArrow, btnOpp))
        rows.addView(row(btnStrength, btnProfile))
    }

    fun toggleCollapsed() {
        rows.visibility = if (rows.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun row(vararg bs: Button): LinearLayout {
        val r = LinearLayout(context)
        r.orientation = HORIZONTAL
        for (b in bs) {
            val lp = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            lp.setMargins((2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
            r.addView(b, lp)
        }
        return r
    }

    private fun btn(label: String, click: () -> Unit): Button {
        val b = Button(context)
        b.text = label
        b.textSize = 11f
        b.isAllCaps = false
        b.setTextColor(Color.WHITE)
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = 0
        b.minimumHeight = 0
        b.setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
        val g = GradientDrawable()
        g.setColor(Color.rgb(45, 62, 84))
        g.cornerRadius = 8f * d
        b.background = g
        b.setOnClickListener { click() }
        return b
    }

    fun setButtonColor(b: Button, color: Int) {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = 8f * d
        b.background = g
    }
}
