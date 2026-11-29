package com.blastmind.core

/**
 * A ready-to-show hint: short status line plus one text line per move and the cells of the
 * first move, so the overlay can highlight them on top of the game.
 */
data class Hint(
    val headline: String,
    val steps: List<String>,
    /** Cells of the first move as (column, row), 0-based. */
    val firstMoveCells: List<Pair<Int, Int>>
)

/** Result of one screen reading: either a hint or a human-readable reason why there is none. */
data class HintMessage(val hint: Hint?, val status: String, val debug: String = "")

/**
 * One-process bus between the capture service (background thread) and the overlay (main thread).
 * The services live in the same process, so a simple list of listeners is enough.
 */
object HintBus {
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(HintMessage) -> Unit>()

    @Volatile
    private var last: HintMessage? = null

    fun publish(message: HintMessage) {
        last = message
        for (listener in listeners) listener(message)
    }

    fun subscribe(listener: (HintMessage) -> Unit) {
        listeners.add(listener)
        last?.let(listener)
    }

    fun unsubscribe(listener: (HintMessage) -> Unit) {
        listeners.remove(listener)
    }
}
