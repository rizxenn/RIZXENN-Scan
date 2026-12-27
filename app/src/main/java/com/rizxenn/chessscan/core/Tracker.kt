package com.rizxenn.chessscan.core

import kotlin.math.abs

/** Posisi stabil yang siap dianalisis. [board] memakai koordinat kanonik: indeks 0 = a1, 7 = h1, 56 = a8. */
class Position(
    val fen: String,
    val stm: Char,          // 'w' atau 'b'
    val board: CharArray,
    val myColor: Char,      // warna yang ada di bawah layar
    val flipped: Boolean
) {
    /** Kotak kanonik (0..63) -> indeks sel layar (baris*8 + kolom). */
    fun toScreen(sq: Int): Int = Tracker.canonToScreen(sq, flipped)
}

sealed class Feed {
    object Unreadable : Feed()
    object Unstable : Feed()
    object NoChange : Feed()
    class Changed(val position: Position) : Feed()
}

/**
 * Melacak papan dari bacaan layar: menstabilkan bacaan, menentukan giliran dari selisih antar-posisi,
 * menjaga hak rokade / en passant, dan membangun FEN yang valid.
 */
class Tracker {
    var flipped = false
        private set
    private var orientationKnown = false

    private var stable: CharArray? = null
    private var pending: CharArray? = null
    private var pendingCount = 0

    private var stm = 'w'
    private val castle = BooleanArray(4) // K Q k q
    private var ep = -1
    private var last: Position? = null
    private var succ: List<GameState>? = null   // papan yang mungkin muncul dari [stable] dalam 1-2 langkah sah

    fun reset() {
        succ = null
        stable = null
        pending = null
        pendingCount = 0
        stm = 'w'
        castle.fill(false)
        ep = -1
        last = null
    }

    /** Dipakai setelah kalibrasi (arah papan sudah pasti). */
    fun setOrientation(flip: Boolean) {
        flipped = flip
        orientationKnown = true
        reset()
    }

    fun toggleOrientation() {
        flipped = !flipped
        orientationKnown = true
        reset()
    }

    fun current(): Position? = last

    /** Papan stabil terakhir dalam urutan sel layar (baris*8+kolom), atau null kalau belum ada. */
    fun stableScreen(): CharArray? {
        val st = stable ?: return null
        val out = CharArray(64)
        for (sq in 0 until 64) out[canonToScreen(sq, flipped)] = st[sq]
        return out
    }

    fun feed(screen: CharArray): Feed {
        if (screen.count { it == 'x' } > 4) return Feed.Unreadable
        if (!orientationKnown) {
            flipped = guessFlipped(screen)
            orientationKnown = true
        }
        var canon = toCanon(screen, flipped)
        val st = stable
        if (st != null) {
            val dA = diff(canon, st)
            if (dA > 6) {
                val alt = toCanon(screen, !flipped)
                val dB = diff(alt, st)
                if (dB < dA && dB <= 4) {
                    flipped = !flipped
                    canon = alt
                }
            }
        }
        if (canon.any { it == 'x' }) {
            // kotak tak dikenali (tertimpa titik langkah / panah / sorotan): anggap bidaknya sama seperti sebelumnya
            if (st == null) return Feed.Unreadable
            canon = canon.copyOf()
            for (sq in 0 until 64) if (canon[sq] == 'x') {
                if (st[sq] == ' ') return Feed.Unreadable
                canon[sq] = st[sq]
            }
        }
        if (st != null && diff(canon, st) <= 8) {
            // bidak berganti jenis di kotak yang sama (warna sama) hanya sah kalau bidak sejenis baru pergi dari kotak lain
            // (tukar-menukar di satu kotak). Selain itu dianggap salah baca.
            val orig = canon
            canon = canon.copyOf()
            for (sq in 0 until 64) {
                val o = st[sq]
                val n = orig[sq]
                if (o != ' ' && n != ' ' && o != n && o.isUpperCase() == n.isUpperCase()) {
                    var legit = false
                    if (pieceCount(orig, n) <= pieceCount(st, n)) {
                        for (s2 in 0 until 64) {
                            if (s2 == sq || orig[s2] != ' ') continue
                            if (st[s2] == n) { legit = true; break }
                        }
                    }
                    if (!legit) canon[sq] = o
                }
            }
            // jumlah bidak tidak mungkin bertambah
            if (count(canon, true) > count(st, true) || count(canon, false) > count(st, false)) return Feed.Unreadable
        }
        if (!basicValid(canon)) return Feed.Unreadable
        var matched: GameState? = null
        var needed = 2
        if (st != null && !canon.contentEquals(st)) {
            val m = if (useLegal) matchLegal(st, canon) else null
            if (m != null) {
                canon = m.board
                matched = m
            } else if (useLegal && diff(canon, st) <= 8) {
                needed = 3 // perubahan yang tidak bisa dijelaskan satu/dua langkah sah: tahan sampai benar-benar stabil
            }
        }
        if (st != null && canon.contentEquals(st)) {
            pending = null
            pendingCount = 0
            return Feed.NoChange
        }
        val pd = pending
        if (pd != null && pd.contentEquals(canon)) pendingCount++ else {
            pending = canon
            pendingCount = 1
        }
        if (pendingCount < needed) return Feed.Unstable

        // bacaan baru sudah stabil -> tentukan giliran
        val my = if (flipped) 'b' else 'w'
        var newStm: Char
        var newEp = -1
        val newCastle = castle.copyOf()
        if (st == null || diff(canon, st) > 8) {
            newStm = if (canon.contentEquals(START)) 'w' else my
            val home = homeRights(canon)
            for (i in 0 until 4) newCastle[i] = home[i]
        } else {
            val arrivals = ArrayList<Int>()
            for (i in 0 until 64) if (canon[i] != ' ' && canon[i] != st[i]) arrivals.add(i)
            var white = false
            var black = false
            for (i in arrivals) if (canon[i].isUpperCase()) white = true else black = true
            newStm = stm
            if (white && !black) newStm = 'b'
            else if (black && !white) newStm = 'w'
            if (arrivals.size == 1) {
                val to = arrivals[0]
                val p = canon[to]
                if (p == 'P' && to in 24..31 && st[to - 16] == 'P' && canon[to - 16] == ' ') newEp = to - 8
                if (p == 'p' && to in 32..39 && st[to + 16] == 'p' && canon[to + 16] == ' ') newEp = to + 8
            }
            val home = homeRights(canon)
            for (i in 0 until 4) newCastle[i] = newCastle[i] && home[i]
        }
        if (matched != null && canon.contentEquals(matched.board)) {
            // langkah sah teridentifikasi: giliran, rokade, en passant pasti
            newStm = matched.stm
            newEp = matched.ep
            for (i in 0 until 4) newCastle[i] = matched.castle[i]
        }
        if (kingAttacked(canon, if (newStm == 'w') 'b' else 'w')) return Feed.Unreadable // pihak yang tidak jalan sedang skak = bacaan salah

        stable = canon
        succ = null
        pending = null
        pendingCount = 0
        stm = newStm
        ep = newEp
        for (i in 0 until 4) castle[i] = newCastle[i]
        val pos = Position(buildFen(canon), stm, canon, my, flipped)
        last = pos
        return Feed.Changed(pos)
    }

