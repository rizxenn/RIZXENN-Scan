package com.rizxenn.chessscan.core

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * Pembungkus engine UCI (Stockfish lokal) lewat proses. Satu pencarian aktif pada satu waktu;
 * permintaan baru otomatis menghentikan pencarian lama. MultiPV 3 + WDL.
 */
class UciEngine(
    private val path: String,
    private val threads: Int = 2,
    private val hashMb: Int = 32,
    private val multipv: Int = 3
) {
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private val lock = Any()

    private class Request(val fen: String, val moveTimeMs: Int, val listener: (Analysis) -> Unit) {
        val lines = HashMap<Int, PvLine>()
        var depth = 0
        var lastEmit = 0L
    }

    private var searching = false
    private var pending: Request? = null
    private var current: Request? = null

    @Volatile var name: String? = null
        private set
    @Volatile private var ready = false
    @Volatile var error: String? = null
        private set

    fun start(): Boolean {
        return try {
            val p = ProcessBuilder(path).redirectErrorStream(true).start()
            process = p
            writer = BufferedWriter(OutputStreamWriter(p.outputStream))
            val reader = BufferedReader(InputStreamReader(p.inputStream))
            val t = Thread({ readLoop(reader) }, "uci-reader")
            t.isDaemon = true
            t.start()
            send("uci")
            send("setoption name Threads value $threads")
            send("setoption name Hash value $hashMb")
            send("setoption name MultiPV value $multipv")
            send("setoption name UCI_ShowWDL value true")
            send("isready")
            true
        } catch (e: Exception) {
            error = e.message ?: e.toString()
            false
        }
    }

    private fun send(cmd: String) {
        synchronized(lock) {
            try {
                writer?.write(cmd)
                writer?.write("\n")
                writer?.flush()
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    /** Mulai analisis [fen]. Hasil dikirim ke [listener] (dari thread pembaca engine), dibatasi ~12x per detik. */
    fun analyse(fen: String, moveTimeMs: Int, listener: (Analysis) -> Unit) {
        val req = Request(fen, moveTimeMs, listener)
        synchronized(lock) {
            if (searching) {
                pending = req
                send("stop")
            } else {
                begin(req)
            }
        }
    }

    /** Hentikan pencarian dan buang permintaan yang menunggu. */
    fun cancel() {
        synchronized(lock) {
            pending = null
            current = null
            if (searching) send("stop")
        }
    }

    private fun begin(req: Request) {
        synchronized(lock) {
            current = req
            searching = true
            send("position fen ${req.fen}")
            send("go movetime ${req.moveTimeMs}")
        }
    }

    private fun readLoop(reader: BufferedReader) {
        try {
            while (true) {
                val line = reader.readLine() ?: break
                handleLine(line.trim())
            }
        } catch (e: Exception) {
            error = e.message
        }
        ready = false
        if (error == null) error = "engine berhenti"
    }

    private fun snapshot(req: Request, final: Boolean): Analysis {
        val sorted = req.lines.values.sortedBy { it.rank }
        return Analysis(sorted, req.depth, final, "Lokal")
    }

    private fun handleLine(line: String) {
        if (line == "readyok") { ready = true; return }
        if (line.startsWith("id name ")) { name = line.removePrefix("id name ").trim(); return }
        if (line.startsWith("info ")) {
            val pl = parseInfo(line) ?: return
            var out: Analysis? = null
            var cb: ((Analysis) -> Unit)? = null
            synchronized(lock) {
                val req = current
                if (pending != null || req == null) return
                req.lines[pl.rank] = pl
                if (pl.depth > req.depth) req.depth = pl.depth
                val now = System.currentTimeMillis()
                if (now - req.lastEmit >= 80) {
                    req.lastEmit = now
                    out = snapshot(req, false)
                    cb = req.listener
                }
            }
            val o = out
            if (o != null) cb?.invoke(o)
            return
        }
        if (line.startsWith("bestmove")) {
            val best = line.split(' ').getOrNull(1)
            var toRun: Request? = null
            var finalReq: Request? = null
            synchronized(lock) {
                searching = false
                val next = pending
                if (next != null) {
                    pending = null
                    toRun = next
                } else {
                    finalReq = current
                }
                toRun?.let { begin(it) }
            }
            val fr = finalReq
            if (fr != null && best != null && best != "(none)" && best != "0000") {
                if (fr.lines.isEmpty()) fr.lines[1] = PvLine(1, best, null, null, null, fr.depth, listOf(best))
                fr.listener(snapshot(fr, true))
            }
        }
    }

    fun shutdown() {
        try {
            send("quit")
            process?.destroy()
        } catch (_: Exception) {
        }
        process = null
    }

    companion object {
        /** Urai satu baris "info ... multipv k score ... wdl w d l ... pv ..."; null kalau bukan baris jalur utuh. */
        fun parseInfo(line: String): PvLine? {
            val tok = line.split(' ').filter { it.isNotEmpty() }
            var depth = 0
            var rank = 1
            var cp: Int? = null
            var mate: Int? = null
            var wdl: IntArray? = null
            var pv: List<String> = emptyList()
            var i = 1
            var hasScore = false
            while (i < tok.size) {
                when (tok[i]) {
                    "depth" -> { depth = tok.getOrNull(i + 1)?.toIntOrNull() ?: depth; i += 2 }
                    "multipv" -> { rank = tok.getOrNull(i + 1)?.toIntOrNull() ?: rank; i += 2 }
                    "score" -> {
                        val kind = tok.getOrNull(i + 1)
                        val v = tok.getOrNull(i + 2)?.toIntOrNull()
                        if (kind == "cp" && v != null) { cp = v; hasScore = true }
                        if (kind == "mate" && v != null) { mate = v; hasScore = true }
                        i += 3
                    }
                    "lowerbound", "upperbound" -> return null
                    "wdl" -> {
                        val w = tok.getOrNull(i + 1)?.toIntOrNull()
                        val d = tok.getOrNull(i + 2)?.toIntOrNull()
                        val l = tok.getOrNull(i + 3)?.toIntOrNull()
                        if (w != null && d != null && l != null) wdl = intArrayOf(w, d, l)
                        i += 4
                    }
                    "pv" -> { pv = tok.subList(i + 1, tok.size); i = tok.size }
                    else -> i++
                }
            }
            if (!hasScore || pv.isEmpty()) return null
            return PvLine(rank, pv[0], cp, mate, wdl, depth, pv.take(8))
        }
    }
}
