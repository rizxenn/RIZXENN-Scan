package com.rizxenn.chessscan.core

import java.net.HttpURLConnection
import java.net.URL

/**
 * Klien server Stockfish (Railway). Membaca aliran NDJSON dari POST /analyse, sehingga panah muncul bertahap.
 * Kompatibel dengan server lama (satu JSON utuh, satu jalur).
 */
class RemoteEngine(var baseUrl: String, var apiKey: String) {
    class Handle {
        @Volatile var cancelled = false
        @Volatile var conn: HttpURLConnection? = null
        fun cancel() {
            cancelled = true
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    fun analyse(
        fen: String, movetime: Int, multipv: Int,
        onUpdate: (Analysis) -> Unit, onFail: (String) -> Unit
    ): Handle {
        val h = Handle()
        val t = Thread({ run(h, fen, movetime, multipv, onUpdate, onFail) }, "remote-engine")
        t.isDaemon = true
        t.start()
        return h
    }

    private fun run(h: Handle, fen: String, movetime: Int, multipv: Int, onUpdate: (Analysis) -> Unit, onFail: (String) -> Unit) {
        var got = false
        try {
            val conn = URL(baseUrl.trimEnd('/') + "/analyse").openConnection() as HttpURLConnection
            h.conn = conn
            if (h.cancelled) { conn.disconnect(); return }
            conn.requestMethod = "POST"
            conn.connectTimeout = 3000
            conn.readTimeout = movetime + 8000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            if (apiKey.isNotBlank()) conn.setRequestProperty("X-API-Key", apiKey.trim())
            val body = "{\"fen\":${Json.quote(fen)},\"movetime\":$movetime,\"multipv\":$multipv,\"stream\":true}"
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            if (code != 200) {
                if (!h.cancelled) onFail(if (code == 401) "Kunci API salah (401)" else "Server membalas $code")
                return
            }
            conn.inputStream.bufferedReader().use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    if (h.cancelled) return
                    if (line.isBlank()) continue
                    val a = parseSnapshot(line) ?: continue
                    got = true
                    onUpdate(a)
                    if (a.final) return
                }
            }
            if (!got && !h.cancelled) onFail("Jawaban server kosong")
        } catch (e: Exception) {
            if (!h.cancelled) onFail(e.message ?: e.javaClass.simpleName)
        }
    }

    companion object {
        private fun num(v: Any?): Int? = (v as? Double)?.toInt()

        /** Urai satu baris JSON server (format baru dengan "lines", atau format lama). */
        fun parseSnapshot(text: String): Analysis? {
            val m = try { Json.parse(text) as? Map<*, *> } catch (e: Exception) { null } ?: return null
            if (m["error"] != null) return null
            val depth = num(m["depth"]) ?: 0
            val final = (m["final"] as? Boolean) ?: (m["lines"] == null)
            val out = ArrayList<PvLine>()
            val arr = m["lines"] as? List<*>
            if (arr != null) {
                for (e in arr) {
                    val l = e as? Map<*, *> ?: continue
                    val mv = l["move"] as? String ?: continue
                    val wdl = (l["wdl"] as? List<*>)?.mapNotNull { num(it) }
                    out.add(PvLine(num(l["rank"]) ?: (out.size + 1), mv, num(l["cp"]), num(l["mate"]),
                        if (wdl != null && wdl.size == 3) wdl.toIntArray() else null,
                        num(l["depth"]) ?: depth, (l["pv"] as? List<*>)?.map { it.toString() } ?: listOf(mv)))
                }
            }
            if (out.isEmpty()) {
                val best = m["bestmove"] as? String ?: return null
                if (best.length < 4) return null
                val wdl = (m["wdl"] as? List<*>)?.mapNotNull { num(it) }
                out.add(PvLine(1, best, num(m["cp"]), num(m["mate"]),
                    if (wdl != null && wdl.size == 3) wdl.toIntArray() else null, depth,
                    (m["pv"] as? List<*>)?.map { it.toString() } ?: listOf(best)))
            }
            out.sortBy { it.rank }
            return Analysis(out, depth, final, "Railway")
        }
    }
}
