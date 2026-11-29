package com.blastmind.vision

import com.blastmind.core.BlockPiece
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class TrayAnalysis(
    /** One entry per tray slot; null means "no piece detected in this slot". */
    val pieces: List<BlockPiece?>,
    val confidence: Float,
    val uncertainSlots: List<Int>,
    /** Cell size of the pieces as drawn in the tray, in pixels. */
    val detectedCellSizePx: Float
)

data class TrayConfig(
    val slots: Int = 3,
    /** Minimum RGB distance from the tray background for a pixel to count as part of a piece. */
    val colorDistance: Float = 45f,
    /** A cell counts as filled when at least this share of its central area is covered. */
    val minCellFill: Float = 0.5f,
    /** Largest piece side, in cells. */
    val maxSideCells: Int = 5,
    /** Components smaller than this share of one block are treated as noise. */
    val minComponentShare: Float = 0.25f
) {
    init {
        require(slots in 1..5)
        require(maxSideCells in 1..6)
        require(minCellFill in 0.05f..0.95f)
    }
}

/**
 * Reads the three pieces from a calibrated tray crop.
 *
 * Measured on a real Block Blast frame: tray blocks are ~52 px while board cells are ~120 px,
 * so the tray must **not** reuse the board cell size (an earlier version did, filtered every
 * block away as noise and returned nothing). The block size is now derived from the components
 * themselves, which also makes the reader independent of the screen resolution.
 *
 * Pieces are drawn as 3D tiles with a small gap, so neighbouring blocks can either merge into
 * one component or stay separate; both cases are handled by taking the component bounding box
 * and dividing it into square cells.
 */
class TrayAnalyzer(private val config: TrayConfig = TrayConfig()) {

    private class Component(
        val minX: Int,
        val minY: Int,
        val maxX: Int,
        val maxY: Int,
        val pixels: Int
    ) {
        val width: Int get() = maxX - minX + 1
        val height: Int get() = maxY - minY + 1
    }

