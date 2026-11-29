package com.blastmind.core

/**
 * Beam search over every ordering and placement of the pieces currently in the tray.
 *
 * The search works on a `Long` bitboard (row y occupies bits [y*8, y*8+8)), so expanding a
 * node does not allocate a board object — this is what keeps a full three-piece lookahead
 * inside one frame budget on a phone.
 *
 * Why not full brute force: three 5-cell pieces on an 8x8 board give hundreds of thousands of
 * placement sequences. Full enumeration takes seconds on a phone and blocks the UI. The beam
 * keeps the [Config.beamWidth] most promising positions per level.
 *
 * Identical pieces in a tray are interchangeable, so only the first unused copy of each shape
 * is expanded — this alone removes 6x redundant work for a tray of three single blocks.
 *
 * Evaluation favours: more free cells, one contiguous free area, few enclosed "holes", few
 * isolated single cells, intact empty rows/columns; it penalises splitting the occupied mass
 * into disconnected islands, which are hard to clear later.
 */
class BlastSolver(private val config: Config = Config()) {

    data class Config(
        val beamWidth: Int = 120,
        val prefilterLimit: Int = 800,
        /** Points per number of simultaneously cleared lines (index = line count). */
        val clearPoints: IntArray = intArrayOf(0, 65, 150, 250, 380, 540, 740, 980, 1260),
        val emptyWeight: Int = 10,
        val emptyRegionPenalty: Int = 30,
        val deadCellPenalty: Int = 14,
        val lonelyCellPenalty: Int = 5,
        val emptyLaneBonus: Int = 2,
        val filledRegionPenalty: Int = 20
    ) {
        init {
            require(beamWidth in 1..4096) { "beamWidth must be positive" }
            require(prefilterLimit >= beamWidth) { "prefilterLimit must be >= beamWidth" }
            require(clearPoints.size >= Board.SIZE + 1) { "clearPoints must cover up to ${Board.SIZE} lines" }
        }
    }

    data class Move(
        val pieceIndex: Int,
        val x: Int,
        val y: Int,
        val linesCleared: Int,
        val rowsCleared: Int,
        val columnsCleared: Int
    )

    data class Solution(
        val moves: List<Move>,
        val score: Long,
        val piecesPlaced: Int,
        val resultingBoard: Board,
        /** Indices of pieces that cannot be placed on the initial board at all. */
        val unplaceable: List<Int> = emptyList()
    )

    private class Node(
        val packed: Long,
        val usedMask: Int,
        val gain: Int,
        val filled: Int,
        val parent: Node?,
        val move: Move?
    ) {
        var score: Int = 0
        val depth: Int = if (parent == null) 0 else parent.depth + 1
    }

    private val rowsScratch = IntArray(Board.SIZE)
    private val visitedScratch = IntArray(Board.SIZE)
    private val stackScratch = IntArray(Board.CELL_COUNT)

