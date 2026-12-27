package com.rizxenn.chessscan.core

/** Keadaan permainan untuk pembangkit langkah sah. Papan kanonik: 0 = a1, 7 = h1, 56 = a8. */
class GameState(val board: CharArray, val stm: Char, val castle: BooleanArray, val ep: Int) {
    companion object {
        fun fromFen(fen: String): GameState? {
            val f = fen.trim().split(' ')
            if (f.size < 4) return null
            val b = CharArray(64) { ' ' }
            val ranks = f[0].split('/')
            if (ranks.size != 8) return null
            for ((i, r) in ranks.withIndex()) {
                var file = 0
                for (c in r) {
                    if (c.isDigit()) file += c - '0' else {
                        if (file > 7) return null
                        b[(7 - i) * 8 + file] = c
                        file++
                    }
                }
            }
            val cs = f[2]
            return GameState(b, if (f[1] == "b") 'b' else 'w',
                booleanArrayOf('K' in cs, 'Q' in cs, 'k' in cs, 'q' in cs),
                if (f[3] == "-" || f[3].length < 2) -1 else Tracker.parseSquare(f[3]))
        }
    }
}

class Move(val from: Int, val to: Int, val promo: Char = ' ') {
    fun uci(): String = Tracker.squareName(from) + Tracker.squareName(to) + (if (promo != ' ') promo.lowercaseChar().toString() else "")
}

