package com.boss.phoneagent

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * On-device chess analysis: full legal move generation, evaluation
 * (material, piece-square tables, centre control, mobility, king
 * safety, hanging-piece/threat penalty) and alpha-beta search.
 * Strong club level; no cloud, no API.
 *
 * Board: 64 squares, index = rank*8+file (rank 0 = rank1, white home).
 * Pieces: +1..+6 white P N B R Q K, negative = black.
 */
object ChessBrain {
    data class Move(val from: Int, val to: Int, val promo: Int = 0,
                    val castle: Int = 0, val ep: Int = -1) {
        fun uci(): String = sq(from) + sq(to) +
            if (promo != 0) "nbrq"[promo - 2].toString() else ""
        companion object { fun sq(i: Int) = "${'a' + i % 8}${1 + i / 8}" }
    }

    private val values = intArrayOf(0, 100, 320, 330, 500, 900, 20000)
    // Piece-square tables (white perspective, a1 first).
    private val pst = arrayOf(
        intArrayOf(0,0,0,0,0,0,0,0, 5,10,10,-20,-20,10,10,5, 5,-5,-10,0,0,-10,-5,5,
            0,0,0,20,20,0,0,0, 5,5,10,25,25,10,5,5, 10,10,20,30,30,20,10,10,
            50,50,50,50,50,50,50,50, 0,0,0,0,0,0,0,0),
        intArrayOf(-50,-40,-30,-30,-30,-30,-40,-50, -40,-20,0,5,5,0,-20,-40,
            -30,5,10,15,15,10,5,-30, -30,0,15,20,20,15,0,-30,
            -30,5,15,20,20,15,5,-30, -30,0,10,15,15,10,0,-30,
            -40,-20,0,0,0,0,-20,-40, -50,-40,-30,-30,-30,-30,-40,-50),
        intArrayOf(-20,-10,-10,-10,-10,-10,-10,-20, -10,5,0,0,0,0,5,-10,
            -10,10,10,10,10,10,10,-10, -10,0,10,10,10,10,0,-10,
            -10,5,5,10,10,5,5,-10, -10,0,5,10,10,5,0,-10,
            -10,0,0,0,0,0,0,-10, -20,-10,-10,-10,-10,-10,-10,-20),
        intArrayOf(0,0,5,10,10,5,0,0, -5,0,0,0,0,0,0,-5, -5,0,0,0,0,0,0,-5,
            -5,0,0,0,0,0,0,-5, -5,0,0,0,0,0,0,-5, -5,0,0,0,0,0,0,-5,
            5,10,10,10,10,10,10,5, 0,0,5,10,10,5,0,0),
        intArrayOf(-20,-10,-10,-5,-5,-10,-10,-20, -10,0,5,0,0,5,0,-10,
            -10,5,5,5,5,5,5,-10, 0,0,5,5,5,5,0,-5, -5,0,5,5,5,5,0,-5,
            -10,0,5,5,5,5,0,-10, -10,0,0,0,0,0,0,-10, -20,-10,-10,-5,-5,-10,-10,-20),
        intArrayOf(20,30,10,0,0,10,30,20, 20,20,0,0,0,0,20,20,
            -10,-20,-20,-20,-20,-20,-20,-10, -20,-30,-30,-40,-40,-30,-30,-20,
            -30,-40,-40,-50,-50,-40,-40,-30, -30,-40,-40,-50,-50,-40,-40,-30,
            -30,-40,-40,-50,-50,-40,-40,-30, -30,-40,-40,-50,-50,-40,-40,-30)
    )

    var board = IntArray(64)
    var whiteToMove = true
    private var castling = 15 // WK WQ BK BQ bits
    private var epSquare = -1
    var movesPlayed = 0; private set

    fun reset() {
        board = IntArray(64)
        val back = intArrayOf(4, 2, 3, 5, 6, 3, 2, 4)
        for (f in 0..7) {
            board[f] = back[f]; board[8 + f] = 1
            board[48 + f] = -1; board[56 + f] = -back[f]
        }
        whiteToMove = true; castling = 15; epSquare = -1; movesPlayed = 0
    }
    init { reset() }

