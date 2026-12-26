package com.rizxenn.chessscan.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pengenal papan catur dari piksel layar. Murni Kotlin (tanpa API Android) supaya bisa diuji di JVM.
 *
 * Alur: crop papan -> perkecil ke 256x256 (8x8 kotak @32px) -> untuk tiap kotak:
 *   1. warna latar = median 4 sudut kotak
 *   2. siluet bidak = piksel yang beda dari latar (lubang diisi)
 *   3. bentuk bidak dicocokkan dengan template hasil kalibrasi di posisi awal
 *   4. warna bidak dari luminansi bagian dalam siluet
 */
class SquareInfo(val occupied: Boolean, val sil: IntArray, val lum: Float, val area: Int, val blob: Boolean = false)

class Profile(val templates: Map<Char, List<IntArray>>, val lumThreshold: Float) {
    fun serialize(): String {
        val sb = StringBuilder()
        sb.append(lumThreshold).append('\n')
        for ((t, list) in templates) {
            for (m in list) {
                sb.append(t).append(':')
                for (v in m) sb.append(String.format("%08x", v))
                sb.append('\n')
            }
        }
        return sb.toString()
    }

    companion object {
        fun parse(text: String?): Profile? {
            if (text.isNullOrBlank()) return null
            return try {
                val lines = text.split('\n').filter { it.isNotBlank() }
                val thr = lines[0].trim().toFloat()
                val map = LinkedHashMap<Char, MutableList<IntArray>>()
                for (i in 1 until lines.size) {
                    val line = lines[i]
                    val t = line[0]
                    val hex = line.substring(2)
                    if (hex.length != Recognizer.S * 8) return null
                    val m = IntArray(Recognizer.S) { k -> java.lang.Long.parseLong(hex.substring(k * 8, k * 8 + 8), 16).toInt() }
                    map.getOrPut(t) { ArrayList() }.add(m)
                }
                if (map.keys.size != 6) null else Profile(map, thr)
            } catch (e: Exception) {
                null
            }
        }
    }
}

class Calibration(val profile: Profile, val flipped: Boolean)
class CalResult(val calibration: Calibration?, val error: String?)

/** Hasil baca satu papan dalam koordinat layar (indeks = baris*8 + kolom, baris 0 = paling atas). */
class ReadResult(val cells: CharArray, val unknown: Int, val occupied: Int)

object Recognizer {
    const val N = 256
    const val S = 32

    private const val T_DIST = 60
    private const val INSET = 2
    private const val A_MAX = 520
    private const val G_EDGE = 110
    private const val MIN_AREA = 110
    private const val MIN_SIDE = 12
    private const val MIN_IOU = 0.58f
    private const val MIN_MARGIN = 0.04f

    private val BACK = charArrayOf('R', 'N', 'B', 'Q', 'K', 'B', 'N', 'R')
    private val BACK_FLIP = charArrayOf('R', 'N', 'B', 'K', 'Q', 'B', 'N', 'R')

    // ---------------------------------------------------------------- resampling

