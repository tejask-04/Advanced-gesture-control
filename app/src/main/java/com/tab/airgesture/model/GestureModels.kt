package com.tab.airgesture.model

enum class ControllerState {
    STOPPED,
    PAUSED_USER,
    PAUSED_SCREEN_OFF,
    PAUSED_CAMERA_IN_USE,
    IDLE,
    ARMED,
    SCROLL_TRACK,
    PINCH_DRAG,
    COOLDOWN
}

enum class GestureAction {
    SWIPE_LEFT,
    SWIPE_RIGHT,
    SWIPE_UP,
    SWIPE_DOWN,
    SCROLL_STEP_UP,
    SCROLL_STEP_DOWN,
    PLAY_PAUSE,
    BACK,
    VOLUME_UP,
    VOLUME_DOWN
}

enum class CalibrationTarget(val title: String, val instruction: String) {
    NONE("", ""),
    OPEN_PALM("1/6 • Open Palm (Ready)", "Hold all 5 fingers open and steady in front of the camera."),
    SWIPE_VERTICAL("2/6 • Vertical Flick (Optional)", "Do 2 clear flicks: flick DOWN once, pause, then flick UP once."),
    SWIPE_HORIZONTAL("3/6 • Horizontal Swipe (Left / Right)", "Do 2 clear flicks: flick LEFT once, pause, then flick RIGHT once."),
    PINCH("4/6 • Pinch (Volume Drag)", "Pinch Thumb + Index together (keep middle/ring extended) and hold steady."),
    PEACE("5/6 • Peace Sign (Play / Pause)", "Hold Index + Middle fingers up (V sign) with Ring + Pinky curled."),
    FIST("6/6 • Closed Fist (Back)", "Make a tight Closed Fist and hold steady.")
}

data class Point2D(val x: Float, val y: Float)

data class HandMeasurement(
    val palmScale: Float = 0f,
    val minExtRatio: Float = 0f,
    val maxCurlRatio: Float = 0f,
    val indexExtRatio: Float = 0f,
    val middleExtRatio: Float = 0f,
    val ringCurlRatio: Float = 0f,
    val pinkyCurlRatio: Float = 0f,
    val pinchRatio: Float = 0f,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val speedPalmPerSec: Float = 0f,
    val trailDxPalm: Float = 0f,
    val trailDyPalm: Float = 0f
)

data class LearnedWeights(
    val swipeMultiplier: Float = 0.42f,
    val pinchEnterThreshold: Float = 0.28f,
    val extendMinRatio: Float = 1.04f,
    val curlMaxRatio: Float = 0.96f,
    val filterMinCutoff: Float = 1.40f,
    val filterBeta: Float = 0.12f,
    val avgPalmScale: Float = 0.18f,
    val samplesLearned: Int = 0
)

data class GestureConfig(
    val roiScale: Float = 0.85f,
    val armHoldMs: Long = 500L,
    val cooldownMs: Long = 650L,
    val swipeThresholdPalm: Float = 0.42f,
    val swipeMinSpeed: Float = 1.30f,
    val pinchThreshold: Float = 0.28f,
    val volumeTickBaseMs: Long = 320L,
    val peaceHoldMs: Long = 420L,
    val fistHoldMs: Long = 600L,
    val autoLearnWeights: Boolean = true,
    val invertScroll: Boolean = false,
    val enableIndexTrackScroll: Boolean = true,
    val enableSwipeLeftRight: Boolean = true,
    val enableSwipeUpDown: Boolean = false, // Disabled by default in favor of 1-finger virtual scroll
    val enablePinchVolume: Boolean = true,
    val enablePeacePlayPause: Boolean = true,
    val enableFistBack: Boolean = true,
    val enableEyeComplement: Boolean = true,
    val enableEyeLookDownScroll: Boolean = true,
    val enableEyeDoubleBlinkMedia: Boolean = true,
    val eyeLookDownThreshold: Float = 0.50f,
    val useGpuDelegate: Boolean = false,
    val showDebugLandmarks: Boolean = true,
    val calibrationTarget: CalibrationTarget = CalibrationTarget.NONE
)

data class TelemetryState(
    val state: ControllerState = ControllerState.STOPPED,
    val activeDelegate: String = "CPU",
    val inferenceMs: Long = 0L,
    val fps: Int = 0,
    val lastAction: String = "None",
    val eyeStatus: String = "Off",
    val landmarks: List<Point2D> = emptyList(),
    val palmScale: Float = 0f,
    val measurement: HandMeasurement? = null,
    val learnedWeights: LearnedWeights = LearnedWeights(),
    val isAccessibilityConnected: Boolean = false
)
