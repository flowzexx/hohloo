package com.blastmind.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrayAnalyzerTest {

    private val cellPx = 30
    private val slotPx = 200
    private val frameHeight = 160
    private val background = 0x101828

    private class PieceShape(val rows: List<String>, val color: Int)

    private fun renderTray(shapes: List<PieceShape?>): RgbFrame {
        val width = slotPx * 3
        val pixels = IntArray(width * frameHeight) { background }
        shapes.forEachIndexed { slot, shape ->
            if (shape == null) return@forEachIndexed
            val height = shape.rows.size
            val columns = shape.rows[0].length
            val pieceWidth = columns * cellPx
            val pieceHeight = height * cellPx
            val originX = slot * slotPx + (slotPx - pieceWidth) / 2
            val originY = (frameHeight - pieceHeight) / 2
            shape.rows.forEachIndexed { y, row ->
                row.forEachIndexed { x, ch ->
                    if (ch != '#') return@forEachIndexed
                    for (py in originY + y * cellPx + 1 until originY + (y + 1) * cellPx - 1) {
                        for (px in originX + x * cellPx + 1 until originX + (x + 1) * cellPx - 1) {
                            pixels[py * width + px] = shape.color
                        }
                    }
                }
            }
        }
        return RgbFrame(width, frameHeight, pixels)
    }

    @Test
    fun readsThreePiecesFromTheTray() {
        val frame = renderTray(
            listOf(
                PieceShape(listOf("###", "###", "###"), 0x3B82F6),
                PieceShape(listOf("###"), 0x22C55E),
                PieceShape(listOf("#.", "##"), 0xF59E0B)
            )
        )

        val analysis = TrayAnalyzer().analyze(frame, NormalizedRect(0f, 0f, 1f, 1f), cellPx.toFloat())

        assertEquals(3, analysis.pieces.size)
        val square = analysis.pieces[0]!!
        assertEquals(9, square.size)
        assertEquals(3, square.width)
        assertEquals(3, square.height)

        val line = analysis.pieces[1]!!
        assertEquals(3, line.size)
        assertEquals(3, line.width)
        assertEquals(1, line.height)

        val corner = analysis.pieces[2]!!
        assertEquals(3, corner.size)
        assertEquals(2, corner.width)
        assertEquals(2, corner.height)
        assertTrue("confidence was ${analysis.confidence}", analysis.confidence > 0.7f)
    }

    @Test
    fun emptyTrayHasNoPieces() {
        val frame = renderTray(listOf(null, null, null))
        val analysis = TrayAnalyzer().analyze(frame, NormalizedRect(0f, 0f, 1f, 1f), cellPx.toFloat())

        assertEquals(3, analysis.pieces.size)
        assertNull(analysis.pieces[0])
        assertNull(analysis.pieces[1])
        assertNull(analysis.pieces[2])
    }

    @Test
    fun singleBlockIsDetectedAsOneCell() {
        val frame = renderTray(listOf(PieceShape(listOf("#"), 0xEF4444), null, null))
        val analysis = TrayAnalyzer().analyze(frame, NormalizedRect(0f, 0f, 1f, 1f), cellPx.toFloat())

        val piece = analysis.pieces[0]!!
        assertEquals(1, piece.size)
        assertEquals(1, piece.width)
        assertEquals(1, piece.height)
    }
}