    /** Rata-rata piksel kotak [x0,x1) x [y0,y1) dari sumber, dikembalikan sebagai ARGB. */
    private fun areaAverage(src: IntArray, sw: Int, sh: Int, x0: Int, x1: Int, y0: Int, y1: Int): Int {
        var r = 0
        var g = 0
        var b = 0
        var n = 0
        for (y in y0 until y1) {
            val row = y * sw
            for (x in x0 until x1) {
                val p = src[row + x]
                r += (p shr 16) and 255
                g += (p shr 8) and 255
                b += p and 255
                n++
            }
        }
        if (n == 0) return 0xFF000000.toInt()
        return (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
    }

    private fun samplePixel(src: IntArray, sw: Int, sh: Int, l: Float, t: Float, r: Float, b: Float, ox: Int, oy: Int): Int {
        val fx = (r - l) / N
        val fy = (b - t) / N
        var x0 = floor(l + ox * fx).toInt()
        var x1 = floor(l + (ox + 1) * fx).toInt()
        var y0 = floor(t + oy * fy).toInt()
        var y1 = floor(t + (oy + 1) * fy).toInt()
        if (x1 <= x0) x1 = x0 + 1
        if (y1 <= y0) y1 = y0 + 1
        x0 = x0.coerceIn(0, sw - 1)
        y0 = y0.coerceIn(0, sh - 1)
        x1 = x1.coerceIn(x0 + 1, sw)
        y1 = y1.coerceIn(y0 + 1, sh)
        return areaAverage(src, sw, sh, x0, x1, y0, y1)
    }

    /** Perkecil/perbesar area [l,t,r,b] dari sumber menjadi N x N piksel. */
    fun resample(src: IntArray, sw: Int, sh: Int, l: Float, t: Float, r: Float, b: Float): IntArray {
        val out = IntArray(N * N)
        for (oy in 0 until N) for (ox in 0 until N) out[oy * N + ox] = samplePixel(src, sw, sh, l, t, r, b, ox, oy)
        return out
    }

    // ---------------------------------------------------------------- penyelarasan kotak

    private val CORNER_OFFS = intArrayOf(1, S - 4)

    /** Makin kecil makin rata sudut-sudut tiap kotak = makin pas dengan kisi papan. */
    fun spreadScore(src: IntArray, sw: Int, sh: Int, box: FloatArray): Float {
        var total = 0f
        val mr = FloatArray(4)
        val mg = FloatArray(4)
        val mb = FloatArray(4)
        for (row in 0 until 8) for (col in 0 until 8) {
            var k = 0
            for (cy in CORNER_OFFS) for (cx in CORNER_OFFS) {
                var sr = 0f
                var sg = 0f
                var sb = 0f
                for (dy in 0 until 3) for (dx in 0 until 3) {
                    val p = samplePixel(src, sw, sh, box[0], box[1], box[2], box[3], col * S + cx + dx, row * S + cy + dy)
                    sr += ((p shr 16) and 255)
                    sg += ((p shr 8) and 255)
                    sb += (p and 255)
                }
                mr[k] = sr / 9f
                mg[k] = sg / 9f
                mb[k] = sb / 9f
                k++
            }
            val spread = (mr.max() - mr.min()) + (mg.max() - mg.min()) + (mb.max() - mb.min())
            total += min(spread, 150f)
        }
        return total
    }

    /** Geser tepi kotak (l,t,r,b) supaya pas dengan kisi papan. d0 = jangkauan awal dalam piksel sumber. */
    fun refineBox(src: IntArray, sw: Int, sh: Int, start: FloatArray, d0: Float, rounds: Int): FloatArray {
        var box = start.copyOf()
        var d = d0
        var best = spreadScore(src, sw, sh, box)
        for (round in 0 until rounds) {
            for (e in 0 until 4) {
                for (k in -4..4) {
                    if (k == 0) continue
                    val nb = box.copyOf()
                    nb[e] += k * d / 4f
                    if (nb[2] - nb[0] < 50f || nb[3] - nb[1] < 50f) continue
                    if (nb[0] < 0f || nb[1] < 0f || nb[2] > sw || nb[3] > sh) continue
                    val sc = spreadScore(src, sw, sh, nb)
                    if (sc < best) {
                        best = sc
                        box = nb
                    }
                }
            }
            d /= 2f
        }
        return box
    }

    // ---------------------------------------------------------------- pencocokan kisi (kasar)

    private fun lumAt(src: IntArray, sw: Int, x: Int, y: Int): Int {
        val p = src[y * sw + x]
        return (((p shr 16) and 255) * 77 + ((p shr 8) and 255) * 150 + (p and 255) * 29) shr 8
    }

    private fun interp(e: FloatArray, pos: Float): Float {
        val i = floor(pos).toInt()
        if (i < 0 || i >= e.size - 1) return 0f
        val f = pos - i
        return e[i] * (1f - f) + e[i + 1] * f
    }

    /** Cari awal (o) dan jarak (p) 9 garis kisi yang paling cocok dengan profil tepi [e]. */
    private fun fitLines(e: FloatArray, start: Float, extent: Float): FloatArray {
        val p0 = extent / 8f
        var bestScore = -1f
        var bestO = start
        var bestP = p0
        var si = -24
        while (si <= 24) {
            val p = p0 * (1f + si * 0.005f)
            var o = start - 0.09f * extent
            val oEnd = start + 0.09f * extent
            while (o <= oEnd) {
                var sc = 0f
                for (k in 1..7) sc += interp(e, o + k * p)
                sc += 0.5f * (interp(e, o) + interp(e, o + 8 * p))
                if (sc > bestScore) {
                    bestScore = sc
                    bestO = o
                    bestP = p
                }
                o += 0.5f
            }
            si++
        }
        return floatArrayOf(bestO, bestP)
    }

    /**
     * Penyelarasan kasar: cocokkan 9 garis kisi (batas antar-kotak) pada profil tepi horizontal & vertikal.
     * Menangkap salah-pas sampai sekitar 6% lebar papan; lanjutkan dengan [refineBox] untuk ketelitian halus.
     */
    fun gridFit(src: IntArray, sw: Int, sh: Int, rough: FloatArray): FloatArray {
        val w = rough[2] - rough[0]
        val h = rough[3] - rough[1]
        val mx = (0.14f * w).toInt() + 3
        val my = (0.14f * h).toInt() + 3
        val xa = max(1, floor(rough[0]).toInt() - mx)
        val xb = min(sw - 2, floor(rough[2]).toInt() + mx)
        val ya = max(1, floor(rough[1]).toInt() - my)
        val yb = min(sh - 2, floor(rough[3]).toInt() + my)
        if (xb - xa < 60 || yb - ya < 60) return rough
        val ex = FloatArray(sw)
        val ey = FloatArray(sh)
        val rowA = max(ya, (rough[1] + 0.1f * h).toInt())
        val rowB = min(yb, (rough[3] - 0.1f * h).toInt())
        val colA = max(xa, (rough[0] + 0.1f * w).toInt())
        val colB = min(xb, (rough[2] - 0.1f * w).toInt())
        for (y in ya..yb) for (x in xa..xb) {
            val d = lumAt(src, sw, x + 1, y) - lumAt(src, sw, x - 1, y)
            if (y in rowA..rowB) ex[x] += abs(d).toFloat()
            val dy = lumAt(src, sw, x, y + 1) - lumAt(src, sw, x, y - 1)
            if (x in colA..colB) ey[y] += abs(dy).toFloat()
        }
        fun smooth(e: FloatArray): FloatArray {
            val o = FloatArray(e.size)
            for (i in 1 until e.size - 1) o[i] = (e[i - 1] + 2f * e[i] + e[i + 1]) / 4f
            return o
        }
        val fx = fitLines(smooth(ex), rough[0], w)
        val fy = fitLines(smooth(ey), rough[1], h)
        val size = (fx[1] + fy[1]) / 2f * 8f
        return floatArrayOf(fx[0], fy[0], fx[0] + size, fy[0] + size)
    }

    // ---------------------------------------------------------------- analisis satu kotak

    private fun medianOf(v: IntArray): Int {
        v.sort()
        return (v[v.size / 2 - 1] + v[v.size / 2]) / 2
    }

    private fun cornerMedian(ch: IntArray): Int {
        val vals = IntArray(64)
        var k = 0
        val starts = intArrayOf(1, S - 5)
        for (y0 in starts) for (x0 in starts) {
            for (dy in 0 until 4) for (dx in 0 until 4) vals[k++] = ch[(y0 + dy) * S + x0 + dx]
        }
        return medianOf(vals)
    }

    /** Tandai sel yang TIDAK terjangkau dari tepi tanpa melewati sel terblokir (yaitu bagian dalam/lubang). */
    private fun enclosed(blocked: BooleanArray): BooleanArray {
        val reach = BooleanArray(S * S)
        val stack = IntArray(S * S)
        var sp = 0
        fun push(y: Int, x: Int) {
            val i = y * S + x
            if (!blocked[i] && !reach[i]) {
                reach[i] = true
                stack[sp++] = i
            }
        }
        for (i in 0 until S) {
            push(0, i); push(S - 1, i); push(i, 0); push(i, S - 1)
        }
        while (sp > 0) {
            val i = stack[--sp]
            val y = i / S
            val x = i % S
            if (y > 0) push(y - 1, x)
            if (y < S - 1) push(y + 1, x)
            if (x > 0) push(y, x - 1)
            if (x < S - 1) push(y, x + 1)
        }
        return BooleanArray(S * S) { !reach[it] }
    }

    private fun clearBorder(m: BooleanArray, k: Int) {
        for (y in 0 until S) for (x in 0 until S) {
            if (y < k || y >= S - k || x < k || x >= S - k) m[y * S + x] = false
        }
    }

    private fun edgeSilhouette(r: IntArray, g: IntArray, b: IntArray): BooleanArray {
        val e = BooleanArray(S * S)
        for (y in 0 until S) for (x in 0 until S) {
            val i = y * S + x
            var gx = 0
            var gy = 0
            if (x < S - 1) gx = abs(r[i + 1] - r[i]) + abs(g[i + 1] - g[i]) + abs(b[i + 1] - b[i])
            if (y < S - 1) gy = abs(r[i + S] - r[i]) + abs(g[i + S] - g[i]) + abs(b[i + S] - b[i])
            e[i] = gx + gy > G_EDGE
        }
        clearBorder(e, INSET + 2)
        val d = e.copyOf()
        for (y in 0 until S) for (x in 0 until S) {
            if (!e[y * S + x]) continue
            if (y > 0) d[(y - 1) * S + x] = true
            if (y < S - 1) d[(y + 1) * S + x] = true
            if (x > 0) d[y * S + x - 1] = true
            if (x < S - 1) d[y * S + x + 1] = true
        }
        return enclosed(d)
    }

    private fun erode(m: BooleanArray, times: Int): BooleanArray {
        var cur = m
        repeat(times) {
            val out = BooleanArray(S * S)
            for (y in 1 until S - 1) for (x in 1 until S - 1) {
                val i = y * S + x
                out[i] = cur[i] && cur[i - 1] && cur[i + 1] && cur[i - S] && cur[i + S]
            }
            cur = out
        }
        return cur
    }

    private fun count(m: BooleanArray): Int {
        var n = 0
        for (v in m) if (v) n++
        return n
    }

    private fun bodyLum(r: IntArray, g: IntArray, b: IntArray, sil: BooleanArray): Float {
        var m = erode(sil, 2)
        if (count(m) < 8) m = erode(sil, 1)
        if (count(m) < 8) m = sil
        val vals = ArrayList<Float>()
        for (i in 0 until S * S) if (m[i]) vals.add(0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i])
        if (vals.isEmpty()) return 0f
        vals.sort()
        val n = vals.size
        return if (n % 2 == 1) vals[n / 2] else (vals[n / 2 - 1] + vals[n / 2]) / 2f
    }

