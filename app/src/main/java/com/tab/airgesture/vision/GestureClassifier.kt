package com.tab.airgesture.vision

import com.tab.airgesture.model.ControllerState
import com.tab.airgesture.model.GestureAction
import com.tab.airgesture.model.GestureConfig
import com.tab.airgesture.model.Point2D
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

class GestureClassifier {
    private val smoother = LandmarkOneEuroSmoother()
    private val history = ArrayDeque<Pair<Long, Point2D>>()

    private var state = ControllerState.IDLE
    private var stateEnteredAt = 0L
    private var lastHandSeenAt = 0L

    private var openPalmStartAt = 0L
    private var peaceStartAt = 0L
    private var fistStartAt = 0L
    private var pinchCandidateStartAt = 0L

    private var pinchAnchorY = 0f
    private var lastVolTickAt = 0L

    data class Output(
        val state: ControllerState,
        val action: GestureAction? = null,
        val smoothedLandmarks: List<Point2D> = emptyList(),
        val palmScale: Float = 0f
    )

    fun resetToIdle(nowMs: Long) {
        smoother.reset()
        history.clear()
        state = ControllerState.IDLE
        stateEnteredAt = nowMs
        clearHoldTimers()
    }

    fun onNoHand(nowMs: Long): Output {
        smoother.reset()
        history.clear()
        clearHoldTimers()
        if (state != ControllerState.IDLE && nowMs - lastHandSeenAt > 4_000L) {
            state = ControllerState.IDLE
            stateEnteredAt = nowMs
        } else if (state == ControllerState.PINCH_DRAG) {
            state = ControllerState.ARMED
            stateEnteredAt = nowMs
        } else if (state == ControllerState.COOLDOWN && nowMs - stateEnteredAt > 850L) {
            state = ControllerState.ARMED
            stateEnteredAt = nowMs
        }
        return Output(state = state)
    }

