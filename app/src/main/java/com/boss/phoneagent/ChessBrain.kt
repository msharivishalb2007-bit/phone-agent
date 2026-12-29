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
    val history = mutableListOf<String>()
    var lastReason = ""; private set
    var lastEval = 0; private set
    var lastDepth = 0; private set
    var lastNodes = 0L; private set
    var lastThinkMs = 0L; private set
    private var nodes = 0L
    private var deadline = 0L
    private class Timeout : Exception()

    fun reset() {
        board = IntArray(64)
        val back = intArrayOf(4, 2, 3, 5, 6, 3, 2, 4)
        for (f in 0..7) {
            board[f] = back[f]; board[8 + f] = 1
            board[48 + f] = -1; board[56 + f] = -back[f]
        }
        whiteToMove = true; castling = 15; epSquare = -1; movesPlayed = 0
        history.clear(); lastReason = ""
    }

    // Opening book keyed by UCI move history (both colours).
    private val book = mapOf(
        "" to listOf("e2e4", "d2d4"),
        "e2e4" to listOf("e7e5", "c7c5", "e7e6"),
        "d2d4" to listOf("d7d5", "g8f6"),
        "e2e4 e7e5" to listOf("g1f3"),
        "e2e4 c7c5" to listOf("g1f3"),
        "e2e4 e7e6" to listOf("d2d4"),
        "d2d4 d7d5" to listOf("c2c4"),
        "d2d4 g8f6" to listOf("c2c4"),
        "e2e4 e7e5 g1f3" to listOf("b8c6"),
        "e2e4 c7c5 g1f3" to listOf("d7d6", "b8c6"),
        "d2d4 d7d5 c2c4" to listOf("e7e6", "c7c6"),
        "e2e4 e7e5 g1f3 b8c6" to listOf("f1b5", "f1c4"),
        "e2e4 e7e5 g1f3 b8c6 f1b5" to listOf("a7a6"),
        "e2e4 e7e5 g1f3 b8c6 f1c4" to listOf("f8c5"),
        "e2e4 c7c5 g1f3 d7d6" to listOf("d2d4"),
        "d2d4 d7d5 c2c4 e7e6" to listOf("b1c3"),
        "e2e4 e7e5 g1f3 b8c6 f1b5 a7a6" to listOf("b5a4"),
        "e2e4 c7c5 g1f3 d7d6 d2d4" to listOf("c5d4"),
        "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5" to listOf("c2c3"),
        "d2d4 d7d5 c2c4 e7e6 b1c3" to listOf("g8f6"))
    init { reset() }

    private val pieceNames = mapOf("pawn" to 1, "knight" to 2, "bishop" to 3,
        "rook" to 4, "queen" to 5, "king" to 6)
    private val unicodePieces = mapOf('♙' to (1 to true), '♘' to (2 to true),
        '♗' to (3 to true), '♖' to (4 to true), '♕' to (5 to true), '♔' to (6 to true),
        '♟' to (1 to false), '♞' to (2 to false), '♝' to (3 to false),
        '♜' to (4 to false), '♛' to (5 to false), '♚' to (6 to false))

    /** Piece type+colour from any label format an app may expose:
     *  "white pawn", "PawnWhite", "black_knight", unicode glyphs. */
    fun pieceFromLabel(raw: String): Pair<Int, Boolean>? {
        for (ch in raw) unicodePieces[ch]?.let { return it }
        val l = raw.lowercase().replace(Regex("[^a-z]"), "")
        val piece = pieceNames.entries.firstOrNull { it.key in l } ?: return null
        val white = when {
            "white" in l || l.startsWith("w") && piece.key in l.drop(1) -> true
            "black" in l -> false
            else -> return null // colour unknown: do not guess a piece
        }
        return piece.value to white
    }

    private fun installSynced(found: List<Triple<Int, Int, Boolean>>): Boolean {
        // Require both kings: a partial label set must not replace
        // the model board with a wrong position.
        if (found.size < 10 || found.none { it.second == 6 && it.third } ||
            found.none { it.second == 6 && !it.third }) return false
        val nb = IntArray(64)
        for ((i, p, w) in found) nb[i] = if (w) p else -p
        if (nb.contentEquals(board)) return true // already in sync
        board = nb
        // Castling rights only if king/rooks still home.
        castling = 0
        if (board[4] == 6 && board[7] == 4) castling = castling or 1
        if (board[4] == 6 && board[0] == 4) castling = castling or 2
        if (board[60] == -6 && board[63] == -4) castling = castling or 4
        if (board[60] == -6 && board[56] == -4) castling = castling or 8
        epSquare = -1
        return true
    }

    /** Rebuild from screen labels like "white pawn e2" if exposed. */
    fun trySyncFromLabels(labels: List<String>): Boolean {
        val found = mutableListOf<Triple<Int, Int, Boolean>>()
        for (raw in labels) {
            val sq = Regex("\\b([a-h])([1-8])\\b").find(raw.lowercase()) ?: continue
            val (piece, white) = pieceFromLabel(raw) ?: continue
            found += Triple((sq.groupValues[2].toInt() - 1) * 8 +
                (sq.groupValues[1][0] - 'a'), piece, white)
        }
        return installSynced(found)
    }

    /** Rebuild from piece elements mapped to squares by their on-screen
     *  position (caller maps element centre -> nearest square). This
     *  reads the ACTUAL board each turn instead of predicting the
     *  opponent reply, which desynced after ~3 moves (weak computer
     *  does not play the predicted best reply). */
    fun syncFromSquareLabels(squareToLabel: Map<String, String>): Boolean {
        val found = mutableListOf<Triple<Int, Int, Boolean>>()
        for ((sq, label) in squareToLabel) {
            if (sq.length != 2) continue
            val (piece, white) = pieceFromLabel(label) ?: continue
            found += Triple((sq[1] - '1') * 8 + (sq[0] - 'a'), piece, white)
        }
        return installSynced(found)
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
        // Bishop pair, pawn structure, passed pawns, rook files.
        for (white in listOf(true, false)) {
            val s = if (white) 1 else -1
            var bishops = 0
            val pawnFiles = IntArray(8)
            for (i in 0..63) {
                if (b[i] == s * 3) bishops++
                if (b[i] == s * 1) pawnFiles[i % 8]++
            }
            var v = if (bishops >= 2) 30 else 0
            for (f in 0..7) {
                if (pawnFiles[f] > 1) v -= 12 * (pawnFiles[f] - 1) // doubled
                if (pawnFiles[f] > 0 &&
                    (f == 0 || pawnFiles[f - 1] == 0) &&
                    (f == 7 || pawnFiles[f + 1] == 0)) v -= 10 // isolated
            }
            for (i in 0..63) {
                if (b[i] == s * 1) { // passed pawn bonus by advancement
                    val f = i % 8; val r = i / 8; var passed = true
                    val ranks = if (white) (r + 1)..7 else 0 until r
                    for (rr in ranks) for (df in -1..1)
                        if (inside(f + df, rr) && b[rr * 8 + f + df] == -s) passed = false
                    if (passed) v += (if (white) r else 7 - r) * 8
                }
                if (b[i] == s * 4) { // rook on open/semi-open file
                    val f = i % 8
                    var own = false; var enemy = false
                    for (r in 0..7) {
                        if (b[r * 8 + f] == s) own = true
                        if (b[r * 8 + f] == -s) enemy = true
                    }
                    if (!own) v += if (!enemy) 25 else 12
                }
            }
            score += s * v
        }
        return score
    }

    private fun orderScore(b: IntArray, m: Move): Int {
        var sc = 0
        val victim = abs(b[m.to])
        if (victim != 0) sc += 10000 + values[victim] * 10 - values[abs(b[m.from])] / 10
        if (m.promo != 0) sc += 9000 + values[m.promo]
        if (m.castle != 0) sc += 500
        return sc
    }

    /** Quiescence: keep searching captures so a "winning" capture that
     *  is recaptured next ply is not misevaluated (horizon effect). */
    private fun quiesce(b: IntArray, white: Boolean, alphaIn: Int,
                        betaIn: Int, castle: Int, ep: Int, qDepth: Int): Int {
        nodes++
        if (nodes and 2047L == 0L && System.currentTimeMillis() > deadline) throw Timeout()
        val stand = evaluate(b)
        if (qDepth <= 0) return stand
        var alpha = alphaIn; var beta = betaIn
        if (white) {
            if (stand >= beta) return stand
            if (stand > alpha) alpha = stand
            var best = stand
            for (m in legalMoves(b, white, castle, ep)
                    .filter { b[it.to] != 0 || it.promo != 0 }
                    .sortedByDescending { orderScore(b, it) }) {
                best = max(best, quiesce(apply(b, m), false, alpha, beta,
                    nextCastle(castle, b, m), nextEp(b, m), qDepth - 1))
                alpha = max(alpha, best); if (alpha >= beta) break
            }
            return best
        } else {
            if (stand <= alpha) return stand
            if (stand < beta) beta = stand
            var best = stand
            for (m in legalMoves(b, white, castle, ep)
                    .filter { b[it.to] != 0 || it.promo != 0 }
                    .sortedByDescending { orderScore(b, it) }) {
                best = min(best, quiesce(apply(b, m), true, alpha, beta,
                    nextCastle(castle, b, m), nextEp(b, m), qDepth - 1))
                beta = min(beta, best); if (alpha >= beta) break
            }
            return best
        }
    }

    private fun search(b: IntArray, white: Boolean, depth: Int,
                       alphaIn: Int, betaIn: Int, castle: Int, ep: Int): Int {
        nodes++
        if (nodes and 2047L == 0L && System.currentTimeMillis() > deadline) throw Timeout()
        if (depth == 0) return quiesce(b, white, alphaIn, betaIn, castle, ep, 6)
        val moves = legalMoves(b, white, castle, ep)
            .sortedByDescending { orderScore(b, it) }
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

    private fun reasonFor(m: Move, evalAfter: Int): String {
        val piece = abs(board[m.from]); val victim = abs(board[m.to])
        val names = listOf("", "pawn", "knight", "bishop", "rook", "queen", "king")
        val parts = mutableListOf<String>()
        when {
            m.castle != 0 -> parts += "castle king safety"
            m.promo != 0 -> parts += "promote to ${names[m.promo]}"
            victim != 0 -> parts += "capture ${names[victim]} with ${names[piece]}"
            piece == 1 && m.to % 8 in 3..4 && m.to / 8 in 3..4 -> parts += "claim centre"
            (piece == 2 || piece == 3) && m.from / 8 in listOf(0, 7) ->
                parts += "develop ${names[piece]}"
            piece == 1 -> parts += "pawn advance"
            else -> parts += "improve ${names[piece]}"
        }
        val nb = apply(board, m)
        val enemyKing = nb.indexOf(if (whiteToMove) -6 else 6)
        if (enemyKing >= 0 && attacked(nb, enemyKing, whiteToMove)) parts += "check"
        if (attacked(board, m.from, !whiteToMove) &&
            !attacked(board, m.from, whiteToMove) && victim == 0)
            parts += "escape attack"
        parts += "eval ${if (whiteToMove) evalAfter else -evalAfter}cp"
        return parts.joinToString(", ")
    }

    /** Best move: opening book first, else iterative deepening to
     *  depth 4 + quiescence inside a ~1.2s cap (keeps the faster
     *  0.8-2s human think time), small choice among near-best. */
    fun bestMove(maxDepth: Int = 4): Move? {
        val moves = legalMoves()
        if (moves.isEmpty()) return null
        val t0 = System.currentTimeMillis()
        book[history.joinToString(" ")]?.let { options ->
            val legal = options.mapNotNull { u ->
                moves.firstOrNull { it.uci() == u } }
            if (legal.isNotEmpty()) {
                val m = legal.random()
                lastDepth = 0; lastNodes = 0
                lastThinkMs = System.currentTimeMillis() - t0
                lastEval = evaluate(apply(board, m))
                lastReason = "opening book, " + reasonFor(m, lastEval)
                return m
            }
        }
        nodes = 0; deadline = t0 + 1200
        var best: Move? = null; var bestScore = 0; var doneDepth = 0
        try {
            for (depth in 2..maxDepth) {
                val scored = moves.map { m ->
                    m to search(apply(board, m), !whiteToMove, depth - 1,
                        Int.MIN_VALUE / 2, Int.MAX_VALUE / 2,
                        nextCastle(castling, board, m), nextEp(board, m))
                }.sortedByDescending { if (whiteToMove) it.second else -it.second }
                val top = scored.first().second
                val near = scored.filter { abs(it.second - top) <= 15 }.take(2)
                val pick = near.random()
                best = pick.first; bestScore = pick.second; doneDepth = depth
                if (System.currentTimeMillis() - t0 > 550) break
            }
        } catch (_: Timeout) { /* keep deepest completed iteration */ }
        if (best == null) { // timed out even at depth 2: greedy fallback
            best = moves.maxByOrNull { orderScore(board, it) +
                (if (whiteToMove) evaluate(apply(board, it))
                 else -evaluate(apply(board, it))) }
            bestScore = evaluate(apply(board, best!!)); doneDepth = 1
        }
        lastDepth = doneDepth; lastNodes = nodes
        lastThinkMs = System.currentTimeMillis() - t0
        lastEval = bestScore
        lastReason = reasonFor(best!!, bestScore)
        return best
    }

    /** Apply a move to the internal board and flip the turn. */
    fun commit(m: Move) {
        history += m.uci()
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
        val m = bestMove(4) ?: return null
        val piece = board[m.from]
        if (piece == 0 || (piece > 0) != userWhite) return null
        return m
    }

    /** After the opponent's reply is seen on screen (but its move
     *  cannot be read), commit the predicted best reply so the model
     *  stays plausible. Never called before the reply happens. */
    /** Best move for an arbitrary position (coach: "better was...").
     *  Restores live state afterwards. */
    fun analysePosition(pos: IntArray, white: Boolean): Pair<String, String>? {
        val savedBoard = board; val savedTurn = whiteToMove
        val savedCastle = castling; val savedEp = epSquare
        val savedHistory = history.toList()
        board = pos.copyOf(); whiteToMove = white
        castling = 0; epSquare = -1
        history.clear(); history += "coach" // no opening book here
        val m = try { bestMove(3) } catch (_: Exception) { null }
        val out = m?.let { it.uci() to lastReason }
        board = savedBoard; whiteToMove = savedTurn
        castling = savedCastle; epSquare = savedEp
        history.clear(); history.addAll(savedHistory)
        return out
    }

    fun predictOpponentAndCommit(opponentWhite: Boolean) {
        whiteToMove = opponentWhite
        val reply = bestMove(2)
        if (reply != null) commit(reply)
    }
}