    private fun pack(m: BooleanArray): IntArray {
        val rows = IntArray(S)
        for (y in 0 until S) {
            var v = 0
            for (x in 0 until S) if (m[y * S + x]) v = v or (1 shl x)
            rows[y] = v
        }
        return rows
    }

    private fun analyzeSquare(px: IntArray, ox: Int, oy: Int): SquareInfo {
        val r = IntArray(S * S)
        val g = IntArray(S * S)
        val b = IntArray(S * S)
        for (y in 0 until S) for (x in 0 until S) {
            val p = px[(oy + y) * N + ox + x]
            val i = y * S + x
            r[i] = (p shr 16) and 255
            g[i] = (p shr 8) and 255
            b[i] = p and 255
        }
        val br = cornerMedian(r)
        val bg = cornerMedian(g)
        val bb = cornerMedian(b)
        val m = BooleanArray(S * S)
        for (i in 0 until S * S) m[i] = abs(r[i] - br) + abs(g[i] - bg) + abs(b[i] - bb) > T_DIST
        clearBorder(m, INSET)
        var sil = enclosed(m)
        var area = count(sil)
        if (area > A_MAX) { // cahaya skak / sorotan besar: pakai area yang dikurung garis tepi bidak
            sil = edgeSilhouette(r, g, b)
            area = count(sil)
        }
        val blob = area > A_MAX // masih berupa piringan besar (lingkaran/sorotan aplikasi): bentuk bidak tak bisa dipercaya
        if (area == 0) return SquareInfo(false, IntArray(S), 0f, 0)
        var minX = S
        var maxX = -1
        var minY = S
        var maxY = -1
        for (y in 0 until S) for (x in 0 until S) if (sil[y * S + x]) {
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        val occ = area >= MIN_AREA && (maxX - minX + 1) >= MIN_SIDE && (maxY - minY + 1) >= MIN_SIDE
        val lum = if (occ) bodyLum(r, g, b, sil) else 0f
        return SquareInfo(occ, pack(sil), lum, area, blob)
    }

    fun readSquares(px: IntArray): Array<SquareInfo> =
        Array(64) { analyzeSquare(px, (it % 8) * S, (it / 8) * S) }

    // ---------------------------------------------------------------- pencocokan template

    private fun shiftBits(v: Int, dx: Int): Int = if (dx >= 0) v shl dx else v ushr (-dx)

    fun iouShift(a: IntArray, b: IntArray): Float {
        var best = 0f
        for (dy in -2..2) for (dx in -2..2) {
            var inter = 0
            var uni = 0
            for (y in 0 until S) {
                val sy = y - dy
                val ar = if (sy in 0 until S) shiftBits(a[sy], dx) else 0
                val br = b[y]
                inter += Integer.bitCount(ar and br)
                uni += Integer.bitCount(ar or br)
            }
            if (uni > 0) best = max(best, inter.toFloat() / uni)
        }
        return best
    }

    /** Tipe terbaik, atau '?' kalau skor rendah atau terlalu mirip dengan tipe lain. */
    private fun classify(profile: Profile, sil: IntArray): Pair<Char, Float> {
        var best = 0f
        var bt = '?'
        var second = 0f
        for ((t, list) in profile.templates) {
            var tb = 0f
            for (tm in list) {
                val v = iouShift(sil, tm)
                if (v > tb) tb = v
            }
            if (tb > best) {
                second = best
                best = tb
                bt = t
            } else if (tb > second) {
                second = tb
            }
        }
        if (best - second < MIN_MARGIN) return Pair('?', 0f)
        return Pair(bt, best)
    }

    /** Baca papan memakai profil. Sel: ' ' kosong, huruf = bidak (besar = putih), 'x' = tidak dikenali. */
    fun read(profile: Profile, px: IntArray): ReadResult {
        val sqs = readSquares(px)
        val cells = CharArray(64) { ' ' }
        var unknown = 0
        var occ = 0
        for (i in 0 until 64) {
            val s = sqs[i]
            if (!s.occupied) continue
            occ++
            val (t, v) = if (s.blob) Pair('?', 0f) else classify(profile, s.sil)
            if (v < MIN_IOU) {
                cells[i] = 'x'
                unknown++
            } else {
                cells[i] = if (s.lum > profile.lumThreshold) t else t.lowercaseChar()
            }
        }
        return ReadResult(cells, unknown, occ)
    }

    // ---------------------------------------------------------------- kalibrasi

    /** Kalibrasi dari posisi awal (32 bidak). Mempelajari bentuk bidak & warna, dan arah papan. */
    fun calibrate(px: IntArray): CalResult {
        val sqs = readSquares(px)
        var occCount = 0
        for (i in 0 until 64) {
            val expected = (i / 8) in intArrayOf(0, 1, 6, 7)
            if (sqs[i].occupied) occCount++
            if (sqs[i].occupied != expected) {
                return CalResult(null, "Posisi awal tidak terbaca ($occCount bidak terdeteksi, harus 32). Pastikan kotak pas di papan dan papan di posisi awal.")
            }
        }
        var mt = 0f
        var mb = 0f
        for (i in 0 until 16) mt += sqs[i].lum / 16f
        for (i in 48 until 64) mb += sqs[i].lum / 16f
        if (abs(mt - mb) < 40f) return CalResult(null, "Warna bidak atas dan bawah sulit dibedakan.")
        val thr = (mt + mb) / 2f
        val bottomWhite = mb > mt
        for (i in 0 until 16) if ((sqs[i].lum > thr) == bottomWhite) return CalResult(null, "Warna bidak tidak konsisten. Coba pas-kan kotak lagi.")
        for (i in 48 until 64) if ((sqs[i].lum > thr) != bottomWhite) return CalResult(null, "Warna bidak tidak konsisten. Coba pas-kan kotak lagi.")
        val back = if (bottomWhite) BACK else BACK_FLIP
        val tm = LinkedHashMap<Char, MutableList<IntArray>>()
        for (t in "PNBRQK") tm[t] = ArrayList()
        for (c in 0 until 8) {
            for (r in intArrayOf(0, 7)) tm[back[c]]!!.add(sqs[r * 8 + c].sil)
            for (r in intArrayOf(1, 6)) tm['P']!!.add(sqs[r * 8 + c].sil)
        }
        return CalResult(Calibration(Profile(tm, thr), !bottomWhite), null)
    }
}
