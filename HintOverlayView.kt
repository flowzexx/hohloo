package com.blastmind.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * Transparent full-screen layer that paints the suggested cells over the game board.
 *
 * The window is created with FLAG_NOT_TOUCHABLE, so taps go straight to the game underneath.
 */
class HintOverlayView(context: Context) : View(context) {

    private var cells: List<Pair<Int, Int>> = emptyList()
    private var boardLeft = 0f
    private var boardTop = 0f
    private var boardWidthFraction = 0f
    private var boardHeightFraction = 0f

    private val fill = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.FILL
        color = 0x554ADE80
    }

    private val stroke = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = 0xFF34D399.toInt()
    }

    fun showHints(
        cells: List<Pair<Int, Int>>,
        left: Float,
        top: Float,
        widthFraction: Float,
        heightFraction: Float
    ) {
        this.cells = cells
        this.boardLeft = left
        this.boardTop = top
        this.boardWidthFraction = widthFraction
        this.boardHeightFraction = heightFraction
        invalidate()
    }

    fun clearHints() {
        cells = emptyList()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (cells.isEmpty() || boardWidthFraction <= 0f || boardHeightFraction <= 0f) return

        val cellWidth = width * boardWidthFraction / 8f
        val cellHeight = height * boardHeightFraction / 8f
        val originX = width * boardLeft
        val originY = height * boardTop
        val radius = cellWidth * 0.2f

        for ((column, row) in cells) {
            val left = originX + column * cellWidth
            val top = originY + row * cellHeight
            val right = left + cellWidth
            val bottom = top + cellHeight
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, fill)
            canvas.drawRoundRect(left + 2f, top + 2f, right - 2f, bottom - 2f, radius, radius, stroke)
        }
    }
}