    private fun successors(st: CharArray): List<GameState> {
        succ?.let { return it }
        val out = ArrayList<GameState>(1200)
        val other = if (stm == 'w') 'b' else 'w'
        val starts = listOf(
            GameState(st, stm, castle.copyOf(), ep),
            GameState(st, other, castle.copyOf(), -1)
        )
        for (s0 in starts) {
            val l1 = ArrayList<GameState>()
            for (m in Chess.legalMoves(s0)) l1.add(Chess.apply(s0, m))
            out.addAll(l1)
            for (s1 in l1) for (m in Chess.legalMoves(s1)) out.add(Chess.apply(s1, m))
        }
        succ = out
        return out
    }

    /**
     * Samakan bacaan dengan posisi yang bisa dicapai dari [st] lewat 1-2 langkah sah (urutan giliran mana pun).
     * Kalau ada tepat satu papan sah yang beda paling banyak 2 kotak, bacaan "dibetulkan" ke papan itu.
     */
    private fun matchLegal(st: CharArray, canon: CharArray): GameState? {
        var best: GameState? = null
        var bestD = 99
        var tie = false
        for (c in successors(st)) {
            val d = diff(c.board, canon)
            if (d < bestD) {
                best = c; bestD = d; tie = false
            } else if (d == bestD && best != null && !c.board.contentEquals(best.board)) tie = true
            if (bestD == 0) break
        }
        // papan sekarang sendiri (bacaan salah satu dua kotak)
        val dSelf = diff(st, canon)
        if (bestD > 0 && dSelf <= bestD) return null // lebih mirip papan sekarang: biarkan logika lama
        if (best == null || bestD > 2 || (bestD > 0 && tie)) return null
        return best
    }

