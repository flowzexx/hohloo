package com.blastmind.overlay

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.blastmind.capture.ScreenCaptureService
import com.blastmind.core.HintBus
import com.blastmind.core.HintMessage
import com.blastmind.vision.ScreenLayout

/**
 * Floating panel with a "read the screen" button, plus a transparent layer that paints the
 * suggested cells over the game board.
 *
 * Both windows are hidden for the moment of the capture: MediaProjection records everything on
 * screen, including our own overlay, and a hint drawn over the board would otherwise be
 * recognised as filled cells.
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var panel: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var ghost: HintOverlayView? = null
    private var ghostParams: WindowManager.LayoutParams? = null
    private var statusView: TextView? = null
    private var stepsView: TextView? = null
    private var debugView: TextView? = null
    private var content: LinearLayout? = null
    private var collapsed = false

    private val handler = Handler(Looper.getMainLooper())
    private val listener: (HintMessage) -> Unit = { message -> handler.post { render(message) } }
    private val captureTimeout = Runnable {
        showPanels()
        toast("Кадр не пришёл — попробуйте ещё раз")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (panel == null) {
            if (!android.provider.Settings.canDrawOverlays(this)) {
                stopSelf()
                return START_NOT_STICKY
            }
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            buildPanel()
            buildGhost()
            HintBus.subscribe(listener)
        }
        return START_STICKY
    }

    private fun buildPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(20, 26, 40), 20f)
            setPadding(14, 10, 14, 14)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "✦ BLASTMIND"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(2, 8, 12, 8)
        }
        val capture = TextView(this).apply {
            text = "СЧИТАТЬ"
            textSize = 13f
            setTextColor(Color.rgb(10, 16, 26))
            background = rounded(Color.rgb(52, 211, 153), 14f)
            setPadding(18, 8, 18, 8)
            setOnClickListener { beginCapture() }
        }
        val collapse = actionText("−") { toggleCollapsed() }
        val close = actionText("×") { stopSelf() }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(capture)
        header.addView(collapse)
        header.addView(close)
        root.addView(header)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(2, 6, 2, 0)
        }
        statusView = TextView(this).apply {
            text = "Откройте игру и нажмите «Считать»"
            textSize = 13f
            setTextColor(Color.WHITE)
        }
        stepsView = TextView(this).apply {
            text = ""
            textSize = 12f
            setTextColor(Color.rgb(190, 205, 230))
            setPadding(0, 6, 0, 0)
        }
        body.addView(statusView)
        body.addView(stepsView)
        debugView = TextView(this).apply {
            text = ""
            textSize = 9f
            setTextColor(Color.rgb(120, 135, 160))
            setPadding(0, 8, 0, 0)
        }
        body.addView(debugView)
        content = body
        root.addView(body)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 220
        }
        panelParams = params
        attachDrag(header, params)
        panel = root
        windowManager.addView(root, params)
    }

    private fun buildGhost() {
        val view = HintOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        ghostParams = params
        ghost = view
        windowManager.addView(view, params)
    }

    private fun render(message: HintMessage) {
        handler.removeCallbacks(captureTimeout)
        statusView?.text = message.status
        val hint = message.hint
        stepsView?.text = hint?.steps?.joinToString("\n") ?: ""
        debugView?.text = message.debug
        if (hint != null) {
            val crop = ScreenLayout.BOARD
            ghost?.showHints(hint.firstMoveCells, crop.left, crop.top, crop.widthFraction, crop.heightFraction)
        } else {
            ghost?.clearHints()
        }
        showPanels()
    }

    private fun beginCapture() {
        val service = ScreenCaptureService.instance
        if (service == null) {
            toast("Сначала запустите захват в приложении BlastMind")
            return
        }
        hidePanels()
        handler.postDelayed({ service.captureOnce() }, 260)
        handler.postDelayed(captureTimeout, 4000)
    }

    private fun hidePanels() {
        panel?.visibility = View.GONE
        ghost?.visibility = View.GONE
    }

    private fun showPanels() {
        panel?.visibility = View.VISIBLE
        ghost?.visibility = View.VISIBLE
    }

    private fun actionText(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 20f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(12, 2, 12, 2)
        setOnClickListener { action() }
    }

    private fun toggleCollapsed() {
        collapsed = !collapsed
        content?.visibility = if (collapsed) View.GONE else View.VISIBLE
        panel?.let { view ->
            val header = view.getChildAt(0) as? LinearLayout
            (header?.getChildAt(2) as? TextView)?.text = if (collapsed) "+" else "−"
        }
    }

    private fun attachDrag(handle: View, layoutParams: WindowManager.LayoutParams) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        handle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = layoutParams.x
                    startY = layoutParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    layoutParams.x = startX + (event.rawX - touchX).toInt()
                    layoutParams.y = startY + (event.rawY - touchY).toInt()
                    panel?.let { windowManager.updateViewLayout(it, layoutParams) }
                    true
                }
                else -> false
            }
        }
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        HintBus.unsubscribe(listener)
        if (::windowManager.isInitialized) {
            panel?.let {
                try {
                    windowManager.removeView(it)
                } catch (ignored: Exception) {
                }
            }
            ghost?.let {
                try {
                    windowManager.removeView(it)
                } catch (ignored: Exception) {
                }
            }
        }
        panel = null
        ghost = null
        super.onDestroy()
    }
}
