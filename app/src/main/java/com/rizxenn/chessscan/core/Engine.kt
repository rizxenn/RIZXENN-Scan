package com.rizxenn.chessscan.core

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.BufferedWriter

/** Satu baris "info" dari engine, sudah diurai. [scoreCp] sudut pandang pihak yang jalan. */
class EngineInfo(
    val depth: Int,
    val scoreCp: Int?,
    val mate: Int?,
    val move: String?,
    val pv: List<String>,
    val final: Boolean
) {
    fun scoreText(): String {
        if (mate != null) return if (mate > 0) "M$mate" else "-M${-mate}"
        if (scoreCp != null) {
            val v = scoreCp / 100.0
            return String.format(java.util.Locale.US, "%+.2f", v)
        }
        return "?"
    }
}

/**
 * Pembungkus engine UCI (Stockfish) lewat proses. Satu pencarian aktif pada satu waktu;
 * permintaan baru otomatis menghentikan pencarian lama.
 */
class UciEngine(private val path: String, private val threads: Int = 2, private val hashMb: Int = 32) {
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private val lock = Any()

    private class Request(val fen: String, val moveTimeMs: Int, val listener: (EngineInfo) -> Unit)

    private var searching = false
    private var pending: Request? = null
    private var current: Request? = null
    private var bestDepth = 0
    private var lastInfo: EngineInfo? = null
    @Volatile private var ready = false
    @Volatile var name: String? = null
        private set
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
            send("setoption name MultiPV value 1")
            send("setoption name UCI_ShowWDL value true")
            send("setoption name Skill Level value 20")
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

    /** Mulai analisis posisi [fen]. Hasil dikirim ke [listener] (dipanggil dari thread pembaca engine). */
    fun analyse(fen: String, moveTimeMs: Int, listener: (EngineInfo) -> Unit) {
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
            bestDepth = 0
            lastInfo = null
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

    private fun handleLine(line: String) {
        if (line.startsWith("id name ")) { name = line.removePrefix("id name ").trim(); return }
        if (line == "readyok") { ready = true; return }
        if (line.startsWith("info ")) {
            val info = parseInfo(line) ?: return
            val req: Request?
            synchronized(lock) {
                req = current
                if (pending != null || req == null) return   // sudah usang
                lastInfo = info
            }
            req?.listener?.invoke(info)
            return
        }
        if (line.startsWith("bestmove")) {
            val parts = line.split(' ')
            val best = parts.getOrNull(1)
            var toRun: Request? = null
            var finalReq: Request? = null
            var finalInfo: EngineInfo? = null
            synchronized(lock) {
                searching = false
                val next = pending
                if (next != null) {
                    pending = null
                    toRun = next
                } else {
                    finalReq = current
                    val li = lastInfo
                    if (best != null && best != "(none)" && best != "0000") {
                        finalInfo = EngineInfo(li?.depth ?: 0, li?.scoreCp, li?.mate, best, li?.pv ?: listOf(best), true)
                    }
                }
                toRun?.let { begin(it) }
            }
            val fr = finalReq
            val fi = finalInfo
            if (fr != null && fi != null) fr.listener(fi)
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
        fun parseInfo(line: String): EngineInfo? {
            val tok = line.split(' ').filter { it.isNotEmpty() }
            var depth = 0
            var cp: Int? = null
            var mate: Int? = null
            var pv: List<String> = emptyList()
            var i = 1
            var hasScore = false
            while (i < tok.size) {
                when (tok[i]) {
                    "depth" -> { depth = tok.getOrNull(i + 1)?.toIntOrNull() ?: depth; i += 2 }
                    "score" -> {
                        val kind = tok.getOrNull(i + 1)
                        val v = tok.getOrNull(i + 2)?.toIntOrNull()
                        if (kind == "cp" && v != null) { cp = v; hasScore = true }
                        if (kind == "mate" && v != null) { mate = v; hasScore = true }
                        i += 3
                    }
                    "pv" -> { pv = tok.subList(i + 1, tok.size); i = tok.size }
                    else -> i++
                }
            }
            if (!hasScore || pv.isEmpty()) return null
            return EngineInfo(depth, cp, mate, pv[0], pv, false)
        }
    }
}