    private fun buildFen(b: CharArray): String {
        val sb = StringBuilder()
        for (rank in 7 downTo 0) {
            var empty = 0
            for (file in 0 until 8) {
                val p = b[rank * 8 + file]
                if (p == ' ') empty++ else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(p)
                }
            }
            if (empty > 0) sb.append(empty)
            if (rank > 0) sb.append('/')
        }
        sb.append(' ').append(stm).append(' ')
        val c = StringBuilder()
        if (castle[0]) c.append('K')
        if (castle[1]) c.append('Q')
        if (castle[2]) c.append('k')
        if (castle[3]) c.append('q')
        sb.append(if (c.isEmpty()) "-" else c.toString()).append(' ')
        sb.append(if (ep >= 0) squareName(ep) else "-")
        sb.append(" 0 1")
        return sb.toString()
    }

    companion object {
        @JvmField var useLegal = true
        val START: CharArray = "RNBQKBNRPPPPPPPP                                pppppppprnbqkbnr".toCharArray()

        fun squareName(sq: Int): String = "${'a' + sq % 8}${1 + sq / 8}"

        fun parseSquare(s: String): Int = (s[0] - 'a') + (s[1] - '1') * 8

        fun canonToScreen(sq: Int, flipped: Boolean): Int {
            val f = sq % 8
            val rk = sq / 8
            return if (!flipped) (7 - rk) * 8 + f else rk * 8 + (7 - f)
        }

        fun toCanon(screen: CharArray, flipped: Boolean): CharArray {
            val out = CharArray(64)
            for (sq in 0 until 64) out[sq] = screen[canonToScreen(sq, flipped)]
            return out
        }

        private fun pieceCount(b: CharArray, p: Char): Int {
            var n = 0
            for (c in b) if (c == p) n++
            return n
        }

        private fun count(b: CharArray, white: Boolean): Int {
            var n = 0
            for (c in b) if (c != ' ' && c.isUpperCase() == white) n++
            return n
        }

        private fun diff(a: CharArray, b: CharArray): Int {
            var n = 0
            for (i in 0 until 64) if (a[i] != b[i]) n++
            return n
        }

        /** Putih di bawah layar kalau rata-rata bidak putih lebih rendah (baris lebih besar) daripada bidak hitam. */
        fun guessFlipped(screen: CharArray): Boolean {
            var ws = 0.0
            var wn = 0
            var bs = 0.0
            var bn = 0
            for (i in 0 until 64) {
                val c = screen[i]
                if (c == ' ') continue
                if (c.isUpperCase()) { ws += i / 8; wn++ } else { bs += i / 8; bn++ }
            }
            if (wn == 0 || bn == 0) return false
            return (ws / wn) < (bs / bn)
        }

        private fun basicValid(b: CharArray): Boolean {
            var wk = 0; var bk = 0; var wp = 0; var bp = 0; var wt = 0; var bt = 0
            for (i in 0 until 64) {
                val c = b[i]
                if (c == ' ') continue
                if (c.isUpperCase()) wt++ else bt++
                when (c) {
                    'K' -> wk++
                    'k' -> bk++
                    'P' -> { wp++; if (i < 8 || i > 55) return false }
                    'p' -> { bp++; if (i < 8 || i > 55) return false }
                }
            }
            return wk == 1 && bk == 1 && wp <= 8 && bp <= 8 && wt <= 16 && bt <= 16
        }

        private fun homeRights(b: CharArray): BooleanArray = booleanArrayOf(
            b[4] == 'K' && b[7] == 'R',
            b[4] == 'K' && b[0] == 'R',
            b[60] == 'k' && b[63] == 'r',
            b[60] == 'k' && b[56] == 'r'
        )

        private val KNIGHT = arrayOf(intArrayOf(1, 2), intArrayOf(2, 1), intArrayOf(-1, 2), intArrayOf(-2, 1),
            intArrayOf(1, -2), intArrayOf(2, -1), intArrayOf(-1, -2), intArrayOf(-2, -1))
        private val KING = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1),
            intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1))

        private fun at(b: CharArray, f: Int, r: Int): Char = if (f in 0..7 && r in 0..7) b[r * 8 + f] else '.'

        /** Apakah raja warna [side] sedang diserang? */
        fun kingAttacked(b: CharArray, side: Char): Boolean {
            val king = if (side == 'w') 'K' else 'k'
            val ki = b.indexOf(king)
            if (ki < 0) return false
            return attacked(b, ki % 8, ki / 8, by = if (side == 'w') 'b' else 'w')
        }

        private fun attacked(b: CharArray, f: Int, r: Int, by: Char): Boolean {
            fun own(c: Char) = c != ' ' && c != '.' && (c.isUpperCase() == (by == 'w'))
            val pawn = if (by == 'w') 'P' else 'p'
            val pr = if (by == 'w') r - 1 else r + 1
            if (at(b, f - 1, pr) == pawn || at(b, f + 1, pr) == pawn) return true
            val kn = if (by == 'w') 'N' else 'n'
            for (d in KNIGHT) if (at(b, f + d[0], r + d[1]) == kn) return true
            val kg = if (by == 'w') 'K' else 'k'
            for (d in KING) if (at(b, f + d[0], r + d[1]) == kg) return true
            for (d in KING) {
                val diagonal = d[0] != 0 && d[1] != 0
                var x = f + d[0]
                var y = r + d[1]
                while (x in 0..7 && y in 0..7) {
                    val c = at(b, x, y)
                    if (c != ' ') {
                        if (own(c)) {
                            val u = c.uppercaseChar()
                            if (u == 'Q' || (diagonal && u == 'B') || (!diagonal && u == 'R')) return true
                        }
                        break
                    }
                    x += d[0]
                    y += d[1]
                }
            }
            return false
        }
    }
}
