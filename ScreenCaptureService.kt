package com.blastmind.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import com.blastmind.core.HintBus
import com.blastmind.core.HintMessage
import com.blastmind.vision.BlastPipeline

/**
 * Keeps a MediaProjection alive for as long as the helper is running and grabs a frame on demand.
 *
 * Android 14+ gives out a single-use projection token, so asking for consent on every capture is
 * not an option: consent is requested once when the user starts the helper, and the projection
 * stays open. Frames are only analysed when [captureOnce] is called.
 */
class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null
    private var screenWidth = 0
    private var screenHeight = 0

    @Volatile
    private var capturePending = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (imageReader != null) return START_STICKY

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode == 0 || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, buildNotification())
        startProjection(resultCode, resultData)
        instance = this
        return START_STICKY
    }

    private fun startProjection(resultCode: Int, resultData: Intent) {
        try {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
            val density = metrics.densityDpi

            val thread = HandlerThread("BlastMindCapture").apply { start() }
            worker = thread
            val threadHandler = Handler(thread.looper)
            handler = threadHandler

            imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2).apply {
                setOnImageAvailableListener({ reader -> onFrameAvailable(reader) }, threadHandler)
            }

            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mediaProjection = manager.getMediaProjection(resultCode, resultData)
            projection = mediaProjection
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            }, threadHandler)

            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "BlastMindScreen",
                screenWidth,
                screenHeight,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface,
                null,
                threadHandler
            )
        } catch (error: Exception) {
            stopSelf()
        }
    }

    /** Asks for one frame; the result is delivered through [HintBus]. */
    fun captureOnce() {
        val reader = imageReader
        if (reader == null) {
            HintBus.publish(HintMessage(null, "Захват экрана не запущен"))
            return
        }
        capturePending = true
        // A static screen may not produce a new frame, so try the buffered one first.
        val buffered = try {
            reader.acquireLatestImage()
        } catch (error: Exception) {
            null
        }
        if (buffered != null) {
            capturePending = false
            val target = handler
            if (target != null) target.post { processFrame(buffered) } else processFrame(buffered)
        }
    }

    private fun onFrameAvailable(reader: ImageReader) {
        if (!capturePending) {
            try {
                reader.acquireLatestImage()?.close()
            } catch (error: Exception) {
                // nothing to drain
            }
            return
        }
        val image = try {
            reader.acquireLatestImage()
        } catch (error: Exception) {
            null
        } ?: return
        capturePending = false
        processFrame(image)
    }

    private fun processFrame(image: Image) {
        try {
            val bitmap = image.toBitmap()
            val result = BlastPipeline().analyze(bitmap)
            bitmap.recycle()
            HintBus.publish(HintMessage(result.hint, result.status))
        } catch (error: Exception) {
            HintBus.publish(HintMessage(null, "Не удалось разобрать кадр: ${error.message}"))
        } finally {
            try {
                image.close()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun Image.toBitmap(): Bitmap {
        val plane = planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * screenWidth
        val paddedWidth = screenWidth + rowPadding / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, screenHeight, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        val cropped = Bitmap.createBitmap(padded, 0, 0, screenWidth, screenHeight)
        padded.recycle()
        return cropped
    }

    private fun buildNotification(): Notification {
        val channelId = "blastmind_capture"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "Захват экрана BlastMind", NotificationManager.IMPORTANCE_LOW)
            )
        }
        return if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, channelId)
                .setContentTitle("BlastMind")
                .setContentText("Помощник активен: нажмите «Считать» в плавающем окне")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("BlastMind")
                .setContentText("Помощник активен")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .build()
        }
    }

    private fun releaseCapture() {
        try {
            virtualDisplay?.release()
        } catch (ignored: Exception) {
        }
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (ignored: Exception) {
        }
        imageReader = null
        try {
            projection?.stop()
        } catch (ignored: Exception) {
        }
        projection = null
        worker?.quitSafely()
        worker = null
        handler = null
    }

    override fun onDestroy() {
        instance = null
        releaseCapture()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_RESULT_CODE = "capture_result_code"
        const val EXTRA_RESULT_DATA = "capture_result_data"
        private const val NOTIFICATION_ID = 7301

        /** Set while the projection is alive; the overlay uses it to request a frame. */
        @Volatile
        var instance: ScreenCaptureService? = null
            internal set
    }
}
