package com.blastmind.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlastSolverTest {

    @Test
    fun boardIsEightByEight() {
        assertEquals(8, Board.SIZE)
        assertEquals(64, Board.CELL_COUNT)
    }

    @Test
    fun emptyBoardAcceptsThreeSingleBlocks() {
        val single = BlockPiece.of(0 to 0)
        val solution = BlastSolver().solve(Board.empty(), listOf(single, single, single))

        assertEquals(3, solution.piecesPlaced)
        assertEquals(3, solution.moves.size)
        assertEquals(3, solution.resultingBoard.occupiedCount())
    }

    @Test
    fun completedRowIsCleared() {
        val sevenInARow = Board.parse(
            "#######.",
            "........",
            "........",
            "........",
            "........",
            "........",
            "........",
            "........"
        )
        val result = sevenInARow.place(BlockPiece.of(0 to 0), 7, 0)
        assertEquals(1, result.clearedRows)
        assertEquals(0, result.clearedColumns)
        assertEquals(0, result.board.occupiedCount())
    }

    @Test
    fun rowAndColumnAreClearedSimultaneously() {
        // Column 7 filled in rows 0..6, row 7 filled in columns 0..6:
        // a single block at (7,7) completes both at once.
        val board = Board.parse(
            ".......#",
            ".......#",
            ".......#",
            ".......#",
            ".......#",
            ".......#",
            ".......#",
            "#######."
        )
        val result = board.place(BlockPiece.of(0 to 0), 7, 7)
        assertEquals(1, result.clearedRows)
        assertEquals(1, result.clearedColumns)
        assertEquals(0, result.board.occupiedCount())
    }

    @Test
    fun solverUsesLineClearWhenAvailable() {
        val board = Board.parse(
            "........",
            "........",
            "........",
            "........",
            "........",
            "........",
            "........",
            "#######."
        )
        val single = BlockPiece.of(0 to 0)
        val square = BlockPiece.fromRows("##", "##")
        val bar = BlockPiece.fromRows("#", "#", "#")
        val pieces = listOf(single, square, bar)
        val solution = BlastSolver().solve(board, pieces)

        assertEquals(3, solution.piecesPlaced)
        val first = solution.moves.first()
        assertEquals("the only way to score is to finish row 7", 1, first.linesCleared)
        // whichever piece is used, it has to cover the last empty cell of the row: (7, 7)
        val coversLastCell = pieces[first.pieceIndex].cells.any { it.x + first.x == 7 && it.y + first.y == 7 }
        assertTrue("first move must cover (7,7), was (${first.x},${first.y})", coversLastCell)
    }

    @Test
    fun unplaceablePieceIsReported() {
        // 56 cells occupied, holes only on the main diagonal: a 2x2 cannot fit anywhere.
        val masks = IntArray(Board.SIZE) { y -> ((1 shl Board.SIZE) - 1) and (1 shl y).inv() }
        val board = Board.fromMasks(masks)
        val square = BlockPiece.fromRows("##", "##")
        val solution = BlastSolver().solve(board, listOf(square, BlockPiece.of(0 to 0)))

        assertTrue(solution.unplaceable.contains(0))
        assertTrue("planner still places what it can", solution.piecesPlaced >= 1)
    }

    @Test
    fun plansAreLegalAndCompleteOnRandomBoards() {
        val shapes = listOf(
            BlockPiece.of(0 to 0),
            BlockPiece.fromRows("##"),
            BlockPiece.fromRows("###"),
            BlockPiece.fromRows("#", "#"),
            BlockPiece.fromRows("##", "##"),
            BlockPiece.fromRows("###", "###"),
            BlockPiece.fromRows("##.", "##."),
            BlockPiece.fromRows("#..", "###")
        )
        val random = java.util.Random(20261129)
        var checked = 0
        repeat(60) {
            val masks = IntArray(Board.SIZE) { random.nextInt(1 shl Board.SIZE) }
            val board = Board.fromMasks(masks)
            val pieces = listOf(shapes[random.nextInt(shapes.size)], shapes[random.nextInt(shapes.size)], shapes[random.nextInt(shapes.size)])
            val solution = BlastSolver().solve(board, pieces)

            var current = board
            val usedPieces = HashSet<Int>()
            for (move in solution.moves) {
                val piece = pieces[move.pieceIndex]
                assertTrue("move must be legal", current.canPlace(piece, move.x, move.y))
                current = current.place(piece, move.x, move.y).board
                usedPieces += move.pieceIndex
            }
            assertEquals("no duplicate piece use", usedPieces.size, solution.moves.size)
            assertEquals(solution.resultingBoard.occupiedCount(), current.occupiedCount())
            checked++
        }
        assertEquals(60, checked)
    }

    @Test
    fun solvingIsFastEnoughForAPhone() {
        val pieces = listOf(BlockPiece.of(0 to 0), BlockPiece.of(0 to 0), BlockPiece.of(0 to 0))
        val random = java.util.Random(7)
        var worst = 0L
        repeat(20) {
            val masks = IntArray(Board.SIZE) { random.nextInt(1 shl Board.SIZE) }
            val board = Board.fromMasks(masks)
            val started = System.nanoTime()
            BlastSolver().solve(board, pieces)
            val elapsed = System.nanoTime() - started
            if (elapsed > worst) worst = elapsed
        }
        val worstMs = worst / 1_000_000
        println("worst solve: ${worstMs}ms")
        assertTrue("solver must stay interactive, got ${worstMs}ms", worstMs < 250)
    }
}
