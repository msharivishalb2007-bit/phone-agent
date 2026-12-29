package com.boss.phoneagent

import kotlin.math.abs

/**
 * Game coach: while the USER plays, Nilara watches the screen/board,
 * records key moments and mistakes, then explains the result by
 * voice ("result sollu", "naa enna thappu pannen") with a mindmap-
 * style analysis in Command history.
 *
 * Chess: board synced from screen each poll, moves detected by diff,
 * eval before/after each move; a swing >150cp against the mover is a
 * mistake, >300cp a blunder; the better move is searched from the
 * position before the mistake. If the board cannot be read (canvas
 * with no piece elements), that is stated honestly, not invented.
 * Other games: visible score/lives/level/position changes and
 * crash/game-over/win events are tracked when the game exposes them.
 */
object GameCoach {
    data class Moment(val atSec: Long, val text: String,
                      val mistake: Boolean = false,
                      val better: String = "", val lesson: String = "")

    var watching = false; private set
    var mode = "game"; private set
    private var startedAt = 0L
    private var pkg = ""
    val moments = mutableListOf<Moment>()
    private var resultText = ""
    private var boardReadable = false

    // chess state
    private var lastBoard: IntArray? = null
    private var lastEval = 0
    private var moveNo = 0
    private var userWhite = true
    // generic state
    private val lastNums = mutableMapOf<String, Int>()
    private var lastStatus = ""

    fun start(modeIn: String, pkgIn: String, userWhiteIn: Boolean = true) {
        watching = true; mode = modeIn; pkg = pkgIn
        startedAt = System.currentTimeMillis()
        moments.clear(); resultText = ""; boardReadable = false
        lastBoard = null; moveNo = 0; userWhite = userWhiteIn
        lastNums.clear(); lastStatus = ""
    }
    fun stop() { watching = false }
    fun hasSession() = moments.isNotEmpty() || startedAt > 0
    private fun atSec() = (System.currentTimeMillis() - startedAt) / 1000

    /** Feed one screen observation. [board] = synced chess board or
     *  null if unreadable; [labels] = visible screen text. */
    fun observe(labels: List<String>, board: IntArray?) {
        if (!watching) return
        val status = labels.joinToString(" ").lowercase()
        for (word in listOf("checkmate", "stalemate", "you won", "you lost",
                "game over", "victory", "defeat", "finished", "draw")) {
            if (word in status && word !in lastStatus) {
                resultText = word
                moments += Moment(atSec(), "Result: $word")
            }
        }
        lastStatus = status
        if (mode == "chess" && board != null) observeChess(board)
        else observeGeneric(labels, status)
    }

    private fun observeChess(board: IntArray) {
        boardReadable = true
        val prev = lastBoard
        if (prev == null) {
            lastBoard = board.copyOf()
            lastEval = ChessBrain.evaluate(board)
            moments += Moment(atSec(), "Chess watching started, eval ${lastEval}cp")
            return
        }
        if (prev.contentEquals(board)) return
        // Infer move from diff: emptied square = from, filled = to.
        val emptied = (0..63).filter { prev[it] != 0 && board[it] == 0 }
        val filled = (0..63).filter { board[it] != 0 && board[it] != prev[it] }
        val evalAfter = ChessBrain.evaluate(board)
        if (emptied.isNotEmpty() && filled.isNotEmpty()) {
            val from = emptied.first(); val to = filled.first()
            val moverWhite = prev[from] > 0
            val uci = ChessBrain.Move.sq(from) + ChessBrain.Move.sq(to)
            val swing = if (moverWhite) lastEval - evalAfter
                        else evalAfter - lastEval // >0 = mover lost ground
            moveNo++
            val who = if (moverWhite == userWhite) "You" else "Opponent"
            when {
                swing >= 300 -> moments += Moment(atSec(),
                    "$who blunder $uci (eval swing ${swing}cp)", true,
                    betterMove(prev, moverWhite),
                    "Before moving, check what opponent attacks next")
                swing >= 150 -> moments += Moment(atSec(),
                    "$who mistake $uci (eval swing ${swing}cp)", true,
                    betterMove(prev, moverWhite),
                    "Look for captures/checks/threats before quiet moves")
                swing <= -150 -> moments += Moment(atSec(),
                    "$who strong move $uci (gained ${-swing}cp)")
                else -> moments += Moment(atSec(), "$who $uci eval ${evalAfter}cp")
            }
        }
        lastBoard = board.copyOf(); lastEval = evalAfter
    }

