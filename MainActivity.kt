package com.blastmind.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.blastmind.capture.ScreenCaptureService
import com.blastmind.overlay.OverlayService
import com.blastmind.vision.BlastPipeline

/**
 * Start screen: asks for the overlay permission and for screen capture once, then hands over
 * to the floating panel. After that the user works inside the game.
 */
class MainActivity : Activity() {

    private val requestOverlay = 4102
    private val requestCapture = 4103

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(40, 40, 40, 40)
            setBackgroundColor(Color.rgb(12, 16, 28))
        }
        val title = TextView(this).apply {
            text = "BLASTMIND"
            textSize = 30f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "Помощник для Block Blast\n\n" +
                "1. Нажмите «Начать» и разрешите показ поверх других приложений\n" +
                "2. Разрешите захват экрана\n" +
                "3. Откройте игру и нажмите «СЧИТАТЬ» в плавающем окне"
            textSize = 14f
            setTextColor(Color.rgb(165, 180, 205))
            gravity = Gravity.CENTER
            setPadding(0, 22, 0, 28)
        }
        val start = Button(this).apply {
            text = "Начать"
            setOnClickListener { startHelper() }
        }
        val stop = Button(this).apply {
            text = "Остановить"
            setOnClickListener { stopHelper() }
        }
        val selfTest = Button(this).apply {
            text = "Проверить на примере"
            setOnClickListener { runSelfTest() }
        }
        root.addView(title)
        root.addView(subtitle)
        root.addView(start)
        root.addView(stop)
        root.addView(selfTest)
        setContentView(root)
    }

    /**
     * Runs the whole recognition chain on a frame bundled with the app: no permissions, no game.
     * If this shows "План: 4 линии", the core, the vision layer and the UI wiring all work, and
     * only the screen capture remains to be checked on the device.
     */
    private fun runSelfTest() {
        Thread {
            val text = try {
                val stream = assets.open("sample_game.jpg")
                val bitmap = BitmapFactory.decodeStream(stream)
                    ?: throw IllegalStateException("встроенный кадр не читается")
                stream.close()
                val result = BlastPipeline().analyze(bitmap)
                bitmap.recycle()
                buildString {
                    append(result.status)
                    val steps = result.hint?.steps
                    if (!steps.isNullOrEmpty()) {
                        append("\n\n")
                        append(steps.joinToString("\n"))
                    }
                    append("\n\n")
                    append(result.debug)
                }
            } catch (error: Exception) {
                "Ошибка: ${error.message}"
            }
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle("Самопроверка на встроенном кадре")
                    .setMessage(text)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }.start()
    }

    private fun startHelper() {
        if (!Settings.canDrawOverlays(this)) {
            startActivityForResult(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                requestOverlay
            )
            return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
    }

    private fun stopHelper() {
        stopService(Intent(this, OverlayService::class.java))
        stopService(Intent(this, ScreenCaptureService::class.java))
        Toast.makeText(this, "Помощник остановлен", Toast.LENGTH_SHORT).show()
    }

    @Deprecated("Deprecated by Android; kept for compatibility with minSdk 26")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            requestOverlay -> {
                if (Settings.canDrawOverlays(this)) startHelper()
                else Toast.makeText(this, "Без этого разрешения окно поверх игры не появится", Toast.LENGTH_LONG).show()
            }
            requestCapture -> {
                if (resultCode == RESULT_OK && data != null) {
                    val service = Intent(this, ScreenCaptureService::class.java).apply {
                        putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                        putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
                    }
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
                    startService(Intent(this, OverlayService::class.java))
                    moveTaskToBack(true)
                } else {
                    Toast.makeText(this, "Без захвата экрана подсказки работать не будут", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
