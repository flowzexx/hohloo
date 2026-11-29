package com.blastmind.vision

/**
 * Where the board and the piece tray sit on the screen.
 *
 * The fractions were measured on a real 1080x2340 Block Blast frame:
 * board (66, 556) - (1026, 1516), tray 1682..1895. They are stored as fractions of the screen,
 * so they survive a different capture resolution but assume the same game layout.
 *
 * When the layout is wrong the analyzer reports low confidence instead of guessing — see
 * [BoardImageAnalyzer.analyze]. A drag-to-calibrate screen is the next step.
 */
object ScreenLayout {
    val BOARD = NormalizedRect(0.0611f, 0.2376f, 0.9500f, 0.6479f)
    val TRAY = NormalizedRect(0.0000f, 0.7190f, 1.0000f, 0.8100f)
}