    /** Rebuild from screen labels like "white pawn e2" if the app exposes them. */
    fun trySyncFromLabels(labels: List<String>): Boolean {
        val names = mapOf("pawn" to 1, "knight" to 2, "bishop" to 3,
            "rook" to 4, "queen" to 5, "king" to 6)
        val found = mutableListOf<Triple<Int, Int, Boolean>>()
        for (raw in labels) {
            val l = raw.lowercase()
            val sq = Regex("\\b([a-h])([1-8])\\b").find(l) ?: continue
            val piece = names.entries.firstOrNull { it.key in l } ?: continue
            val white = "white" in l || ("black" !in l && sq.groupValues[2].toInt() <= 2)
            found += Triple((sq.groupValues[2].toInt() - 1) * 8 +
                (sq.groupValues[1][0] - 'a'), piece.value, white)
        }
        // Require both kings: a partial label set must not replace
        // the model board with a wrong position.
        if (found.size < 10 || found.none { it.second == 6 && it.third } ||
            found.none { it.second == 6 && !it.third }) return false
        board = IntArray(64)
        for ((i, p, w) in found) board[i] = if (w) p else -p
        castling = 0; epSquare = -1
        return true
    }

    private fun inside(f: Int, r: Int) = f in 0..7 && r in 0..7
    private fun attacked(b: IntArray, sq: Int, byWhite: Boolean): Boolean {
        val f = sq % 8; val r = sq / 8; val s = if (byWhite) 1 else -1
        // pawns
        val pr = r - s
        for (df in intArrayOf(-1, 1)) if (inside(f + df, pr) &&
            b[pr * 8 + f + df] == s * 1) return true
        for ((df, dr) in listOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2,
                1 to -2, 1 to 2, 2 to -1, 2 to 1))
            if (inside(f + df, r + dr) && b[(r + dr) * 8 + f + df] == s * 2) return true
        for (df in -1..1) for (dr in -1..1) {
            if (df == 0 && dr == 0) continue
            if (inside(f + df, r + dr) && b[(r + dr) * 8 + f + df] == s * 6) return true
        }
        val dirs = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1,
            1 to 1, 1 to -1, -1 to 1, -1 to -1)
        for ((i, d) in dirs.withIndex()) {
            var nf = f + d.first; var nr = r + d.second
            while (inside(nf, nr)) {
                val p = b[nr * 8 + nf]
                if (p != 0) {
                    if ((p > 0) == byWhite) {
                        val t = abs(p)
                        if (t == 5 || (i < 4 && t == 4) || (i >= 4 && t == 3)) return true
                    }
                    break
                }
                nf += d.first; nr += d.second
            }
        }
        return false
    }

    fun legalMoves(b: IntArray = board, white: Boolean = whiteToMove,
                   castle: Int = castling, ep: Int = epSquare): List<Move> {
        val out = mutableListOf<Move>()
        val s = if (white) 1 else -1
        for (i in 0..63) {
            val p = b[i]; if (p == 0 || (p > 0) != white) continue
            val f = i % 8; val r = i / 8
            fun add(to: Int, promo: Int = 0, castleM: Int = 0, epM: Int = -1) {
                val nb = apply(b, Move(i, to, promo, castleM, epM))
                val king = nb.indexOf(s * 6)
                if (king >= 0 && !attacked(nb, king, !white))
                    out += Move(i, to, promo, castleM, epM)
            }
            when (abs(p)) {
                1 -> {
                    val dir = s; val start = if (white) 1 else 6
                    val promoRank = if (white) 7 else 0
                    fun pawnTo(to: Int, epM: Int = -1) {
                        if (to / 8 == promoRank) for (pr in intArrayOf(5, 2)) add(to, pr, 0, epM)
                        else add(to, 0, 0, epM)
                    }
                    if (inside(f, r + dir) && b[(r + dir) * 8 + f] == 0) {
                        pawnTo((r + dir) * 8 + f)
                        if (r == start && b[(r + 2 * dir) * 8 + f] == 0)
                            add((r + 2 * dir) * 8 + f)
                    }
                    for (df in intArrayOf(-1, 1)) {
                        if (!inside(f + df, r + dir)) continue
                        val to = (r + dir) * 8 + f + df
                        if (b[to] != 0 && (b[to] > 0) != white) pawnTo(to)
                        else if (to == ep) pawnTo(to, to - dir * 8)
                    }
                }
                2 -> for ((df, dr) in listOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2,
                        1 to -2, 1 to 2, 2 to -1, 2 to 1))
                    if (inside(f + df, r + dr)) {
                        val to = (r + dr) * 8 + f + df
                        if (b[to] == 0 || (b[to] > 0) != white) add(to)
                    }
                6 -> {
                    for (df in -1..1) for (dr in -1..1) {
                        if (df == 0 && dr == 0) continue
                        if (inside(f + df, r + dr)) {
                            val to = (r + dr) * 8 + f + df
                            if (b[to] == 0 || (b[to] > 0) != white) add(to)
                        }
                    }
                    // castling
                    val home = if (white) 4 else 60
                    if (i == home && !attacked(b, home, !white)) {
                        val kBit = if (white) 1 else 4; val qBit = if (white) 2 else 8
                        if (castle and kBit != 0 && b[home + 1] == 0 && b[home + 2] == 0 &&
                            b[home + 3] == s * 4 && !attacked(b, home + 1, !white))
                            add(home + 2, 0, 1)
                        if (castle and qBit != 0 && b[home - 1] == 0 && b[home - 2] == 0 &&
                            b[home - 3] == 0 && b[home - 4] == s * 4 &&
                            !attacked(b, home - 1, !white))
                            add(home - 2, 0, 2)
                    }
                }
                else -> {
                    val dirs = when (abs(p)) {
                        3 -> listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)
                        4 -> listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
                        else -> listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1,
                            1 to 1, 1 to -1, -1 to 1, -1 to -1)
                    }
                    for (d in dirs) {
                        var nf = f + d.first; var nr = r + d.second
                        while (inside(nf, nr)) {
                            val to = nr * 8 + nf
                            if (b[to] == 0) add(to)
                            else { if ((b[to] > 0) != white) add(to); break }
                            nf += d.first; nr += d.second
                        }
                    }
                }
            }
        }
        return out
    }

    private fun apply(b: IntArray, m: Move): IntArray {
        val nb = b.copyOf(); val p = nb[m.from]
        nb[m.from] = 0
        if (m.ep >= 0) nb[m.ep] = 0
        nb[m.to] = if (m.promo != 0) (if (p > 0) m.promo else -m.promo) else p
        if (m.castle == 1) { nb[m.to - 1] = nb[m.to + 1]; nb[m.to + 1] = 0 }
        if (m.castle == 2) { nb[m.to + 1] = nb[m.to - 2]; nb[m.to - 2] = 0 }
        return nb
    }

    /** Evaluation from white's perspective: material + PST + centre +
     *  mobility + king safety - hanging pieces (threats). */
    fun evaluate(b: IntArray): Int {
        var score = 0
        for (i in 0..63) {
            val p = b[i]; if (p == 0) continue
            val t = abs(p); val white = p > 0
            val pstIdx = if (white) i else (7 - i / 8) * 8 + i % 8
            var v = values[t] + pst[t - 1][pstIdx]
            // centre control bonus
            if (i % 8 in 3..4 && i / 8 in 3..4) v += 12
            // hanging piece: attacked and not defended
            if (t != 6 && attacked(b, i, !white) && !attacked(b, i, white))
                v -= values[t] * 2 / 5
            score += if (white) v else -v
        }
        // king safety: pawn shield
        for (white in listOf(true, false)) {
            val k = b.indexOf(if (white) 6 else -6); if (k < 0) continue
            val kf = k % 8; val kr = k / 8; val dir = if (white) 1 else -1
            var shield = 0
            for (df in -1..1) if (inside(kf + df, kr + dir) &&
                b[(kr + dir) * 8 + kf + df] == (if (white) 1 else -1)) shield++
            score += (if (white) 1 else -1) * shield * 12
            if (attacked(b, k, !white)) score += if (white) -30 else 30
        }
        return score
    }

    private fun search(b: IntArray, white: Boolean, depth: Int,
                       alphaIn: Int, betaIn: Int, castle: Int, ep: Int): Int {
        if (depth == 0) return evaluate(b)
        val moves = legalMoves(b, white, castle, ep)
            .sortedByDescending { values[abs(b[it.to])] } // captures first
        if (moves.isEmpty()) {
            val king = b.indexOf(if (white) 6 else -6)
            return if (king >= 0 && attacked(b, king, !white))
                if (white) -100000 - depth else 100000 + depth
            else 0 // stalemate
        }
        var alpha = alphaIn; var beta = betaIn
        if (white) {
            var best = Int.MIN_VALUE
            for (m in moves) {
                best = max(best, search(apply(b, m), false, depth - 1,
                    alpha, beta, nextCastle(castle, b, m), nextEp(b, m)))
                alpha = max(alpha, best); if (alpha >= beta) break
            }
            return best
        } else {
            var best = Int.MAX_VALUE
            for (m in moves) {
                best = min(best, search(apply(b, m), true, depth - 1,
                    alpha, beta, nextCastle(castle, b, m), nextEp(b, m)))
                beta = min(beta, best); if (alpha >= beta) break
            }
            return best
        }
    }
    private fun nextEp(b: IntArray, m: Move): Int =
        if (abs(b[m.from]) == 1 && abs(m.to - m.from) == 16) (m.to + m.from) / 2 else -1
    private fun nextCastle(castle: Int, b: IntArray, m: Move): Int {
        var c = castle
        if (m.from == 4 || m.to == 7) c = c and 1.inv()
        if (m.from == 4 || m.to == 0) c = c and 2.inv()
        if (m.from == 60 || m.to == 63) c = c and 4.inv()
        if (m.from == 60 || m.to == 56) c = c and 8.inv()
        return c
    }

    /** Best move for the side to move (depth 3), with a small human
     *  choice among near-best moves so play is not robotic. */
    fun bestMove(depth: Int = 3): Move? {
        val moves = legalMoves()
        if (moves.isEmpty()) return null
        val scored = moves.map { m ->
            m to search(apply(board, m), !whiteToMove, depth - 1,
                Int.MIN_VALUE / 2, Int.MAX_VALUE / 2,
                nextCastle(castling, board, m), nextEp(board, m))
        }.sortedByDescending { if (whiteToMove) it.second else -it.second }
        val top = scored.first().second
        val near = scored.filter {
            abs(it.second - top) <= 25 }.take(3)
        return near.random().first
    }

    /** Apply a move to the internal board and flip the turn. */
    fun commit(m: Move) {
        castling = nextCastle(castling, board, m)
        epSquare = nextEp(board, m)
        board = apply(board, m)
        whiteToMove = !whiteToMove
        movesPlayed++
    }

    /**
     * Choose the best move for the USER's side only (white at the
     * bottom unless the board is flipped). Does NOT commit: the
     * caller commits only after the tap is verified on screen, so a
     * failed tap never advances the model into an imaginary game
     * (reported bug: moves for the wrong side, piece never moved).
     */
    fun chooseMoveFor(userWhite: Boolean): Move? {
        whiteToMove = userWhite
        val m = bestMove(3) ?: return null
        val piece = board[m.from]
        if (piece == 0 || (piece > 0) != userWhite) return null
        return m
    }

    /** After the opponent's reply is seen on screen (but its move
     *  cannot be read), commit the predicted best reply so the model
     *  stays plausible. Never called before the reply happens. */
    fun predictOpponentAndCommit(opponentWhite: Boolean) {
        whiteToMove = opponentWhite
        val reply = bestMove(2)
        if (reply != null) commit(reply)
    }
}
