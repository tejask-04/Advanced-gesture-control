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
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import com.tab.airgesture.model.Point2D
import java.util.concurrent.atomic.AtomicBoolean

class HandLandmarkerEngine(
    private val context: Context,
    private val onResult: (landmarksMirrored: List<Point2D>, inferenceMs: Long, delegateName: String) -> Unit
) {
    @Volatile
    private var landmarker: HandLandmarker? = null

    @Volatile
    private var currentDelegate = Delegate.CPU

    private val isBusy = AtomicBoolean(false)
    private var lastSubmittedAt = 0L

    private var paddedBitmap: Bitmap? = null
    private var frameBitmap: Bitmap? = null
    private var croppedBitmap: Bitmap? = null

    @Synchronized
    fun init(preferGpu: Boolean) {
        closeLandmarkerOnly()
        if (preferGpu) {
            if (tryCreate(Delegate.GPU)) return
        }
        tryCreate(Delegate.CPU)
    }

    private fun tryCreate(delegate: Delegate): Boolean {
        return try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("hand_landmarker.task")
                .setDelegate(delegate)
                .build()

            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.55f)
                .setMinHandPresenceConfidence(0.55f)
                .setMinTrackingConfidence(0.55f)
                .setResultListener { result: HandLandmarkerResult, _ ->
                    isBusy.set(false)
                    val latency = (SystemClock.uptimeMillis() - lastSubmittedAt).coerceAtLeast(0L)
                    val firstHand = result.landmarks().firstOrNull()
                    val points = firstHand?.map { lm ->
                        // Mirror X mathematically in Kotlin (zero bitmap pixel copy)
                        Point2D(x = 1f - lm.x(), y = lm.y())
                    } ?: emptyList()
                    onResult(points, latency, currentDelegate.name)
                }
                .setErrorListener { error ->
                    Log.e(TAG, "MediaPipe async error on $currentDelegate: ${error.message}")
                    isBusy.set(false)
                    if (currentDelegate == Delegate.GPU) {
                        // Circuit breaker: silently recover onto CPU
                        init(preferGpu = false)
                    }
                }
                .build()

            landmarker = HandLandmarker.createFromOptions(context, options)
            currentDelegate = delegate
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to init HandLandmarker with $delegate", t)
            false
        }
    }

    fun processFrame(imageProxy: ImageProxy, roiScale: Float) {
        val activeLandmarker = landmarker
        if (activeLandmarker == null || !isBusy.compareAndSet(false, true)) {
            imageProxy.close()
            return
        }

        try {
            val rotation = imageProxy.imageInfo.rotationDegrees
            val sourceBitmap = copyRgbaToReusableBitmap(imageProxy)
            val inputBitmap = cropCenterIfNeeded(sourceBitmap, roiScale.coerceIn(0.45f, 1.0f))

            val mpImage = BitmapImageBuilder(inputBitmap).build()
            val ipo = ImageProcessingOptions.builder()
                .setRotationDegrees(rotation)
                .build()

            lastSubmittedAt = SystemClock.uptimeMillis()
            activeLandmarker.detectAsync(mpImage, ipo, lastSubmittedAt)
        } catch (t: Throwable) {
            Log.e(TAG, "Frame processing failure", t)
            isBusy.set(false)
        } finally {
            imageProxy.close()
        }
    }

    private fun copyRgbaToReusableBitmap(proxy: ImageProxy): Bitmap {
        val plane = proxy.planes[0]
        val width = proxy.width
        val height = proxy.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val buffer = plane.buffer
        buffer.rewind()

        val rowPaddingPixels = (rowStride - pixelStride * width) / pixelStride
        if (rowPaddingPixels <= 0) {
            val bmp = ensureBitmap(frameBitmap, width, height).also { frameBitmap = it }
            bmp.copyPixelsFromBuffer(buffer)
            return bmp
        }

        val paddedW = width + rowPaddingPixels
        val padded = ensureBitmap(paddedBitmap, paddedW, height).also { paddedBitmap = it }
        padded.copyPixelsFromBuffer(buffer)
        return Bitmap.createBitmap(padded, 0, 0, width, height)
    }

    private fun cropCenterIfNeeded(src: Bitmap, roiScale: Float): Bitmap {
        if (roiScale >= 0.98f) return src
        val cropW = (src.width * roiScale).toInt().coerceAtLeast(64)
        val cropH = (src.height * roiScale).toInt().coerceAtLeast(64)
        val left = ((src.width - cropW) / 2).coerceAtLeast(0)
        val top = ((src.height - cropH) / 2).coerceAtLeast(0)
        // Reuse cropped allocation via Canvas only when dimensions match; simple createBitmap is fast at 480p
        return Bitmap.createBitmap(src, left, top, cropW, cropH).also {
            croppedBitmap = it
        }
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
        croppedBitmap?.recycle(); croppedBitmap = null
    }

    private fun closeLandmarkerOnly() {
        try {
            landmarker?.close()
        } catch (_: Throwable) {
        } finally {
            landmarker = null
            isBusy.set(false)
        }
    }

    companion object {
        private const val TAG = "HandLandmarkerEngine"
    }
}
