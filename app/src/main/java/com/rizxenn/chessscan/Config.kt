package com.rizxenn.chessscan

import android.content.Context

/** Pengaturan bersama antara MainActivity dan ScanService (disimpan di SharedPreferences, bukan di repo). */
object Config {
    const val DEFAULT_URL = "https://stockfish-railway-production-53746b8d.up.railway.app"
    const val MODE_BOTH = 0   // Railway + lokal (balapan)
    const val MODE_LOCAL = 1
    const val MODE_REMOTE = 2

    val TIME_MS = intArrayOf(800, 1500, 3000, 6000)
    val TIME_NAMES = arrayOf("Kilat", "Cepat", "Normal", "Dalam")

    private fun p(c: Context) = c.getSharedPreferences("scan", Context.MODE_PRIVATE)

    fun mode(c: Context) = p(c).getInt("engine_mode", MODE_BOTH).coerceIn(0, 2)
    fun url(c: Context): String = p(c).getString("url", DEFAULT_URL)?.trim().orEmpty().ifEmpty { DEFAULT_URL }
    fun apiKey(c: Context): String = p(c).getString("apikey", "") ?: ""
    fun timeIdx(c: Context) = p(c).getInt("mt_idx", 1).coerceIn(0, TIME_MS.size - 1)

    fun save(c: Context, mode: Int, url: String, key: String, timeIdx: Int) {
        p(c).edit().putInt("engine_mode", mode).putString("url", url.trim())
            .putString("apikey", key.trim()).putInt("mt_idx", timeIdx).apply()
    }
}
