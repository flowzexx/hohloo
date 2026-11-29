package com.blastmind.vision

import com.blastmind.core.Board
import kotlin.math.abs
import kotlin.math.sqrt

/** RGB frame in row-major order. Pixels are 0x00RRGGBB; alpha is ignored. */
data class RgbFrame(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0) { "Frame must have a positive size" }
        require(pixels.size == width * height) { "Pixel buffer does not match ${width}x$height" }
    }

    fun pixel(x: Int, y: Int): Int {
        require(x in 0 until width && y in 0 until height)
        return pixels[y * width + x]
    }
}

/** Normalized crop in [0,1] screen coordinates. */
data class NormalizedRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        require(left >= 0f && top >= 0f && right <= 1f && bottom <= 1f) { "Crop must stay inside the screen" }
        require(right > left && bottom > top) { "Crop must have a positive size" }
    }

    val widthFraction: Float get() = right - left
    val heightFraction: Float get() = bottom - top
}

data class BoardAnalysis(
    val board: Board,
    val confidence: Float,
    val uncertainCells: List<Pair<Int, Int>>,
    val detectedCellSizePx: Pair<Float, Float>,
    /** Colour the analyzer decided is the empty-cell background. */
    val emptyColor: Int = 0
)

data class VisionConfig(
    /**
     * Base distance from the empty-cell colour above which a cell counts as occupied.
     * Block Blast tiles are at least ~90 RGB units away from the empty cell, the two closest
     * classes seen in a real frame were 91 (dark tile) and 245 (light tile).
     */
    val occupiedColorDistance: Float = 48f,
    /** Cells with a luminance range at or below this are considered flat (empty cell panel). */
    val flatLuminanceRange: Float = 4f,
    /** A cell this textured is a 3D tile even if its colour is close to the panel colour. */
    val textureLuminanceRange: Float = 10f,
    /** Cells closer than this to the threshold are reported for user review. */
    val uncertaintyBand: Float = 18f,
    /** Fraction of the cell side sampled in the middle of each cell. */
    val sampleFraction: Float = 0.34f
) {
    init {
        require(occupiedColorDistance > 0f)
        require(uncertaintyBand >= 0f)
        require(sampleFraction in 0.1f..0.8f)
        require(textureLuminanceRange > flatLuminanceRange)
    }
}

/**
 * Board reader for a calibrated 8x8 crop.
 *
 * The classifier does **not** rely on particular colours: it finds the empty-cell panel colour
 * first, then measures every cell against it.
 *
 * Why not a fixed threshold and why not Otsu:
 *  - a real frame (green theme) contains three colour classes — empty panel (35,60,31),
 *    dark tiles (103,102,77) and light tiles (185,200,169). Their distances from the panel are
 *    0 / 91 / 245, so any two-class split (Otsu included) can put the dark tiles with the empty
 *    cells and silently lose 8 occupied cells;
 *  - the panel is the only perfectly flat surface on the board (luminance range ≤ 2 in a real
 *    frame, while every 3D tile shows a bevel with range 10-14). That is what identifies the
 *    empty colour, even when the board is nearly full;
 *  - the occupancy threshold is then anchored to the panel colour, not to the colour spread of
 *    the whole board.
 */
class BoardImageAnalyzer(private val config: VisionConfig = VisionConfig()) {

    fun analyze(frame: RgbFrame, crop: NormalizedRect): BoardAnalysis {
        val left = (crop.left * frame.width).toInt().coerceIn(0, frame.width - 1)
        val top = (crop.top * frame.height).toInt().coerceIn(0, frame.height - 1)
        val right = (crop.right * frame.width).toInt().coerceIn(left + 1, frame.width)
        val bottom = (crop.bottom * frame.height).toInt().coerceIn(top + 1, frame.height)

        val cellW = (right - left).toFloat() / Board.SIZE
        val cellH = (bottom - top).toFloat() / Board.SIZE
        require(cellW >= 3f && cellH >= 3f) { "Board crop is too small to analyze (${cellW}x${cellH} px per cell)" }

        val samples = Array(Board.SIZE) { y ->
            Array(Board.SIZE) { x -> sampleCell(frame, left, top, cellW, cellH, x, y) }
        }

        val flatCells = samples.flatten().filter { it.luminanceRange <= config.flatLuminanceRange }
        val emptyColor = if (flatCells.size >= 4) {
            medianColor(flatCells.map { it.color })
        } else {
            inferBackground(samples)
        }

        val flatDistances = flatCells.map { colorDistance(it.color, emptyColor) }.sorted()
        val panelNoise = if (flatDistances.isEmpty()) 0f else flatDistances[(flatDistances.size * 95) / 100]
        val threshold = (panelNoise * 3f).coerceAtLeast(config.occupiedColorDistance)

        val masks = IntArray(Board.SIZE)
        val uncertain = ArrayList<Pair<Int, Int>>()
        var confidenceSum = 0f

        for (y in 0 until Board.SIZE) {
            for (x in 0 until Board.SIZE) {
                val sample = samples[y][x]
                val distance = colorDistance(sample.color, emptyColor)
                val textured = sample.luminanceRange >= config.textureLuminanceRange
                val occupied = distance >= threshold || (textured && distance > threshold * 0.45f)
                if (occupied) masks[y] = masks[y] or (1 shl x)

                val margin = abs(distance - threshold)
                var cellConfidence = (margin / config.uncertaintyBand.coerceAtLeast(1f)).coerceIn(0f, 1f)
                if (distance < threshold && occupied) cellConfidence = 0.5f
                if (margin <= config.uncertaintyBand) uncertain += x to y
                confidenceSum += cellConfidence
            }
        }

        return BoardAnalysis(
            board = Board.fromMasks(masks),
            confidence = (confidenceSum / Board.CELL_COUNT).coerceIn(0f, 1f),
            uncertainCells = uncertain,
            detectedCellSizePx = cellW to cellH,
            emptyColor = emptyColor
        )
    }

