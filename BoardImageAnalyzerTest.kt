package com.blastmind.vision

import com.blastmind.core.Board
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardImageAnalyzerTest {

    private fun renderBoard(
        cells: List<List<Boolean>>,
        cellPx: Int = 40,
        emptyColor: Int = 0x1B2438,
        blockColor: Int = 0x8B5CF6
    ): RgbFrame {
        val size = cells.size
        val width = size * cellPx
        val height = size * cellPx
        val pixels = IntArray(width * height) { emptyColor }
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (!cells[y][x]) continue
                for (py in y * cellPx until (y + 1) * cellPx) {
                    for (px in x * cellPx until (x + 1) * cellPx) {
                        pixels[py * width + px] = blockColor
                    }
                }
            }
        }
        return RgbFrame(width, height, pixels)
    }

    private fun emptyCells(): List<List<Boolean>> = List(Board.SIZE) { List(Board.SIZE) { false } }

    @Test
    fun emptyBoardIsReadAsEmpty() {
        val frame = renderBoard(emptyCells())
        val analysis = BoardImageAnalyzer().analyze(frame, NormalizedRect(0f, 0f, 1f, 1f))

        assertEquals(0, analysis.board.occupiedCount())
        assertTrue("empty board should be confident, got ${analysis.confidence}", analysis.confidence > 0.5f)
        assertTrue(analysis.uncertainCells.isEmpty())
    }

    @Test
    fun occupiedCellsAreDetected() {
        val cells = emptyCells().toMutableList().map { it.toMutableList() }
        cells[0][0] = true
        cells[3][5] = true
        cells[7][7] = true
        val frame = renderBoard(cells)

        val analysis = BoardImageAnalyzer().analyze(frame, NormalizedRect(0f, 0f, 1f, 1f))
        val board = analysis.board

        assertTrue(board.isOccupied(0, 0))
        assertTrue(board.isOccupied(5, 3))
        assertTrue(board.isOccupied(7, 7))
        assertEquals(3, board.occupiedCount())
        assertTrue("confidence was ${analysis.confidence}", analysis.confidence > 0.8f)
        val cellSize = analysis.detectedCellSizePx
        assertEquals(40f, cellSize.first, 1f)
        assertEquals(40f, cellSize.second, 1f)
    }

    @Test
    fun themeWithDifferentEmptyColorStillWorks() {
        // A blue-ish theme: the adaptive threshold must not depend on the exact palette.
        val cells = emptyCells().toMutableList().map { it.toMutableList() }
        cells[4][4] = true
        cells[4][5] = true
        val frame = renderBoard(cells, emptyColor = 0x22304F, blockColor = 0xF97316)

        val analysis = BoardImageAnalyzer().analyze(frame, NormalizedRect(0f, 0f, 1f, 1f))
        assertTrue(analysis.board.isOccupied(4, 4))
        assertTrue(analysis.board.isOccupied(5, 4))
        assertEquals(2, analysis.board.occupiedCount())
    }

    @Test
    fun uniformFrameIsTreatedAsEmpty() {
        val size = Board.SIZE * 30
        val frame = RgbFrame(size, size, IntArray(size * size) { 0x1B2438 })
        val analysis = BoardImageAnalyzer().analyze(frame, NormalizedRect(0f, 0f, 1f, 1f))
        assertEquals(0, analysis.board.occupiedCount())
    }

    @Test(expected = IllegalArgumentException::class)
    fun tooSmallCropIsRejected() {
        val frame = RgbFrame(16, 16, IntArray(16 * 16))
        BoardImageAnalyzer().analyze(frame, NormalizedRect(0f, 0f, 1f, 1f))
    }
}
