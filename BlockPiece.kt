package com.blastmind.core

/**
 * A piece represented by occupied cells relative to its bounding box origin (0,0).
 *
 * Block Blast pieces cannot be rotated by the player, so a piece is stored exactly
 * in the orientation it was drawn/detected in.
 */
data class BlockPiece private constructor(
    val cells: List<Cell>,
    val width: Int,
    val height: Int
) {
    val size: Int get() = cells.size

    /** True when the piece's bounding box is completely filled (e.g. 2x2, 3x3). */
    val isFullRectangle: Boolean get() = cells.size == width * height

    override fun toString(): String = (0 until height).joinToString("\n") { y ->
        (0 until width).joinToString("") { x ->
            if (cells.any { it.x == x && it.y == y }) "#" else "."
        }
    }

    companion object {
        fun of(vararg coordinates: Pair<Int, Int>): BlockPiece {
            require(coordinates.isNotEmpty()) { "A piece must contain at least one cell" }
            require(coordinates.size <= 25) { "A piece cannot contain more than 25 cells" }
            require(coordinates.map { it.first to it.second }.distinct().size == coordinates.size) {
                "Piece coordinates must be unique"
            }
            require(coordinates.all { it.first >= 0 && it.second >= 0 }) {
                "Piece coordinates cannot be negative"
            }
            val minX = coordinates.minOf { it.first }
            val minY = coordinates.minOf { it.second }
            val maxX = coordinates.maxOf { it.first }
            val maxY = coordinates.maxOf { it.second }
            val normalized = coordinates
                .map { Cell(it.first - minX, it.second - minY) }
                .sortedWith(compareBy<Cell> { it.y }.thenBy { it.x })
            return BlockPiece(normalized, maxX - minX + 1, maxY - minY + 1)
        }

        /** Builds a piece from rows of '#' (filled) and '.' (empty), e.g. `fromRows("##.", "##.")`. */
        fun fromRows(vararg lines: String): BlockPiece {
            require(lines.isNotEmpty()) { "A piece must have at least one row" }
            val width = lines[0].length
            require(lines.all { it.length == width }) { "All rows must have the same length" }
            val cells = ArrayList<Cell>()
            lines.forEachIndexed { y, row ->
                row.forEachIndexed { x, ch ->
                    when (ch) {
                        '#' -> cells += Cell(x, y)
                        '.', ' ' -> Unit
                        else -> throw IllegalArgumentException("Unexpected character '$ch'")
                    }
                }
            }
            require(cells.isNotEmpty()) { "A piece must contain at least one cell" }
            return of(*cells.map { it.x to it.y }.toTypedArray())
        }

        /** Builds a piece from a boolean mask; used by the vision layer. */
        fun fromMask(mask: Array<BooleanArray>): BlockPiece {
            val cells = ArrayList<Cell>()
            mask.forEachIndexed { y, row -> row.forEachIndexed { x, on -> if (on) cells += Cell(x, y) } }
            require(cells.isNotEmpty()) { "An empty mask is not a piece" }
            return of(*cells.map { it.x to it.y }.toTypedArray())
        }
    }
}

data class Cell(val x: Int, val y: Int)
