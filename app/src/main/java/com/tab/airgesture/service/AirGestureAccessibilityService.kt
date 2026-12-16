package com.tab.airgesture.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import com.tab.airgesture.model.ControllerState
import com.tab.airgesture.model.GestureAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class AirGestureAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var audioManager: AudioManager
    private lateinit var windowManager: WindowManager
    private var pillView: TextView? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        GestureActionBus.updateTelemetry { it.copy(isAccessibilityConnected = true) }
        attachStatusPill()

        serviceScope.launch {
            GestureActionBus.actions.collect { action ->
                executeAction(action)
            }
        }

        serviceScope.launch {
            GestureActionBus.telemetry.collectLatest { t ->
                updatePill(t.state, t.lastAction)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        super.onDestroy()
        detachStatusPill()
        GestureActionBus.updateTelemetry { it.copy(isAccessibilityConnected = false) }
        serviceScope.cancel()
    }

    private fun executeAction(action: GestureAction) {
        when (action) {
            GestureAction.SWIPE_LEFT -> dispatchSwipe(horizontal = true, positive = false)
            GestureAction.SWIPE_RIGHT -> dispatchSwipe(horizontal = true, positive = true)
            // SWIPE_DOWN = scroll down page -> drag finger from bottom toward top (positive = false)
            GestureAction.SWIPE_DOWN -> dispatchSwipe(horizontal = false, positive = false)
            // SWIPE_UP = scroll up page -> drag finger from top toward bottom (positive = true)
            GestureAction.SWIPE_UP -> dispatchSwipe(horizontal = false, positive = true)
            GestureAction.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            GestureAction.PLAY_PAUSE -> sendMediaPlayPause()
            GestureAction.VOLUME_UP -> audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI
            )
            GestureAction.VOLUME_DOWN -> audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI
            )
        }
    }

    private fun sendMediaPlayPause() {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        audioManager.dispatchMediaKeyEvent(down)
        audioManager.dispatchMediaKeyEvent(up)
    }

    private fun dispatchSwipe(horizontal: Boolean, positive: Boolean) {
        val bounds = windowManager.currentWindowMetrics.bounds
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()

        val cx = w * 0.5f
        val cy = h * 0.50f
        val spanX = w * 0.44f
        val spanY = h * 0.42f

        val path = Path()
        if (horizontal) {
            val startX = if (positive) cx - spanX * 0.5f else cx + spanX * 0.5f
            val endX = if (positive) cx + spanX * 0.5f else cx - spanX * 0.5f
            path.moveTo(startX, cy)
            path.lineTo(endX, cy)
        } else {
            val startY = if (positive) cy - spanY * 0.5f else cy + spanY * 0.5f
            val endY = if (positive) cy + spanY * 0.5f else cy - spanY * 0.5f
            path.moveTo(cx, startY)
            path.lineTo(cx, endY)
        }

        val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun attachStatusPill() {
        if (pillView != null) return
        val tv = TextView(this).apply {
            text = "AIR: OFF"
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(24, 10, 24, 10)
            background = GradientDrawable().apply {
                cornerRadius = 40f
                setColor(Color.argb(170, 30, 30, 36))
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 32
        }
        try {
            windowManager.addView(tv, params)
            pillView = tv
        } catch (_: Throwable) {
        }
    }

    private fun updatePill(state: ControllerState, lastAction: String) {
        val tv = pillView ?: return
        if (state == ControllerState.STOPPED) {
            tv.visibility = android.view.View.GONE
            return
        }
        tv.visibility = android.view.View.VISIBLE
        val niceAction = when (lastAction) {
            "SWIPE_LEFT" -> "← NEXT"
            "SWIPE_RIGHT" -> "PREV →"
            "SWIPE_DOWN" -> "↓ SCROLL DOWN"
            "SWIPE_UP" -> "↑ SCROLL UP"
            "PLAY_PAUSE" -> "▶/⏸ MEDIA"
            "BACK" -> "← BACK"
            else -> lastAction
        }
        val (label, bg) = when (state) {
            ControllerState.IDLE -> "IDLE (Palm 0.5s)" to Color.argb(170, 45, 50, 60)
            ControllerState.ARMED -> "READY" to Color.argb(200, 16, 138, 86)
            ControllerState.PINCH_DRAG -> "VOL DRAG" to Color.argb(210, 22, 114, 210)
            ControllerState.COOLDOWN -> niceAction to Color.argb(210, 200, 115, 20)
            ControllerState.PAUSED_CAMERA_IN_USE -> "CAM BUSY" to Color.argb(190, 175, 45, 45)
            ControllerState.PAUSED_USER, ControllerState.PAUSED_SCREEN_OFF -> "PAUSED" to Color.argb(160, 70, 70, 75)
            ControllerState.STOPPED -> "" to Color.TRANSPARENT
        }
        tv.text = label
        (tv.background as? GradientDrawable)?.setColor(bg)
    }

    private fun detachStatusPill() {
        pillView?.let {
            runCatching { windowManager.removeView(it) }
        }
        pillView = null
    }
}