    private fun betterMove(before: IntArray, white: Boolean): String {
        val best = ChessBrain.analysePosition(before, white)
        return if (best != null) "better was ${best.first} (${best.second})"
               else ""
    }

    private fun observeGeneric(labels: List<String>, status: String) {
        for (word in listOf("crash", "crashed", "wrecked", "respawn",
                "checkpoint", "level up", "new record", "eliminated")) {
            if (word in status && word !in lastStatus) {
                val isMistake = word in listOf("crash", "crashed", "wrecked", "eliminated")
                moments += Moment(atSec(), "Event: $word", isMistake, "",
                    if (isMistake) "Slow down before turns/obstacles; " +
                        "brake early, then accelerate out" else "")
            }
        }
        // score / lives / level / position numbers when exposed
        for (key in listOf("score", "points", "lives", "level",
                "position", "rank", "coins")) {
            val m = Regex("$key\\D{0,3}(\\d+)").find(status) ?: continue
            val value = m.groupValues[1].toIntOrNull() ?: continue
            val old = lastNums[key]
            if (old != null && old != value) {
                val worse = (key in listOf("lives", "score", "points") && value < old) ||
                    (key in listOf("position", "rank") && value > old)
                moments += Moment(atSec(), "$key $old -> $value", worse, "",
                    if (worse) "That drop is where the game turned; " +
                        "play safer there next time" else "")
            }
            lastNums[key] = value
        }
    }

    /** Short spoken summary (Tanglish-friendly plain words). */
    fun spokenSummary(): String {
        if (!hasSession()) return "Innum game watch pannala. Game open panni 'game paaru' sollunga."
        val mistakes = moments.filter { it.mistake }
        val sb = StringBuilder()
        if (resultText.isNotBlank()) sb.append("Result: $resultText. ")
        if (mode == "chess" && !boardReadable)
            sb.append("Board screen-la padikka mudiyala, so moves analyse panna mudiyala. ")
        if (mistakes.isEmpty()) {
            sb.append("Periya thappu edhuvum theriyala. ")
            moments.lastOrNull()?.let { sb.append("Last: ${it.text}. ") }
        } else {
            sb.append("${mistakes.size} thappu kandupidichen. ")
            val worst = mistakes.first()
            sb.append("Mukkiyam: ${worst.text}. ")
            if (worst.better.isNotBlank()) sb.append("${worst.better}. ")
            if (worst.lesson.isNotBlank()) sb.append("Lesson: ${worst.lesson}. ")
        }
        sb.append("Full mindmap Command history-la irukku.")
        return sb.toString()
    }

    /** Mindmap-style full analysis for Command history / app. */
    fun mindmap(): List<String> {
        val lines = mutableListOf<String>()
        lines += "🧠 GAME ANALYSIS MINDMAP (${mode})"
        lines += "├─ Result: ${resultText.ifBlank { "not finished / not visible" }}"
        lines += "├─ Duration watched: ${atSec()}s, moments: ${moments.size}"
        if (mode == "chess")
            lines += "├─ Board readable from screen: $boardReadable, moves tracked: $moveNo"
        lines += "├─ Key moments"
        for (m in moments.takeLast(30))
            lines += "│   ├─ [${m.atSec}s] ${m.text}" +
                if (m.better.isNotBlank()) " | ${m.better}" else ""
        val mistakes = moments.filter { it.mistake }
        lines += "├─ Mistakes (${mistakes.size})"
        if (mistakes.isEmpty()) lines += "│   └─ none detected"
        for (m in mistakes) {
            lines += "│   ├─ [${m.atSec}s] ${m.text}"
            if (m.better.isNotBlank()) lines += "│   │   better: ${m.better}"
            if (m.lesson.isNotBlank()) lines += "│   │   lesson: ${m.lesson}"
        }
        val good = moments.filter { "strong" in it.text }
        lines += "├─ Good moves (${good.size})"
        for (m in good) lines += "│   ├─ [${m.atSec}s] ${m.text}"
        lines += "└─ Next game lesson: " + (mistakes.firstOrNull()?.lesson
            ?: "keep same style, watch opponent threats")
        return lines
    }
}
