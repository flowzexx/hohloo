package com.blastmind.vision

import com.blastmind.core.BlastSolver
import com.blastmind.core.Board
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.imageio.ImageIO

/**
 * End-to-end checks against a real 1080x2340 Block Blast frame (green theme).
 *
 * The frame is the only ground truth available: it proves that the classifier works on real
 * bevels, JPEG noise and two different tile colours, and it pins the tray geometry.
 */
class RealFrameTest {

    private fun loadFrame(name: String = "sample_game.jpg"): RgbFrame {
        val stream = javaClass.classLoader!!.getResourceAsStream(name)
        assertNotNull("test fixture $name is missing", stream)
        val image = ImageIO.read(stream)
        assertNotNull("cannot decode $name", image)
        val width = image.width
        val height = image.height
        val pixels = IntArray(width * height)
        image.getRGB(0, 0, width, height, pixels, 0, width)
        for (i in pixels.indices) pixels[i] = pixels[i] and 0xFFFFFF
        return RgbFrame(width, height, pixels)
    }

    /** Recolours the frame through HSV, imitating another visual theme. */
    private fun repaint(frame: RgbFrame, hueShiftDegrees: Float, saturationScale: Float, valueScale: Float): RgbFrame {
        val out = IntArray(frame.pixels.size)
        for (i in frame.pixels.indices) {
            val p = frame.pixels[i]
            val r = (p ushr 16 and 255) / 255f
            val g = (p ushr 8 and 255) / 255f
            val b = (p and 255) / 255f

            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            val delta = max - min
            var h = when {
                delta == 0f -> 0f
                max == r -> 60f * (((g - b) / delta) % 6f)
                max == g -> 60f * (((b - r) / delta) + 2f)
                else -> 60f * (((r - g) / delta) + 4f)
            }
            h = (h + hueShiftDegrees + 360f) % 360f
            val s = (if (max == 0f) 0f else delta / max) * saturationScale
            val v = max * valueScale

            val c = v * s
            val x = c * (1 - kotlin.math.abs((h / 60f) % 2f - 1f))
            val m = v - c
            val (r2, g2, b2) = when {
                h < 60f -> Triple(c, x, 0f)
                h < 120f -> Triple(x, c, 0f)
                h < 180f -> Triple(0f, c, x)
                h < 240f -> Triple(0f, x, c)
                h < 300f -> Triple(x, 0f, c)
                else -> Triple(c, 0f, x)
            }
            val rr = ((r2 + m) * 255f).toInt().coerceIn(0, 255)
            val gg = ((g2 + m) * 255f).toInt().coerceIn(0, 255)
            val bb = ((b2 + m) * 255f).toInt().coerceIn(0, 255)
            out[i] = (rr shl 16) or (gg shl 8) or bb
        }
        return RgbFrame(frame.width, frame.height, out)
    }

    private val boardCrop = NormalizedRect(0.0611f, 0.2376f, 0.95f, 0.6479f)
    private val trayCrop = NormalizedRect(0f, 0.719f, 1f, 0.810f)

    private fun expectedBoard() = Board.parse(
        ".##..##.",
        "##.....#",
        "##.####.",
        "#..###.#",
        "##.###.#",
        "######.#",
        ".....#.#",
        "######.#"
    )

    @Test
    fun readsTheRealBoard() {
        val frame = loadFrame()
        val analysis = BoardImageAnalyzer().analyze(frame, boardCrop)
        println("board confidence=${analysis.confidence} emptyColor=${Integer.toHexString(analysis.emptyColor)}")
        assertEquals(expectedBoard(), analysis.board)
        assertTrue("confidence ${analysis.confidence}", analysis.confidence > 0.75f)
        assertEquals(120f, analysis.detectedCellSizePx.first, 4f)
    }

    @Test
    fun readsTheRealTray() {
        val frame = loadFrame()
        val analysis = TrayAnalyzer().analyze(frame, trayCrop)

        val pieces = analysis.pieces
        assertEquals(3, pieces.size)
        val first = pieces[0]
        val second = pieces[1]
        val third = pieces[2]
        assertNotNull("left piece", first)
        assertNotNull("middle piece", second)
        assertNotNull("right piece", third)

        assertEquals(4, first!!.size)
        assertEquals(1, first.width)
        assertEquals(4, first.height)

        assertEquals(5, second!!.size)
        assertEquals(5, second.width)
        assertEquals(1, second.height)

        assertEquals(4, third!!.size)
        assertEquals(2, third.width)
        assertEquals(3, third.height)
        assertTrue("tray cell size ${analysis.detectedCellSizePx}", analysis.detectedCellSizePx in 40f..65f)
    }

    @Test
    fun boardSurvivesAThemeChange() {
        val frame = loadFrame()
        val baseline = BoardImageAnalyzer().analyze(frame, boardCrop).board

        // A blue-ish theme and a warmer, darker theme: colours change, geometry does not.
        val variants = listOf(
            repaint(frame, hueShiftDegrees = 140f, saturationScale = 0.9f, valueScale = 0.95f),
            repaint(frame, hueShiftDegrees = -80f, saturationScale = 1.2f, valueScale = 0.75f)
        )
        variants.forEachIndexed { index, variant ->
            val board = BoardImageAnalyzer().analyze(variant, boardCrop).board
            assertEquals("theme variant #$index", baseline, board)
        }
    }

    @Test
    fun traySurvivesAThemeChange() {
        val frame = loadFrame()
        val baseline = TrayAnalyzer().analyze(frame, trayCrop).pieces.map { it?.size }
        val variant = repaint(frame, hueShiftDegrees = 120f, saturationScale = 1.1f, valueScale = 0.9f)
        val shapes = TrayAnalyzer().analyze(variant, trayCrop).pieces.map { it?.size }
        assertEquals(baseline, shapes)
    }

    @Test
    fun solverGivesAPlanForTheRealPosition() {
        val frame = loadFrame()
        val board = BoardImageAnalyzer().analyze(frame, boardCrop).board
        val pieces = TrayAnalyzer().analyze(frame, trayCrop).pieces.mapNotNull { it }
        val solution = BlastSolver().solve(board, pieces)

        println("real position plan: " + solution.moves.joinToString { "piece=${it.pieceIndex} x=${it.x} y=${it.y} lines=${it.linesCleared}" })
        assertEquals(pieces.size, solution.moves.size)

        var current = board
        for (move in solution.moves) {
            assertTrue(current.canPlace(pieces[move.pieceIndex], move.x, move.y))
            current = current.place(pieces[move.pieceIndex], move.x, move.y).board
        }
        assertEquals(solution.resultingBoard.occupiedCount(), current.occupiedCount())
    }
}
