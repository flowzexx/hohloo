package com.blastmind.core

/**
 * Immutable 8x8 board (Block Blast grid size).
 *
 * Bit [x] of `rows[y]` is set when cell (x, y) is occupied, so a whole row fits into an Int.
 * Row-major storage keeps placement and line clearing cheap: clearing a full row is `rows[y] = 0`,
 * clearing a full column is a single mask AND.
 */
class Board private constructor(private val rows: IntArray) {

    fun isOccupied(x: Int, y: Int): Boolean {
        require(x in 0 until SIZE && y in 0 until SIZE) { "Cell ($x, $y) is outside the board" }
        return rows[y] and (1 shl x) != 0
    }

    fun occupiedCount(): Int = rows.sumOf { Integer.bitCount(it) }

    fun emptyCount(): Int = SIZE * SIZE - occupiedCount()

    fun rowMask(y: Int): Int {
        require(y in 0 until SIZE)
        return rows[y]
    }

    fun columnMask(x: Int): Int {
        require(x in 0 until SIZE)
        var mask = 0
        for (y in 0 until SIZE) if (rows[y] and (1 shl x) != 0) mask = mask or (1 shl y)
        return mask
    }

    fun toRows(): List<List<Boolean>> = List(SIZE) { y ->
        List(SIZE) { x -> rows[y] and (1 shl x) != 0 }
    }

    /** 64-bit row-major bitboard: row y occupies bits [y*8, y*8+8). */
    internal fun packed(): Long {
        var value = 0L
        for (y in 0 until SIZE) value = value or (rows[y].toLong() shl (y * SIZE))
        return value
    }

    internal fun canPlace(piece: BlockPiece, originX: Int, originY: Int): Boolean {
        if (originX < 0 || originY < 0 || originX + piece.width > SIZE || originY + piece.height > SIZE) {
            return false
        }
        for (cell in piece.cells) {
            if (rows[originY + cell.y] and (1 shl (originX + cell.x)) != 0) return false
        }
        return true
    }

    /**
     * Places [piece] and clears every full row and column **simultaneously**
     * (the order in which they are cleared must not matter, otherwise a row
     * clear could "break" a column that would also have been full).
     */
    internal fun place(piece: BlockPiece, originX: Int, originY: Int): PlacementResult {
        require(canPlace(piece, originX, originY)) { "Piece does not fit at ($originX, $originY)" }

        val next = IntArray(SIZE)
        for (y in 0 until SIZE) next[y] = rows[y]
        for (cell in piece.cells) {
            val y = originY + cell.y
            next[y] = next[y] or (1 shl (originX + cell.x))
        }

        var fullColumns = FULL_MASK
        for (y in 0 until SIZE) fullColumns = fullColumns and next[y]

        var clearedRows = 0
        for (y in 0 until SIZE) {
            if (next[y] == FULL_MASK) {
                next[y] = 0
                clearedRows++
            } else if (fullColumns != 0) {
                next[y] = next[y] and fullColumns.inv()
            }
        }
        return PlacementResult(Board(next), clearedRows, Integer.bitCount(fullColumns))
    }

    override fun equals(other: Any?): Boolean = other is Board && rows.contentEquals(other.rows)

    override fun hashCode(): Int = rows.contentHashCode()

    override fun toString(): String = toRows().joinToString("\n") { row ->
        row.joinToString("") { if (it) "#" else "." }
    }

    companion object {
        /** Block Blast plays on an 8x8 grid. */
        const val SIZE = 8
        const val CELL_COUNT = SIZE * SIZE
        private const val FULL_MASK = (1 shl SIZE) - 1

        fun empty(): Board = Board(IntArray(SIZE))

        fun fromRows(rows: List<List<Boolean>>): Board {
            require(rows.size == SIZE && rows.all { it.size == SIZE }) {
                "Board must be exactly ${SIZE}x${SIZE}"
            }
            return Board(IntArray(SIZE) { y ->
                var mask = 0
                for (x in 0 until SIZE) if (rows[y][x]) mask = mask or (1 shl x)
                mask
            })
        }

        fun fromMasks(masks: IntArray): Board {
            require(masks.size == SIZE) { "Expected $SIZE row masks" }
            require(masks.all { it ushr SIZE == 0 }) { "Row masks must fit into $SIZE bits" }
            return Board(masks.copyOf())
        }

        fun fromPacked(value: Long): Board = Board(IntArray(SIZE) { y ->
            ((value ushr (y * SIZE)) and FULL_MASK.toLong()).toInt()
        })

        /** Convenience parser for tests and debugging: rows of '#' (occupied) and '.' (empty). */
        fun parse(vararg lines: String): Board {
            require(lines.size == SIZE) { "Expected $SIZE lines, got ${lines.size}" }
            return fromRows(lines.map { line ->
                require(line.length == SIZE) { "Each line must be $SIZE characters: '$line'" }
                line.map { it == '#' }
            })
        }
    }
}

data class PlacementResult(
    val board: Board,
    val clearedRows: Int,
    val clearedColumns: Int
) {
    val linesCleared: Int get() = clearedRows + clearedColumns
}