    private class CellSample(val color: Int, val luminanceRange: Int)

    private fun sampleCell(
        frame: RgbFrame, left: Int, top: Int, cellW: Float, cellH: Float, cellX: Int, cellY: Int
    ): CellSample {
        val centerX = left + (cellX + 0.5f) * cellW
        val centerY = top + (cellY + 0.5f) * cellH
        val halfW = (cellW * config.sampleFraction / 2f).coerceAtLeast(1f)
        val halfH = (cellH * config.sampleFraction / 2f).coerceAtLeast(1f)
        val x0 = (centerX - halfW).toInt().coerceIn(0, frame.width - 1)
        val x1 = (centerX + halfW).toInt().coerceIn(x0 + 1, frame.width)
        val y0 = (centerY - halfH).toInt().coerceIn(0, frame.height - 1)
        val y1 = (centerY + halfH).toInt().coerceIn(y0 + 1, frame.height)

        val count = (x1 - x0) * (y1 - y0)
        val rs = IntArray(count)
        val gs = IntArray(count)
        val bs = IntArray(count)
        var index = 0
        var minLum = Int.MAX_VALUE
        var maxLum = Int.MIN_VALUE
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val p = frame.pixel(x, y)
                val r = (p ushr 16) and 255
                val g = (p ushr 8) and 255
                val b = p and 255
                rs[index] = r
                gs[index] = g
                bs[index] = b
                index++
                val lum = (r * 3 + g * 6 + b) / 10
                if (lum < minLum) minLum = lum
                if (lum > maxLum) maxLum = lum
            }
        }
        return CellSample(medianColor(rs, gs, bs), maxLum - minLum)
    }

    private fun medianColor(colors: List<Int>): Int = medianColor(
        IntArray(colors.size) { (colors[it] ushr 16) and 255 },
        IntArray(colors.size) { (colors[it] ushr 8) and 255 },
        IntArray(colors.size) { colors[it] and 255 }
    )

    private fun medianColor(rs: IntArray, gs: IntArray, bs: IntArray): Int {
        val r = median(rs)
        val g = median(gs)
        val b = median(bs)
        return (r shl 16) or (g shl 8) or b
    }

    /** Fallback when nothing looks flat: the most frequent coarse colour bucket. */
    private fun inferBackground(samples: Array<Array<CellSample>>): Int {
        val colors = samples.flatMap { row -> row.map { it.color } }
        val counts = HashMap<Int, Int>()
        colors.forEach { color ->
            val key = bucketKey(color)
            counts[key] = (counts[key] ?: 0) + 1
        }
        val mode = counts.maxByOrNull { it.value }!!.key
        return medianColor(colors.filter { bucketKey(it) == mode })
    }

    private fun bucketKey(color: Int): Int {
        val r = ((color ushr 16) and 255) / 16
        val g = ((color ushr 8) and 255) / 16
        val b = (color and 255) / 16
        return (r shl 8) or (g shl 4) or b
    }

    private fun colorDistance(a: Int, b: Int): Float {
        val dr = ((a ushr 16) and 255) - ((b ushr 16) and 255)
        val dg = ((a ushr 8) and 255) - ((b ushr 8) and 255)
        val db = (a and 255) - (b and 255)
        return sqrt((dr * dr + dg * dg + db * db).toFloat())
    }

    private fun median(values: IntArray): Int {
        if (values.isEmpty()) return 0
        val sorted = values.sortedArray()
        return sorted[sorted.size / 2]
    }
}