    /**
     * @param cellSizePx hint from the board analyzer; used only to sanity-check the estimated
     *   block size, never as the tray scale. Pass 0 when unknown.
     */
    fun analyze(frame: RgbFrame, crop: NormalizedRect, cellSizePx: Float = 0f): TrayAnalysis {
        val left = (crop.left * frame.width).toInt().coerceIn(0, frame.width - 1)
        val top = (crop.top * frame.height).toInt().coerceIn(0, frame.height - 1)
        val right = (crop.right * frame.width).toInt().coerceIn(left + 1, frame.width)
        val bottom = (crop.bottom * frame.height).toInt().coerceIn(top + 1, frame.height)
        val width = right - left
        val height = bottom - top
        require(width >= config.slots * 3 && height >= 3) { "Tray crop is too small" }

        val background = inferBackground(frame, left, top, width, height)
        val mask = BooleanArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                mask[y * width + x] = isBlockPixel(frame.pixel(left + x, top + y), background)
            }
        }

        val allComponents = findComponents(mask, width, height, minPixels = 16)
        if (allComponents.isEmpty()) {
            return TrayAnalysis(List(config.slots) { null }, 1f, emptyList(), 0f)
        }

        val blockSide = medianSide(allComponents)
        val minArea = (blockSide * blockSide * config.minComponentShare).roundToInt().coerceAtLeast(16)
        val components = allComponents.filter { it.pixels >= minArea }

        val slotWidth = width.toFloat() / config.slots
        val bySlot = Array(config.slots) { ArrayList<Component>() }
        for (component in components) {
            val centerX = (component.minX + component.maxX) / 2f
            val slot = (centerX / slotWidth).toInt().coerceIn(0, config.slots - 1)
            bySlot[slot] += component
        }

        val pieces = ArrayList<BlockPiece?>(config.slots)
        val uncertain = ArrayList<Int>()
        var confidenceSum = 0f
        var detectedCellSize = 0f
        var detectedSlots = 0

        for (slot in 0 until config.slots) {
            val group = bySlot[slot]
            if (group.isEmpty()) {
                pieces += null
                confidenceSum += 1f
                continue
            }

            var minX = Int.MAX_VALUE
            var minY = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE
            var maxY = Int.MIN_VALUE
            var pixels = 0
            for (component in group) {
                minX = minOf(minX, component.minX)
                minY = minOf(minY, component.minY)
                maxX = maxOf(maxX, component.maxX)
                maxY = maxOf(maxY, component.maxY)
                pixels += component.pixels
            }

            val boxWidth = maxX - minX + 1
            val boxHeight = maxY - minY + 1
            val grid = estimateGrid(boxWidth, boxHeight, blockSide, cellSizePx)
            val rowsCount = grid.first
            val columnsCount = grid.second
            val cellWidth = boxWidth.toFloat() / columnsCount
            val cellHeight = boxHeight.toFloat() / rowsCount

            val cells = Array(rowsCount) { BooleanArray(columnsCount) }
            var filledCells = 0
            for (cellY in 0 until rowsCount) {
                for (cellX in 0 until columnsCount) {
                    val coverage = coverage(
                        mask, width, height,
                        x0 = minX + cellX * cellWidth,
                        y0 = minY + cellY * cellHeight,
                        cellWidth = cellWidth,
                        cellHeight = cellHeight
                    )
                    if (coverage >= config.minCellFill) {
                        cells[cellY][cellX] = true
                        filledCells++
                    }
                }
            }

            val fillRatio = pixels.toFloat() / (boxWidth * boxHeight)
            val slotConfidence = when {
                filledCells == 0 -> 0f
                fillRatio < 0.3f -> 0.4f
                fillRatio > 1.05f -> 0.5f
                else -> 1f
            }
            if (slotConfidence < 0.75f) uncertain += slot

            pieces += if (filledCells == 0) null else BlockPiece.fromMask(cells)
            confidenceSum += slotConfidence
            detectedCellSize += (cellWidth + cellHeight) / 2f
            detectedSlots++
        }

        return TrayAnalysis(
            pieces = pieces,
            confidence = (confidenceSum / config.slots).coerceIn(0f, 1f),
            uncertainSlots = uncertain,
            detectedCellSizePx = if (detectedSlots > 0) detectedCellSize / detectedSlots else blockSide
        )
    }

    /**
     * Typical block side, taken as the median of the components' shorter sides.
     * A single thin shadow (a 47x46 outline with only 92 lit pixels) used to drag a plain
     * `min` down and make a 1x4 piece read as 1x5, so the median is used instead.
     */
    private fun medianSide(components: List<Component>): Float {
        val sides = components.map { minOf(it.width, it.height) }.sorted()
        return sides[sides.size / 2].toFloat()
    }

    /**
     * Splits a piece bounding box into square cells.
     *
     * The primary estimate divides the box by the observed block size; the fallback searches
     * small grids and keeps the one whose cells are closest to square (used when a piece merges
     * into a single component and the observed block size is therefore a multiple of a cell).
     */
    private fun estimateGrid(
        boxWidth: Int,
        boxHeight: Int,
        blockSide: Float,
        hint: Float
    ): Pair<Int, Int> {
        val byBlock = run {
            val columns = (boxWidth / blockSide).roundToInt().coerceIn(1, config.maxSideCells)
            val rows = (boxHeight / blockSide).roundToInt().coerceIn(1, config.maxSideCells)
            rows to columns
        }
        val cellWidth = boxWidth.toFloat() / byBlock.second
        val cellHeight = boxHeight.toFloat() / byBlock.first
        val error = maxOf(abs(cellWidth - cellHeight), abs(cellWidth - blockSide))
        if (error <= blockSide * 0.45f) return byBlock

        var bestRows = 1
        var bestColumns = 1
        var bestScore = Float.MAX_VALUE
        for (rows in 1..config.maxSideCells) {
            for (columns in 1..config.maxSideCells) {
                if (rows * columns > 25) continue
                val w = boxWidth.toFloat() / columns
                val h = boxHeight.toFloat() / rows
                var score = abs(w - h)
                if (hint > 0f) score += abs((w + h) / 2f - hint) * 0.05f
                if (score < bestScore) {
                    bestScore = score
                    bestRows = rows
                    bestColumns = columns
                }
            }
        }
        return bestRows to bestColumns
    }

    private fun coverage(
        mask: BooleanArray, width: Int, height: Int,
        x0: Float, y0: Float, cellWidth: Float, cellHeight: Float
    ): Float {
        val inset = 0.18f
        val startX = (x0 + cellWidth * inset).roundToInt().coerceIn(0, width - 1)
        val endX = (x0 + cellWidth * (1 - inset)).roundToInt().coerceIn(startX + 1, width)
        val startY = (y0 + cellHeight * inset).roundToInt().coerceIn(0, height - 1)
        val endY = (y0 + cellHeight * (1 - inset)).roundToInt().coerceIn(startY + 1, height)

        var total = 0
        var filled = 0
        for (y in startY until endY) {
            for (x in startX until endX) {
                total++
                if (mask[y * width + x]) filled++
            }
        }
        return if (total == 0) 0f else filled.toFloat() / total
    }

    private fun findComponents(mask: BooleanArray, width: Int, height: Int, minPixels: Int): List<Component> {
        val visited = BooleanArray(mask.size)
        val stack = IntArray(mask.size)
        val result = ArrayList<Component>()

        for (start in mask.indices) {
            if (!mask[start] || visited[start]) continue
            var sp = 0
            stack[sp++] = start
            visited[start] = true
            var pixels = 0
            var minX = Int.MAX_VALUE
            var minY = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE
            var maxY = Int.MIN_VALUE

            while (sp > 0) {
                val cell = stack[--sp]
                val x = cell % width
                val y = cell / width
                pixels++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y

                if (x > 0) {
                    val next = cell - 1
                    if (mask[next] && !visited[next]) { visited[next] = true; stack[sp++] = next }
                }
                if (x < width - 1) {
                    val next = cell + 1
                    if (mask[next] && !visited[next]) { visited[next] = true; stack[sp++] = next }
                }
                if (y > 0) {
                    val next = cell - width
                    if (mask[next] && !visited[next]) { visited[next] = true; stack[sp++] = next }
                }
                if (y < height - 1) {
                    val next = cell + width
                    if (mask[next] && !visited[next]) { visited[next] = true; stack[sp++] = next }
                }
            }

            if (pixels >= minPixels) result += Component(minX, minY, maxX, maxY, pixels)
        }
        return result
    }

    private fun isBlockPixel(color: Int, background: Int): Boolean {
        val dr = ((color ushr 16) and 255) - ((background ushr 16) and 255)
        val dg = ((color ushr 8) and 255) - ((background ushr 8) and 255)
        val db = (color and 255) - (background and 255)
        val distance = sqrt((dr * dr + dg * dg + db * db).toFloat())
        if (distance < config.colorDistance) return false
        val maxChannel = maxOf((color ushr 16) and 255, (color ushr 8) and 255, color and 255)
        val minChannel = minOf((color ushr 16) and 255, (color ushr 8) and 255, color and 255)
        val backgroundLuma = (((background ushr 16) and 255) * 3 + ((background ushr 8) and 255) * 6 + (background and 255)) / 10
        val luma = (((color ushr 16) and 255) * 3 + ((color ushr 8) and 255) * 6 + (color and 255)) / 10
        return maxChannel - minChannel > 25 || luma > backgroundLuma + 45
    }

    private fun inferBackground(frame: RgbFrame, left: Int, top: Int, width: Int, height: Int): Int {
        val counts = HashMap<Int, Int>()
        val step = maxOf(1, minOf(width, height) / 40)
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val p = frame.pixel(left + x, top + y)
                val key = (((p ushr 16) and 255) / 12 shl 8) or (((p ushr 8) and 255) / 12 shl 4) or ((p and 255) / 12)
                counts[key] = (counts[key] ?: 0) + 1
                x += step
            }
            y += step
        }
        val mode = counts.maxByOrNull { it.value }?.key ?: 0
        var r = 0
        var g = 0
        var b = 0
        var samples = 0
        y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val p = frame.pixel(left + x, top + y)
                val key = (((p ushr 16) and 255) / 12 shl 8) or (((p ushr 8) and 255) / 12 shl 4) or ((p and 255) / 12)
                if (key == mode) {
                    r += (p ushr 16) and 255
                    g += (p ushr 8) and 255
                    b += p and 255
                    samples++
                }
                x += step
            }
            y += step
        }
        if (samples == 0) return 0
        return ((r / samples) shl 16) or ((g / samples) shl 8) or (b / samples)
    }
}
