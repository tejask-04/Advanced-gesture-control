package com.tab.airgesture.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.tab.airgesture.model.GestureAction
import com.tab.airgesture.model.GestureConfig
import java.util.concurrent.atomic.AtomicBoolean

class FaceEyeEngine(
    private val context: Context,
    private val configProvider: () -> GestureConfig,
    private val onEyeEvent: (action: GestureAction?, status: String) -> Unit
) {
    @Volatile
    private var landmarker: FaceLandmarker? = null
    private val busy = AtomicBoolean(false)

    private var frameBitmap: Bitmap? = null
    private var paddedBitmap: Bitmap? = null

    // Blink & Look-Down state
    private var eyesClosed = false
    private var lastBlinkEndMs = 0L
    private var lastDoubleBlinkActionMs = 0L
    private var lookDownSinceMs = 0L
    private var lastEyeScrollMs = 0L

    fun isBusy(): Boolean = busy.get()

    @Synchronized
    fun init() {
        closeLandmarkerOnly()
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("face_landmarker.task")
                .setDelegate(Delegate.CPU)
                .build()

            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumFaces(1)
                .setOutputFaceBlendshapes(true)
                .setMinFaceDetectionConfidence(0.5f)
                .setMinFacePresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setResultListener { result: FaceLandmarkerResult, _ ->
                    busy.set(false)
                    handleResult(result)
                }
                .setErrorListener { err ->
                    Log.e(TAG, "FaceLandmarker error: ${err.message}")
                    busy.set(false)
                }
                .build()

            landmarker = FaceLandmarker.createFromOptions(context, options)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to init FaceLandmarker", t)
        }
    }

    fun processFrame(imageProxy: ImageProxy) {
        val active = landmarker
        if (active == null || !busy.compareAndSet(false, true)) {
            imageProxy.close()
            return
        }
        try {
            val rotation = imageProxy.imageInfo.rotationDegrees
            val bmp = copyRgbaToReusableBitmap(imageProxy)
            val mpImage = BitmapImageBuilder(bmp).build()
            val ipo = ImageProcessingOptions.builder().setRotationDegrees(rotation).build()
            active.detectAsync(mpImage, ipo, SystemClock.uptimeMillis())
        } catch (t: Throwable) {
            Log.e(TAG, "Eye frame failure", t)
            busy.set(false)
        } finally {
            imageProxy.close()
        }
    }

    private fun handleResult(result: FaceLandmarkerResult) {
        val cfg = configProvider()
        val now = SystemClock.uptimeMillis()
        val shapesOpt = result.faceBlendshapes()
        if (!shapesOpt.isPresent || shapesOpt.get().isEmpty()) {
            lookDownSinceMs = 0L
            onEyeEvent(null, "No face")
            return
        }

        val cats = shapesOpt.get()[0]
        var blinkL = 0f
        var blinkR = 0f
        var lookDownL = 0f
        var lookDownR = 0f
        for (c in cats) {
            when (c.categoryName()) {
                "eyeBlinkLeft" -> blinkL = c.score()
                "eyeBlinkRight" -> blinkR = c.score()
                "eyeLookDownLeft" -> lookDownL = c.score()
                "eyeLookDownRight" -> lookDownR = c.score()
            }
        }

        val blinkAvg = (blinkL + blinkR) * 0.5f
        val lookDownAvg = (lookDownL + lookDownR) * 0.5f

        // 1. Intentional Double-Blink -> Play/Pause
        if (cfg.enableEyeDoubleBlinkMedia) {
            if (!eyesClosed && blinkAvg > 0.52f) {
                eyesClosed = true
            } else if (eyesClosed && blinkAvg < 0.30f) {
                eyesClosed = false
                val gap = now - lastBlinkEndMs
                if (gap in 180L..850L && (now - lastDoubleBlinkActionMs > 1_500L)) {
                    lastDoubleBlinkActionMs = now
                    lastBlinkEndMs = 0L
                    onEyeEvent(GestureAction.PLAY_PAUSE, "Double-Blink ▶/⏸")
                    return
                }
                lastBlinkEndMs = now
            }
        }

        // 2. Look-Down Auto-Scroll (only when eyes are open)
        if (cfg.enableEyeLookDownScroll && blinkAvg < 0.38f && lookDownAvg > cfg.eyeLookDownThreshold) {
            if (lookDownSinceMs == 0L) lookDownSinceMs = now
            if (now - lookDownSinceMs >= 650L && (now - lastEyeScrollMs >= 620L)) {
                lastEyeScrollMs = now
                val action = if (cfg.invertScroll) GestureAction.SCROLL_STEP_UP else GestureAction.SCROLL_STEP_DOWN
                onEyeEvent(action, "Eye Scroll ↓")
                return
            }
            onEyeEvent(null, "Look Down (${"%.2f".format(lookDownAvg)})")
        } else {
            lookDownSinceMs = 0L
            onEyeEvent(null, "Watching (${"%.2f".format(lookDownAvg)})")
        }
    }

    private fun copyRgbaToReusableBitmap(proxy: ImageProxy): Bitmap {
        val plane = proxy.planes[0]
        val w = proxy.width
        val h = proxy.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val buffer = plane.buffer
        buffer.rewind()

        val rowPad = (rowStride - pixelStride * w) / pixelStride
        if (rowPad <= 0) {
            val bmp = ensureBitmap(frameBitmap, w, h).also { frameBitmap = it }
            bmp.copyPixelsFromBuffer(buffer)
            return bmp
        }
        val padded = ensureBitmap(paddedBitmap, w + rowPad, h).also { paddedBitmap = it }
        padded.copyPixelsFromBuffer(buffer)
        return Bitmap.createBitmap(padded, 0, 0, w, h)
    }

    private fun ensureBitmap(existing: Bitmap?, w: Int, h: Int): Bitmap {
        if (existing != null && !existing.isRecycled && existing.width == w && existing.height == h) {
            return existing
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    }

    @Synchronized
    fun close() {
        closeLandmarkerOnly()
        frameBitmap?.recycle(); frameBitmap = null
        paddedBitmap?.recycle(); paddedBitmap = null
    }

    private fun closeLandmarkerOnly() {
        runCatching { landmarker?.close() }
        landmarker = null
        busy.set(false)
    }

    companion object {
        private const val TAG = "FaceEyeEngine"
    }
}