    fun solve(board: Board, pieces: List<BlockPiece>): Solution {
        require(pieces.size in 1..3) { "Provide one to three pieces, got ${pieces.size}" }

        val start = board.packed()
        val unplaceable = pieces.indices.filter { !hasAnyPlacement(start, pieces[it]) }

        var frontier = listOf(Node(start, 0, 0, java.lang.Long.bitCount(start), null, null))

        for (level in pieces.indices) {
            val seen = HashMap<Long, ArrayList<Node>>()
            val children = ArrayList<Node>(frontier.size * 48)

            for (node in frontier) {
                for (pieceIndex in pieces.indices) {
                    if (node.usedMask and (1 shl pieceIndex) != 0) continue
                    if (isRedundantTwin(pieces, pieceIndex, node.usedMask)) continue
                    val piece = pieces[pieceIndex]

                    for (y in 0..Board.SIZE - piece.height) {
                        for (x in 0..Board.SIZE - piece.width) {
                            val mask = placementMask(piece, x, y)
                            if (node.packed and mask != 0L) continue

                            val placed = node.packed or mask
                            val cleared = clearLines(placed)
                            val usedMask = node.usedMask or (1 shl pieceIndex)

                            val hash = mix(cleared.board, usedMask)
                            val bucket = seen.getOrPut(hash) { ArrayList(1) }
                            if (bucket.any { it.packed == cleared.board && it.usedMask == usedMask }) continue

                            val clearedRows = cleared.rows
                            val clearedColumns = cleared.columns
                            val clearedCells = clearedRows * Board.SIZE + clearedColumns * Board.SIZE -
                                clearedRows * clearedColumns

                            val move = Move(
                                pieceIndex = pieceIndex,
                                x = x,
                                y = y,
                                linesCleared = clearedRows + clearedColumns,
                                rowsCleared = clearedRows,
                                columnsCleared = clearedColumns
                            )
                            val child = Node(
                                packed = cleared.board,
                                usedMask = usedMask,
                                gain = node.gain + config.clearPoints[
                                    (clearedRows + clearedColumns).coerceAtMost(config.clearPoints.size - 1)
                                ],
                                filled = node.filled + piece.size - clearedCells,
                                parent = node,
                                move = move
                            )
                            bucket += child
                            children += child
                        }
                    }
                }
            }

            if (children.isEmpty()) break

            val candidates = if (children.size > config.prefilterLimit) {
                children.sortByDescending { it.gain - it.filled }
                children.subList(0, config.prefilterLimit)
            } else {
                children
            }

            for (candidate in candidates) {
                candidate.score = candidate.gain + evaluate(candidate.packed)
            }
            candidates.sortByDescending { it.score }
            frontier = candidates.subList(0, minOf(config.beamWidth, candidates.size)).toList()
        }

        val best = frontier
            .filter { it.depth == pieces.size }
            .maxByOrNull { it.score }
            ?: frontier.maxByOrNull { it.score }
            ?: return Solution(emptyList(), evaluate(start).toLong(), 0, board, unplaceable)

        val moves = ArrayList<Move>(best.depth)
        var cursor: Node? = best
        while (cursor != null) {
            val move = cursor.move ?: break
            moves += move
            cursor = cursor.parent
        }
        moves.reverse()

        return Solution(
            moves = moves,
            score = best.score.toLong(),
            piecesPlaced = moves.size,
            resultingBoard = Board.fromPacked(best.packed),
            unplaceable = unplaceable
        )
    }

    /** Heuristic value of a resting position. */
    fun evaluate(board: Board): Int = evaluate(board.packed())

    private fun evaluate(packed: Long): Int {
        val full = (1 shl Board.SIZE) - 1
        for (y in 0 until Board.SIZE) {
            rowsScratch[y] = ((packed ushr (y * Board.SIZE)) and full.toLong()).toInt()
        }

        var empty = 0
        for (y in 0 until Board.SIZE) empty += Integer.bitCount(rowsScratch[y].inv() and full)
        if (empty == 0) return DEAD_BOARD

        for (y in 0 until Board.SIZE) visitedScratch[y] = 0

        var emptyRegions = 0
        var filledRegions = 0
        var deadCells = 0
        var lonelyCells = 0

        for (start in 0 until Board.CELL_COUNT) {
            val startY = start shr 3
            val startX = start and 7
            if (visitedScratch[startY] and (1 shl startX) != 0) continue

            val occupied = rowsScratch[startY] and (1 shl startX) != 0
            if (occupied) filledRegions++ else emptyRegions++

            var sp = 0
            stackScratch[sp++] = start
            visitedScratch[startY] = visitedScratch[startY] or (1 shl startX)

            while (sp > 0) {
                val cell = stackScratch[--sp]
                val y = cell shr 3
                val x = cell and 7
                var neighbours = 0

                if (y > 0) {
                    val bit = 1 shl x
                    if ((rowsScratch[y - 1] and bit != 0) == occupied) {
                        neighbours++
                        if (visitedScratch[y - 1] and bit == 0) {
                            visitedScratch[y - 1] = visitedScratch[y - 1] or bit
                            stackScratch[sp++] = cell - 8
                        }
                    }
                }
                if (y < Board.SIZE - 1) {
                    val bit = 1 shl x
                    if ((rowsScratch[y + 1] and bit != 0) == occupied) {
                        neighbours++
                        if (visitedScratch[y + 1] and bit == 0) {
                            visitedScratch[y + 1] = visitedScratch[y + 1] or bit
                            stackScratch[sp++] = cell + 8
                        }
                    }
                }
                if (x > 0) {
                    val bit = 1 shl (x - 1)
                    if ((rowsScratch[y] and bit != 0) == occupied) {
                        neighbours++
                        if (visitedScratch[y] and bit == 0) {
                            visitedScratch[y] = visitedScratch[y] or bit
                            stackScratch[sp++] = cell - 1
                        }
                    }
                }
                if (x < Board.SIZE - 1) {
                    val bit = 1 shl (x + 1)
                    if ((rowsScratch[y] and bit != 0) == occupied) {
                        neighbours++
                        if (visitedScratch[y] and bit == 0) {
                            visitedScratch[y] = visitedScratch[y] or bit
                            stackScratch[sp++] = cell + 1
                        }
                    }
                }

                if (!occupied) {
                    if (neighbours == 0) deadCells++ else if (neighbours == 1) lonelyCells++
                }
            }
        }

        var emptyLanes = 0
        for (y in 0 until Board.SIZE) if (rowsScratch[y] == 0) emptyLanes++
        for (x in 0 until Board.SIZE) {
            var columnEmpty = true
            for (y in 0 until Board.SIZE) {
                if (rowsScratch[y] and (1 shl x) != 0) {
                    columnEmpty = false
                    break
                }
            }
            if (columnEmpty) emptyLanes++
        }

        return config.emptyWeight * empty +
            config.emptyRegionPenalty * (emptyRegions - 1) +
            config.deadCellPenalty * deadCells +
            config.lonelyCellPenalty * lonelyCells +
            config.emptyLaneBonus * emptyLanes +
            config.filledRegionPenalty * (filledRegions - 1)
    }

