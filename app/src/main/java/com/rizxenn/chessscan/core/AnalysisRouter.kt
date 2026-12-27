package com.rizxenn.chessscan.core

import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Satu sumber analisis (Railway atau lokal). start() tidak boleh memblokir. */
interface Backend {
    val label: String
    fun start(fen: String, movetime: Int, multipv: Int, onUpdate: (Analysis) -> Unit, onFail: (String) -> Unit)
    fun cancel()
}

/**
 * Membalapkan Railway dengan Stockfish lokal supaya tidak pernah menunggu lama:
 * kalau Railway belum menjawab dalam [raceDelayMs] (atau gagal), mesin lokal ikut jalan.
 * Yang ditampilkan selalu hasil dengan kedalaman terbesar.
 */
class AnalysisRouter(
    private val remote: Backend?,
    private val local: Backend?,
    private val sched: ScheduledExecutorService,
    private val raceDelayMs: Long = 900
) {
    @Volatile var onResult: (Analysis) -> Unit = {}
    @Volatile var onNotice: (String) -> Unit = {}

    private var gen = 0
    private var shownDepth = 0
    private var shownSource: String? = null
    private var localStarted = false
    private var race: ScheduledFuture<*>? = null

    fun analyse(fen: String, movetime: Int, multipv: Int) {
        val g: Int
        synchronized(this) {
            cancelLocked()
            gen++
            g = gen
            shownDepth = 0
            shownSource = null
            localStarted = false
        }
        if (remote == null) {
            startLocal(g, fen, movetime, multipv)
            return
        }
        remote.start(fen, movetime, multipv, { a -> deliver(g, a) }, { why ->
            if (isCurrent(g)) {
                onNotice("${remote.label}: $why")
                startLocal(g, fen, movetime, multipv)
            }
        })
        if (local != null) {
            synchronized(this) {
                if (gen == g) {
                    race = sched.schedule({ if (isCurrent(g) && shownSource == null) startLocal(g, fen, movetime, multipv) },
                        raceDelayMs, TimeUnit.MILLISECONDS)
                }
            }
        }
    }

    fun cancel() {
        synchronized(this) {
            cancelLocked()
            gen++
        }
    }

    private fun cancelLocked() {
        race?.cancel(false)
        race = null
        remote?.cancel()
        local?.cancel()
    }

    @Synchronized private fun isCurrent(g: Int) = g == gen

    private fun startLocal(g: Int, fen: String, movetime: Int, multipv: Int) {
        val l = local ?: return
        synchronized(this) {
            if (gen != g || localStarted) return
            localStarted = true
        }
        l.start(fen, movetime, multipv, { a -> deliver(g, a) }, { why -> if (isCurrent(g)) onNotice("${l.label}: $why") })
    }

    private fun deliver(g: Int, a: Analysis) {
        synchronized(this) {
            if (gen != g || a.lines.isEmpty()) return
            val src = a.source
            // sumber lain hanya boleh mengganti kalau lebih dalam; sumber yang sama selalu boleh memperbarui
            if (src != shownSource && shownSource != null && a.depth < shownDepth) return
            shownSource = src
            shownDepth = a.depth
            if (src == remote?.label && localStarted) local?.cancel() // Railway sudah jalan: hemat baterai
        }
        onResult(a)
    }
}