/** Pembangkit langkah sah (aturan lengkap: rokade, en passant, promosi). Dipakai untuk memvalidasi bacaan papan dan saran mesin. */
object Chess {
    private val KN = arrayOf(intArrayOf(1, 2), intArrayOf(2, 1), intArrayOf(-1, 2), intArrayOf(-2, 1),
        intArrayOf(1, -2), intArrayOf(2, -1), intArrayOf(-1, -2), intArrayOf(-2, -1))
    private val KG = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1),
        intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1))
    private val DIAG = arrayOf(intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1))
    private val ORTH = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))

    private fun isWhite(c: Char) = c.isUpperCase()

    fun legalMoves(s: GameState): List<Move> {
        val out = ArrayList<Move>(48)
        for (m in pseudo(s)) {
            val n = apply(s, m)
            if (!Tracker.kingAttacked(n.board, s.stm)) out.add(m)
        }
        return out
    }

    fun apply(s: GameState, m: Move): GameState {
        val b = s.board.copyOf()
        val piece = b[m.from]
        val white = s.stm == 'w'
        val c = s.castle.copyOf()
        var ep = -1
        // en passant
        if ((piece == 'P' || piece == 'p') && m.to == s.ep && b[m.to] == ' ' && m.from % 8 != m.to % 8) {
            b[if (white) m.to - 8 else m.to + 8] = ' '
        }
        if (piece == 'P' && m.to - m.from == 16) ep = m.from + 8
        if (piece == 'p' && m.from - m.to == 16) ep = m.from - 8
        // rokade: pindahkan benteng
        if (piece == 'K' && m.from == 4) {
            if (m.to == 6) { b[7] = ' '; b[5] = 'R' } else if (m.to == 2) { b[0] = ' '; b[3] = 'R' }
        }
        if (piece == 'k' && m.from == 60) {
            if (m.to == 62) { b[63] = ' '; b[61] = 'r' } else if (m.to == 58) { b[56] = ' '; b[59] = 'r' }
        }
        b[m.to] = if (m.promo != ' ') (if (white) m.promo.uppercaseChar() else m.promo.lowercaseChar()) else piece
        b[m.from] = ' '
        if (piece == 'K') { c[0] = false; c[1] = false }
        if (piece == 'k') { c[2] = false; c[3] = false }
        for (sq in intArrayOf(m.from, m.to)) when (sq) {
            7 -> c[0] = false; 0 -> c[1] = false; 63 -> c[2] = false; 56 -> c[3] = false
        }
        return GameState(b, if (white) 'b' else 'w', c, ep)
    }

    private fun pseudo(s: GameState): List<Move> {
        val b = s.board
        val white = s.stm == 'w'
        val out = ArrayList<Move>(64)
        fun friendly(c: Char) = c != ' ' && isWhite(c) == white
        fun enemy(c: Char) = c != ' ' && isWhite(c) != white
        for (sq in 0 until 64) {
            val p = b[sq]
            if (!friendly(p)) continue
            val f = sq % 8
            val r = sq / 8
            when (p.uppercaseChar()) {
                'P' -> {
                    val dir = if (white) 1 else -1
                    val start = if (white) 1 else 6
                    val last = if (white) 7 else 0
                    val r1 = r + dir
                    if (r1 in 0..7) {
                        fun add(to: Int) {
                            if (to / 8 == last) for (q in "QRBN") out.add(Move(sq, to, q)) else out.add(Move(sq, to))
                        }
                        if (b[r1 * 8 + f] == ' ') {
                            add(r1 * 8 + f)
                            if (r == start && b[(r + 2 * dir) * 8 + f] == ' ') out.add(Move(sq, (r + 2 * dir) * 8 + f))
                        }
                        for (df in intArrayOf(-1, 1)) {
                            val nf = f + df
                            if (nf !in 0..7) continue
                            val to = r1 * 8 + nf
                            if (enemy(b[to]) || (to == s.ep && b[to] == ' ')) add(to)
                        }
                    }
                }
                'N' -> for (d in KN) step(b, sq, f + d[0], r + d[1], white, out)
                'K' -> {
                    for (d in KG) step(b, sq, f + d[0], r + d[1], white, out)
                    val opp = if (white) 'b' else 'w'
                    if (white && sq == 4 && !Tracker.kingAttacked(b, 'w')) {
                        if (s.castle[0] && b[7] == 'R' && b[5] == ' ' && b[6] == ' ' && !passAttacked(b, 5, 'w') && !passAttacked(b, 6, 'w')) out.add(Move(4, 6))
                        if (s.castle[1] && b[0] == 'R' && b[1] == ' ' && b[2] == ' ' && b[3] == ' ' && !passAttacked(b, 3, 'w') && !passAttacked(b, 2, 'w')) out.add(Move(4, 2))
                    }
                    if (!white && sq == 60 && !Tracker.kingAttacked(b, 'b')) {
                        if (s.castle[2] && b[63] == 'r' && b[61] == ' ' && b[62] == ' ' && !passAttacked(b, 61, 'b') && !passAttacked(b, 62, 'b')) out.add(Move(60, 62))
                        if (s.castle[3] && b[56] == 'r' && b[57] == ' ' && b[58] == ' ' && b[59] == ' ' && !passAttacked(b, 59, 'b') && !passAttacked(b, 58, 'b')) out.add(Move(60, 58))
                    }
                    if (opp == ' ') Unit
                }
                'B' -> for (d in DIAG) slide(b, sq, d, white, out)
                'R' -> for (d in ORTH) slide(b, sq, d, white, out)
                'Q' -> { for (d in DIAG) slide(b, sq, d, white, out); for (d in ORTH) slide(b, sq, d, white, out) }
            }
        }
        return out
    }

    /** Apakah raja akan diserang kalau berdiri di [sq]? (dipakai untuk kotak yang dilewati saat rokade) */
    private fun passAttacked(b: CharArray, sq: Int, side: Char): Boolean {
        val c = b.copyOf()
        val king = if (side == 'w') 'K' else 'k'
        val ki = c.indexOf(king)
        if (ki >= 0) c[ki] = ' '
        c[sq] = king
        return Tracker.kingAttacked(c, side)
    }

    private fun step(b: CharArray, from: Int, f: Int, r: Int, white: Boolean, out: MutableList<Move>) {
        if (f !in 0..7 || r !in 0..7) return
        val t = b[r * 8 + f]
        if (t != ' ' && isWhite(t) == white) return
        out.add(Move(from, r * 8 + f))
    }

    private fun slide(b: CharArray, from: Int, d: IntArray, white: Boolean, out: MutableList<Move>) {
        var f = from % 8 + d[0]
        var r = from / 8 + d[1]
        while (f in 0..7 && r in 0..7) {
            val t = b[r * 8 + f]
            if (t == ' ') out.add(Move(from, r * 8 + f))
            else {
                if (isWhite(t) != white) out.add(Move(from, r * 8 + f))
                break
            }
            f += d[0]; r += d[1]
        }
    }

    /** Apakah langkah UCI [uci] sah di posisi [fen]? */
    fun isLegalUci(fen: String, uci: String): Boolean {
        if (uci.length < 4) return false
        val s = GameState.fromFen(fen) ?: return false
        val from = Tracker.parseSquare(uci.substring(0, 2))
        val to = Tracker.parseSquare(uci.substring(2, 4))
        if (from !in 0..63 || to !in 0..63) return false
        val promo = if (uci.length > 4) uci[4].uppercaseChar() else ' '
        return legalMoves(s).any { it.from == from && it.to == to && (it.promo == promo || (promo == ' ' && it.promo == ' ')) }
    }
}