    private fun placementMask(piece: BlockPiece, originX: Int, originY: Int): Long {
        var mask = 0L
        for (cell in piece.cells) {
            mask = mask or (1L shl ((originY + cell.y) * Board.SIZE + (originX + cell.x)))
        }
        return mask
    }

    private class ClearResult(val board: Long, val rows: Int, val columns: Int)

    /** Clears every full row and column of [packed] simultaneously. */
    private fun clearLines(packed: Long): ClearResult {
        var fullColumns = (1 shl Board.SIZE) - 1
        for (y in 0 until Board.SIZE) {
            fullColumns = fullColumns and ((packed ushr (y * Board.SIZE)) and 0xFF).toInt()
        }

        var board = packed
        var clearedRows = 0
        for (y in 0 until Board.SIZE) {
            val row = ((packed ushr (y * Board.SIZE)) and 0xFF).toInt()
            if (row == 0xFF) {
                board = board and (0xFFL shl (y * Board.SIZE)).inv()
                clearedRows++
            }
        }
        var clearedColumns = 0
        if (fullColumns != 0) {
            for (x in 0 until Board.SIZE) {
                if (fullColumns and (1 shl x) == 0) continue
                clearedColumns++
                for (y in 0 until Board.SIZE) {
                    board = board and (1L shl (y * Board.SIZE + x)).inv()
                }
            }
        }
        return ClearResult(board, clearedRows, clearedColumns)
    }

    private fun hasAnyPlacement(packed: Long, piece: BlockPiece): Boolean {
        for (y in 0..Board.SIZE - piece.height) {
            for (x in 0..Board.SIZE - piece.width) {
                if (packed and placementMask(piece, x, y) == 0L) return true
            }
        }
        return false
    }

    /** True when an identical, still-unused piece with a lower index exists. */
    private fun isRedundantTwin(pieces: List<BlockPiece>, index: Int, usedMask: Int): Boolean {
        for (j in 0 until index) {
            if (usedMask and (1 shl j) != 0) continue
            if (pieces[j] == pieces[index]) return true
        }
        return false
    }

    private fun mix(board: Long, usedMask: Int): Long {
        var h = board xor (usedMask.toLong() * -0x61c8864680b583ebL)
        h = h xor (h ushr 33)
        h *= -0xae502812aa7333L
        h = h xor (h ushr 29)
        return h
    }

    private companion object {
        const val DEAD_BOARD = -100_000
    }
}
