package com.blastmind.vision

import android.graphics.Bitmap
import android.util.Log
import com.blastmind.core.BlastSolver
import com.blastmind.core.Board
import com.blastmind.core.Hint

/**
 * One frame in, one hint out: board recognition + tray recognition + search.
 *
 * Runs off the main thread (the capture service calls it from its worker handler). Every result
 * carries a short diagnostic line: without a device to look at, that line is the only way to tell
 * whether the board was read correctly, the tray was found, or the crop is off.
 */
class BlastPipeline(
    private val boardAnalyzer: BoardImageAnalyzer = BoardImageAnalyzer(),
    private val trayAnalyzer: TrayAnalyzer = TrayAnalyzer(),
    private val solver: BlastSolver = BlastSolver()
) {

    data class Result(val hint: Hint?, val status: String, val debug: String = "", val board: Board? = null)

    fun analyze(
        bitmap: Bitmap,
        boardCrop: NormalizedRect = ScreenLayout.BOARD,
        trayCrop: NormalizedRect = ScreenLayout.TRAY
    ): Result {
        val frame = bitmap.toRgbFrame()

        val boardAnalysis = boardAnalyzer.analyze(frame, boardCrop)
        val boardDebug = "поле ${boardAnalysis.board.occupiedCount()} кл., уверенность " +
            "${(boardAnalysis.confidence * 100).toInt()}%, пустая #" +
            Integer.toHexString(boardAnalysis.emptyColor) +
            ", клетка ${boardAnalysis.detectedCellSizePx.first.toInt()}px" +
            if (boardAnalysis.uncertainCells.isEmpty()) "" else ", спорных ${boardAnalysis.uncertainCells.size}"

        if (boardAnalysis.confidence < 0.45f || boardAnalysis.uncertainCells.size > 8) {
            return log(
                Result(
                    hint = null,
                    status = "Не разобрал поле (уверенность ${(boardAnalysis.confidence * 100).toInt()}%). " +
                        "Проверьте, что доска видна целиком, и нажмите «Считать» ещё раз",
                    debug = boardDebug,
                    board = boardAnalysis.board
                )
            )
        }

        val tray = trayAnalyzer.analyze(frame, trayCrop, boardAnalysis.detectedCellSizePx.first)
        val detected = tray.pieces.mapIndexedNotNull { slot, piece -> piece?.let { slot to it } }
        val trayDebug = "лоток: ${detected.size} фигур (" +
            detected.joinToString("/") { it.second.size.toString() } +
            "), уверенность ${(tray.confidence * 100).toInt()}%, блок ${tray.detectedCellSizePx.toInt()}px"

        if (detected.isEmpty()) {
            return log(
                Result(
                    hint = null,
                    status = "Не вижу фигур в лотке. Сделайте снимок, когда фигуры видны целиком",
                    debug = "$boardDebug | $trayDebug",
                    board = boardAnalysis.board
                )
            )
        }

        val solution = solver.solve(boardAnalysis.board, detected.map { it.second })
        val fullDebug = "$boardDebug | $trayDebug | ходов ${solution.moves.size}, линий " +
            solution.moves.sumOf { it.linesCleared }

        if (solution.moves.isEmpty()) {
            return log(
                Result(
                    hint = null,
                    status = "Ни одна фигура не помещается — похоже, партия закончена",
                    debug = fullDebug,
                    board = boardAnalysis.board
                )
            )
        }

        val steps = solution.moves.mapIndexed { index, move ->
            val slot = detected[move.pieceIndex].first + 1
            val lines = when {
                move.linesCleared == 0 -> ""
                move.linesCleared == 1 -> " · 1 линия"
                else -> " · ${move.linesCleared} линии"
            }
            "${index + 1}. Фигура $slot → столбец ${move.x + 1}, ряд ${move.y + 1}$lines"
        }

        val totalLines = solution.moves.sumOf { it.linesCleared }
        val headline = if (totalLines > 0) {
            "План: $totalLines ${plural(totalLines, "линия", "линии", "линий")} за ${solution.moves.size} " +
                plural(solution.moves.size, "ход", "хода", "ходов")
        } else {
            "План на ${solution.moves.size} ${plural(solution.moves.size, "ход", "хода", "ходов")}"
        }

        val firstMove = solution.moves.first()
        val firstPiece = detected[firstMove.pieceIndex].second
        val cells = firstPiece.cells.map { (it.x + firstMove.x) to (it.y + firstMove.y) }

        return log(
            Result(
                hint = Hint(headline = headline, steps = steps, firstMoveCells = cells),
                status = headline,
                debug = fullDebug,
                board = boardAnalysis.board
            )
        )
    }

    private fun log(result: Result): Result {
        Log.d(TAG, result.debug)
        return result
    }

    private fun Bitmap.toRgbFrame(): RgbFrame {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        for (index in pixels.indices) pixels[index] = pixels[index] and 0xFFFFFF
        return RgbFrame(width, height, pixels)
    }

    private fun plural(count: Int, one: String, few: String, many: String): String {
        val mod10 = count % 10
        val mod100 = count % 100
        return when {
            mod10 == 1 && mod100 != 11 -> one
            mod10 in 2..4 && (mod100 < 12 || mod100 > 14) -> few
            else -> many
        }
    }

    private companion object {
        const val TAG = "BlastMind"
    }
}
