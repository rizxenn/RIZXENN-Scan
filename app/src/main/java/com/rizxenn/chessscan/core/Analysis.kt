package com.rizxenn.chessscan.core

import java.util.Locale
import kotlin.math.pow

/** Satu jalur analisis (satu langkah kandidat) dari engine. [wdl] = menang/seri/kalah per mil dari sudut pandang pihak yang jalan. */
class PvLine(
    val rank: Int,
    val move: String,
    val cp: Int?,
    val mate: Int?,
    val wdl: IntArray?,
    val depth: Int,
    val pv: List<String>
) {
    /** Peluang (0..100) = menang + setengah seri. Kalau WDL tidak ada, diturunkan dari centipawn. */
    fun chance(): Float {
        if (mate != null) return if (mate > 0) 100f else 0f
        val w = wdl
        if (w != null) return (w[0] + w[1] / 2f) / 10f
        val c = cp ?: return 50f
        return (100.0 / (1.0 + 10.0.pow(-c / 400.0))).toFloat()
    }

    fun winPct(): Float = wdl?.let { it[0] / 10f } ?: if (mate != null) (if (mate > 0) 100f else 0f) else chance()
    fun drawPct(): Float = wdl?.let { it[1] / 10f } ?: 0f
    fun lossPct(): Float = wdl?.let { it[2] / 10f } ?: (100f - winPct())

    fun scoreText(): String {
        if (mate != null) return if (mate > 0) "M$mate" else "-M${-mate}"
        if (cp != null) return String.format(Locale.US, "%+.2f", cp / 100.0)
        return "?"
    }
}

/** Hasil analisis satu posisi: sampai 3 jalur terurut menurut peringkat. */
class Analysis(val lines: List<PvLine>, val depth: Int, val final: Boolean, val source: String) {
    val best: PvLine? get() = lines.firstOrNull()
}
