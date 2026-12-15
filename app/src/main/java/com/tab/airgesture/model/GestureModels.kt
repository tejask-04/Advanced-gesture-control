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

data class GestureConfig(
    val roiScale: Float = 0.72f,          // Central crop ratio for 12MP ultrawide
    val armHoldMs: Long = 500L,           // Open palm hold to arm
    val cooldownMs: Long = 900L,          // Post-action lockout
    val swipeThresholdPalm: Float = 0.65f,// Displacement in palm widths
    val invertScroll: Boolean = false,
    val enableSwipeLeftRight: Boolean = true,
    val enableSwipeUpDown: Boolean = true,
    val enablePinchVolume: Boolean = true,
    val enablePeacePlayPause: Boolean = true,
    val enableFistBack: Boolean = true,
    val useGpuDelegate: Boolean = false,  // CPU default for Mali-G68 stability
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
    val isAccessibilityConnected: Boolean = false
)
