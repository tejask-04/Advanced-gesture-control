package com.tab.airgesture.vision

import android.content.Context
import android.os.SystemClock
import com.tab.airgesture.model.GestureAction
import com.tab.airgesture.model.LearnedWeights

class AdaptiveWeightManager(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    var current: LearnedWeights = load()
        private set

    private var lastSavedAtMs = 0L
    private var pendingAction: GestureAction? = null
    private var pendingPeakSwipeRatio: Float = 0f
    private var pendingActionTimeMs: Long = 0L

    @Synchronized
    fun applyCalibrated(
        extendMinRatio: Float? = null,
        curlMaxRatio: Float? = null,
        pinchEnterThreshold: Float? = null,
        swipeMultiplier: Float? = null
    ): LearnedWeights {
        current = current.copy(
            extendMinRatio = extendMinRatio?.coerceIn(1.01f, 1.18f) ?: current.extendMinRatio,
            curlMaxRatio = curlMaxRatio?.coerceIn(0.82f, 0.98f) ?: current.curlMaxRatio,
            pinchEnterThreshold = pinchEnterThreshold?.coerceIn(0.18f, 0.40f) ?: current.pinchEnterThreshold,
            swipeMultiplier = swipeMultiplier?.coerceIn(0.28f, 0.85f) ?: current.swipeMultiplier,
            samplesLearned = current.samplesLearned + 1
        )
        persistNow()
        return current
    }

    @Synchronized
    fun observeRestingNoise(jitterNormalized: Float, palmScale: Float) {
        val noiseRatio = ((jitterNormalized - 0.006f) / 0.022f).coerceIn(0f, 1f)
        val targetCutoff = (2.10f - noiseRatio * 1.30f).coerceIn(0.75f, 2.20f)
        val targetBeta = (0.18f - noiseRatio * 0.11f).coerceIn(0.05f, 0.22f)

        current = current.copy(
            filterMinCutoff = ema(current.filterMinCutoff, targetCutoff, 0.03f),
            filterBeta = ema(current.filterBeta, targetBeta, 0.03f),
            avgPalmScale = ema(current.avgPalmScale, palmScale, 0.04f)
        )
        maybePersistAsync()
    }

    @Synchronized
    fun observeOpenPalmConfirmed(minExtensionRatio: Float) {
        val target = (minExtensionRatio * 0.90f).coerceIn(1.02f, 1.16f)
        current = current.copy(
            extendMinRatio = ema(current.extendMinRatio, target, 0.07f),
            samplesLearned = current.samplesLearned + 1
        )
        persistNow()
    }

    @Synchronized
    fun observeFistConfirmed(maxCurledRatio: Float) {
        val target = (maxCurledRatio * 1.05f).coerceIn(0.84f, 0.97f)
        current = current.copy(
            curlMaxRatio = ema(current.curlMaxRatio, target, 0.07f),
            samplesLearned = current.samplesLearned + 1
        )
        persistNow()
    }

    @Synchronized
    fun observeSustainedPinch(pinchRatio: Float) {
        val target = (pinchRatio + 0.08f).coerceIn(0.20f, 0.38f)
        current = current.copy(
            pinchEnterThreshold = ema(current.pinchEnterThreshold, target, 0.06f),
            samplesLearned = current.samplesLearned + 1
        )
        maybePersistAsync()
    }

    @Synchronized
    fun tick(nowMs: Long, cooldownMs: Long) {
        val pending = pendingAction ?: return
        if (nowMs - pendingActionTimeMs > cooldownMs + 1_400L) {
            val target = (pendingPeakSwipeRatio * 0.62f).coerceIn(0.30f, 0.85f)
            current = current.copy(
                swipeMultiplier = ema(current.swipeMultiplier, target, 0.06f),
                samplesLearned = current.samplesLearned + 1
            )
            pendingAction = null
            persistNow()
        }
    }

    @Synchronized
    fun reset(): LearnedWeights {
        pendingAction = null
        current = LearnedWeights()
        persistNow()
        return current
    }

    private fun ema(old: Float, target: Float, alpha: Float): Float = old + alpha * (target - old)

    private fun maybePersistAsync() {
        val now = SystemClock.uptimeMillis()
        if (now - lastSavedAtMs > 8_000L) persistNow()
    }

    private fun persistNow() {
        lastSavedAtMs = SystemClock.uptimeMillis()
        prefs.edit()
            .putFloat("swipeMultiplier", current.swipeMultiplier)
            .putFloat("pinchEnterThreshold", current.pinchEnterThreshold)
            .putFloat("extendMinRatio", current.extendMinRatio)
            .putFloat("curlMaxRatio", current.curlMaxRatio)
            .putFloat("filterMinCutoff", current.filterMinCutoff)
            .putFloat("filterBeta", current.filterBeta)
            .putFloat("avgPalmScale", current.avgPalmScale)
            .putInt("samplesLearned", current.samplesLearned)
            .apply()
    }

    private fun load(): LearnedWeights = LearnedWeights(
        swipeMultiplier = prefs.getFloat("swipeMultiplier", 0.42f).coerceIn(0.28f, 0.85f),
        pinchEnterThreshold = prefs.getFloat("pinchEnterThreshold", 0.28f).coerceIn(0.18f, 0.40f),
        extendMinRatio = prefs.getFloat("extendMinRatio", 1.04f).coerceIn(1.01f, 1.18f),
        curlMaxRatio = prefs.getFloat("curlMaxRatio", 0.96f).coerceIn(0.82f, 0.98f),
        filterMinCutoff = prefs.getFloat("filterMinCutoff", 1.40f).coerceIn(0.75f, 2.20f),
        filterBeta = prefs.getFloat("filterBeta", 0.12f).coerceIn(0.05f, 0.22f),
        avgPalmScale = prefs.getFloat("avgPalmScale", 0.18f),
        samplesLearned = prefs.getInt("samplesLearned", 0)
    )

    companion object {
        private const val PREFS_NAME = "air_gesture_learned_weights"
    }
}