    fun process(rawMirrored: List<Point2D>, nowMs: Long, config: GestureConfig): Output {
        if (rawMirrored.size != 21) return onNoHand(nowMs)
        lastHandSeenAt = nowMs

        val pts = smoother.smooth(rawMirrored, nowMs)
        val palmScale = max(
            dist(pts[0], pts[9]),
            dist(pts[5], pts[17])
        ).coerceAtLeast(0.04f)

        // Deadband between extended (>1.04) and curled (<0.96) prevents false fist on angled fingers
        val indexExt = isExtended(pts, 8, 6)
        val middleExt = isExtended(pts, 12, 10)
        val ringExt = isExtended(pts, 16, 14)
        val pinkyExt = isExtended(pts, 20, 18)
        val thumbExt = dist(pts[4], pts[17]) > dist(pts[3], pts[17]) * 1.06f

        val allFourCurled = isCurled(pts, 8, 6) &&
            isCurled(pts, 12, 10) &&
            isCurled(pts, 16, 14) &&
            isCurled(pts, 20, 18)

        val isOpenPalm = thumbExt && indexExt && middleExt && ringExt && pinkyExt
        val isPeace = indexExt && middleExt && !ringExt && !pinkyExt
        val pinchRatio = dist(pts[4], pts[8]) / palmScale
        val isPinchPosture = pinchRatio < 0.28f && middleExt && ringExt

        // Track middle MCP knuckle (9): steady even if fingers relax during swipe
        val trackPoint = pts[9]
        history.addLast(nowMs to trackPoint)
        while (history.isNotEmpty() && nowMs - history.first().first > 380L) {
            history.removeFirst()
        }

        val oldest = history.firstOrNull()
        val windowDx = if (oldest != null) trackPoint.x - oldest.second.x else 0f
        val windowDy = if (oldest != null) trackPoint.y - oldest.second.y else 0f
        val windowMove = hypot(windowDx, windowDy)
        val isStationary = windowMove < palmScale * 0.25f

        if (state == ControllerState.COOLDOWN) {
            if (nowMs - stateEnteredAt >= config.cooldownMs) {
                state = ControllerState.ARMED
                stateEnteredAt = nowMs
                history.clear()
            }
            return Output(state, null, pts, palmScale)
        }

        if (state == ControllerState.IDLE) {
            if (isOpenPalm && isStationary) {
                if (openPalmStartAt == 0L) openPalmStartAt = nowMs
                if (nowMs - openPalmStartAt >= config.armHoldMs) {
                    state = ControllerState.ARMED
                    stateEnteredAt = nowMs
                    openPalmStartAt = 0L
                    history.clear()
                }
            } else {
                openPalmStartAt = 0L
            }
            return Output(state, null, pts, palmScale)
        }

        // PINCH_DRAG mode: duration + distance continuously ramp volume
        if (state == ControllerState.PINCH_DRAG) {
            if (pinchRatio > 0.42f || allFourCurled) {
                state = ControllerState.ARMED
                stateEnteredAt = nowMs
                history.clear()
                return Output(state, null, pts, palmScale)
            }
            val dy = pts[8].y - pinchAnchorY
            val deadzone = palmScale * 0.08f
            var volAction: GestureAction? = null
            if (abs(dy) > deadzone) {
                val magnitude = ((abs(dy) - deadzone) / palmScale).coerceIn(0f, 1f)
                val intervalMs = (320L - (magnitude * 210f).toLong()).coerceIn(110L, 320L)
                if (nowMs - lastVolTickAt >= intervalMs) {
                    lastVolTickAt = nowMs
                    volAction = if (dy < 0) GestureAction.VOLUME_UP else GestureAction.VOLUME_DOWN
                }
            }
            return Output(state, volAction, pts, palmScale)
        }

        // 1. Check Swipes FIRST (no finger-shape restriction; works with any relaxed/open hand)
        if (oldest != null && nowMs - oldest.first >= 90L) {
            val thresh = palmScale * config.swipeThresholdPalm
            if (abs(windowDx) > thresh && abs(windowDx) > abs(windowDy) * 1.2f && config.enableSwipeLeftRight) {
                val action = if (windowDx > 0) GestureAction.SWIPE_RIGHT else GestureAction.SWIPE_LEFT
                return triggerCooldown(action, nowMs, pts, palmScale)
            }
            if (abs(windowDy) > thresh && abs(windowDy) > abs(windowDx) * 1.2f && config.enableSwipeUpDown) {
                val rawUp = windowDy < 0
                val action = if (rawUp xor config.invertScroll) {
                    GestureAction.SWIPE_UP
                } else {
                    GestureAction.SWIPE_DOWN
                }
                return triggerCooldown(action, nowMs, pts, palmScale)
            }
        }

        // 2. Static hold gestures ONLY accumulate while hand is stationary
        if (!isStationary) {
            clearHoldTimers()
            return Output(state, null, pts, palmScale)
        }

        if (config.enablePinchVolume && isPinchPosture) {
            if (pinchCandidateStartAt == 0L) pinchCandidateStartAt = nowMs
            if (nowMs - pinchCandidateStartAt >= 120L) {
                state = ControllerState.PINCH_DRAG
                stateEnteredAt = nowMs
                pinchAnchorY = pts[8].y
                lastVolTickAt = 0L
                clearHoldTimers()
                return Output(state, null, pts, palmScale)
            }
        } else {
            pinchCandidateStartAt = 0L
        }

        if (config.enablePeacePlayPause && isPeace) {
            if (peaceStartAt == 0L) peaceStartAt = nowMs
            if (nowMs - peaceStartAt >= 420L) {
                return triggerCooldown(GestureAction.PLAY_PAUSE, nowMs, pts, palmScale)
            }
        } else {
            peaceStartAt = 0L
        }

        if (config.enableFistBack && allFourCurled) {
            if (fistStartAt == 0L) fistStartAt = nowMs
            if (nowMs - fistStartAt >= 600L) {
                return triggerCooldown(GestureAction.BACK, nowMs, pts, palmScale)
            }
        } else {
            fistStartAt = 0L
        }

        return Output(state, null, pts, palmScale)
    }

    private fun triggerCooldown(
        action: GestureAction,
        nowMs: Long,
        pts: List<Point2D>,
        palmScale: Float
    ): Output {
        state = ControllerState.COOLDOWN
        stateEnteredAt = nowMs
        clearHoldTimers()
        history.clear()
        return Output(state, action, pts, palmScale)
    }

    private fun clearHoldTimers() {
        openPalmStartAt = 0L
        peaceStartAt = 0L
        fistStartAt = 0L
        pinchCandidateStartAt = 0L
    }

    private fun isExtended(pts: List<Point2D>, tip: Int, pip: Int): Boolean {
        return dist(pts[0], pts[tip]) > dist(pts[0], pts[pip]) * 1.04f
    }

    private fun isCurled(pts: List<Point2D>, tip: Int, pip: Int): Boolean {
        return dist(pts[0], pts[tip]) < dist(pts[0], pts[pip]) * 0.96f
    }

    private fun dist(a: Point2D, b: Point2D): Float = hypot(a.x - b.x, a.y - b.y)
}
