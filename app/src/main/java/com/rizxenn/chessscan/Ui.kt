package com.rizxenn.chessscan

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable

/** Palet dan helper gaya yang dipakai panel dan halaman utama. */
object Ui {
    val BG = Color.rgb(11, 18, 32)
    val CARD = Color.rgb(17, 26, 43)
    val STROKE = Color.rgb(30, 41, 59)
    val TEXT = Color.rgb(226, 232, 240)
    val MUTED = Color.rgb(148, 163, 184)
    val ACCENT = Color.rgb(56, 189, 248)
    val GREEN = Color.rgb(34, 197, 94)
    val BLUE = Color.rgb(59, 130, 246)
    val AMBER = Color.rgb(245, 158, 11)
    val RED = Color.rgb(239, 68, 68)
    val BTN = Color.rgb(30, 41, 59)

    /** Warna panah/baris menurut peringkat (0 = terbaik). */
    fun rankColor(i: Int): Int = when (i) { 0 -> GREEN; 1 -> BLUE; else -> AMBER }

    fun dp(c: Context, v: Float): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()

    fun rounded(c: Context, fill: Int, radiusDp: Float, strokeColor: Int? = null): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(fill)
        g.cornerRadius = radiusDp * c.resources.displayMetrics.density
        if (strokeColor != null) g.setStroke(dp(c, 1f), strokeColor)
        return g
    }
}
