package com.tab.airgesture.model

enum class ControllerState {
    STOPPED,
    PAUSED_USER,
    PAUSED_SCREEN_OFF,
    PAUSED_CAMERA_IN_USE,
    IDLE,
    ARMED,
    PINCH_DRAG,
    COOLDOWN
}

enum class GestureAction {
    SWIPE_LEFT,
    SWIPE_RIGHT,
    SWIPE_UP,
    SWIPE_DOWN,
    PLAY_PAUSE,
    BACK,
    VOLUME_UP,
    VOLUME_DOWN
}

data class Point2D(val x: Float, val y: Float)

data class LearnedWeights(
    val swipeMultiplier: Float = 0.48f,      // Bounds: 0.32..0.85
    val pinchEnterThreshold: Float = 0.28f,  // Bounds: 0.20..0.38
    val extendMinRatio: Float = 1.04f,       // Bounds: 1.02..1.16
    val curlMaxRatio: Float = 0.96f,         // Bounds: 0.84..0.97
    val filterMinCutoff: Float = 1.40f,      // Bounds: 0.75..2.20 Hz
    val filterBeta: Float = 0.12f,           // Bounds: 0.05..0.22
    val avgPalmScale: Float = 0.18f,
    val samplesLearned: Int = 0
)

data class GestureConfig(
    val roiScale: Float = 0.85f,
    val armHoldMs: Long = 500L,
    val cooldownMs: Long = 850L,
    val swipeThresholdPalm: Float = 0.48f,
    val autoLearnWeights: Boolean = true,
    val invertScroll: Boolean = false,
    val enableSwipeLeftRight: Boolean = true,
    val enableSwipeUpDown: Boolean = true,
    val enablePinchVolume: Boolean = true,
    val enablePeacePlayPause: Boolean = true,
    val enableFistBack: Boolean = true,
    val useGpuDelegate: Boolean = false,
    val showDebugLandmarks: Boolean = true
)

data class TelemetryState(
    val state: ControllerState = ControllerState.STOPPED,
    val activeDelegate: String = "CPU",
    val inferenceMs: Long = 0L,
    val fps: Int = 0,
    val lastAction: String = "None",
    val landmarks: List<Point2D> = emptyList(),
    val palmScale: Float = 0f,
    val learnedWeights: LearnedWeights = LearnedWeights(),
    val isAccessibilityConnected: Boolean = false
)
