package com.tab.airgesture.vision

import com.tab.airgesture.model.CalibrationTarget
import com.tab.airgesture.model.ControllerState
import com.tab.airgesture.model.GestureAction
import com.tab.airgesture.model.GestureConfig
import com.tab.airgesture.model.HandMeasurement
import com.tab.airgesture.model.Point2D
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

class GestureClassifier(
    private val weightManager: AdaptiveWeightManager
) {
    private val smoother = LandmarkOneEuroSmoother()
    private val trail = ArrayDeque<Pair<Long, Point2D>>()

    private var state = ControllerState.IDLE
    private var stateEnteredAt = 0L
    private var lastHandSeenAt = 0L

    private var openPalmStartAt = 0L
    private var indexScrollStartAt = 0L
    private var peaceStartAt = 0L
    private var fistStartAt = 0L
    private var pinchCandidateStartAt = 0L

    private var swipeStart: Pair<Long, Point2D>? = null
    private var settledSinceMs: Long = 0L

    private var scrollAnchorY = 0f
    private var lastScrollTickAt = 0L
    private var pinchAnchorY = 0f
    private var lastVolTickAt = 0L
    private var prevRawKnuckle: Point2D? = null

    data class Output(
        val state: ControllerState,
        val action: GestureAction? = null,
        val smoothedLandmarks: List<Point2D> = emptyList(),
        val palmScale: Float = 0f,
        val measurement: HandMeasurement? = null
    )

    fun resetToIdle(nowMs: Long) {
        smoother.reset()
        trail.clear()
        swipeStart = null
        settledSinceMs = 0L
        prevRawKnuckle = null
        state = ControllerState.IDLE
        stateEnteredAt = nowMs
        clearHoldTimers()
    }

    fun onNoHand(nowMs: Long, cooldownMs: Long): Output {
        smoother.reset()
        trail.clear()
        swipeStart = null
        settledSinceMs = 0L
        prevRawKnuckle = null
        clearHoldTimers()
        weightManager.tick(nowMs, cooldownMs)
        if (state != ControllerState.IDLE && nowMs - lastHandSeenAt > 4_000L) {
            state = ControllerState.IDLE
            stateEnteredAt = nowMs
        } else if (state == ControllerState.PINCH_DRAG || state == ControllerState.SCROLL_TRACK) {
            state = ControllerState.ARMED
            stateEnteredAt = nowMs
        } else if (state == ControllerState.COOLDOWN && nowMs - stateEnteredAt > cooldownMs) {
            state = ControllerState.ARMED
            stateEnteredAt = nowMs
        }
        return Output(state = state)
    }

    fun process(rawMirrored: List<Point2D>, nowMs: Long, config: GestureConfig): Output {
        if (rawMirrored.size != 21) return onNoHand(nowMs, config.cooldownMs)
        lastHandSeenAt = nowMs

        val weights = weightManager.current
        if (config.autoLearnWeights) {
            smoother.updateParams(weights.filterMinCutoff, weights.filterBeta)
            weightManager.tick(nowMs, config.cooldownMs)
        } else {
            smoother.updateParams(1.40f, 0.12f)
        }

        val pts = smoother.smooth(rawMirrored, nowMs)
        val palmScale = max(dist(pts[0], pts[9]), dist(pts[5], pts[17])).coerceAtLeast(0.04f)

        val extThreshold = if (config.autoLearnWeights) weights.extendMinRatio else 1.04f
        val curlThreshold = if (config.autoLearnWeights) weights.curlMaxRatio else 0.96f
        val pinchThreshold = if (config.autoLearnWeights) weights.pinchEnterThreshold else config.pinchThreshold

        val rIndex = ratio(pts, 8, 6)
        val rMiddle = ratio(pts, 12, 10)
        val rRing = ratio(pts, 16, 14)
        val rPinky = ratio(pts, 20, 18)

        val indexExt = rIndex > extThreshold
        val middleExt = rMiddle > extThreshold
        val ringExt = rRing > extThreshold
        val pinkyExt = rPinky > extThreshold
        val thumbExt = dist(pts[4], pts[17]) > dist(pts[3], pts[17]) * 1.06f

        val allFourCurled = rIndex < curlThreshold &&
            rMiddle < curlThreshold &&
            rRing < curlThreshold &&
            rPinky < curlThreshold

        val isOpenPalm = thumbExt && indexExt && middleExt && ringExt && pinkyExt
        val isOneFingerPoint = indexExt && rMiddle < curlThreshold && rRing < curlThreshold && rPinky < curlThreshold
        val isPeace = indexExt && middleExt && rRing < curlThreshold && rPinky < curlThreshold
        val pinchRatio = dist(pts[4], pts[8]) / palmScale
        val isPinchPosture = pinchRatio < pinchThreshold && middleExt && ringExt

        val trackPoint = pts[9]
        trail.addLast(nowMs to trackPoint)
        while (trail.isNotEmpty() && nowMs - trail.first().first > 260L) {
            trail.removeFirst()
        }

        val velRef = trail.lastOrNull { (t, _) -> nowMs - t >= 65L } ?: trail.firstOrNull()
        var vx = 0f
        var vy = 0f
        var speed = 0f
        if (velRef != null && nowMs - velRef.first >= 30L) {
            val dtSec = (nowMs - velRef.first) / 1000f
            vx = (trackPoint.x - velRef.second.x) / palmScale / dtSec
            vy = (trackPoint.y - velRef.second.y) / palmScale / dtSec
            speed = hypot(vx, vy)
        }

        val oldestTrail = trail.firstOrNull()
        val trailDx = if (oldestTrail != null) (trackPoint.x - oldestTrail.second.x) / palmScale else 0f
        val trailDy = if (oldestTrail != null) (trackPoint.y - oldestTrail.second.y) / palmScale else 0f

        val measurement = HandMeasurement(
            palmScale = palmScale,
            minExtRatio = minOf(rIndex, rMiddle, rRing, rPinky),
            maxCurlRatio = maxOf(rIndex, rMiddle, rRing, rPinky),
            indexExtRatio = rIndex,
            middleExtRatio = rMiddle,
            ringCurlRatio = rRing,
            pinkyCurlRatio = rPinky,
            pinchRatio = pinchRatio,
            vx = vx,
            vy = vy,
            speedPalmPerSec = speed,
            trailDxPalm = trailDx,
            trailDyPalm = trailDy
        )

        if (config.calibrationTarget != CalibrationTarget.NONE) {
            return Output(ControllerState.ARMED, null, pts, palmScale, measurement)
        }

        val isStationary = speed < 0.45f

        val lastRaw = prevRawKnuckle
        prevRawKnuckle = rawMirrored[9]
        if (config.autoLearnWeights && isStationary && lastRaw != null) {
            val rawStep = dist(rawMirrored[9], lastRaw) / palmScale
            if (rawStep < 0.06f) {
                weightManager.observeRestingNoise(rawStep, palmScale)
            }
        }

        if (state == ControllerState.COOLDOWN) {
            if (speed < 0.70f) {
                if (settledSinceMs == 0L) settledSinceMs = nowMs
            } else {
                settledSinceMs = 0L
            }
            val cooldownDone = nowMs - stateEnteredAt >= config.cooldownMs
            val handSettled = settledSinceMs != 0L && (nowMs - settledSinceMs >= 160L)
            if (cooldownDone && handSettled) {
                state = ControllerState.ARMED
                stateEnteredAt = nowMs
                swipeStart = null
                settledSinceMs = 0L
                trail.clear()
            }
            return Output(state, null, pts, palmScale, measurement)
        }

        if (state == ControllerState.IDLE) {
            if (isOpenPalm && isStationary) {
                if (openPalmStartAt == 0L) openPalmStartAt = nowMs
                if (nowMs - openPalmStartAt >= config.armHoldMs) {
                    if (config.autoLearnWeights) {
                        weightManager.observeOpenPalmConfirmed(minOf(rIndex, rMiddle, rRing, rPinky))
                    }
                    state = ControllerState.ARMED
                    stateEnteredAt = nowMs
                    openPalmStartAt = 0L
                    swipeStart = null
                    trail.clear()
                }
            } else {
                openPalmStartAt = 0L
            }
            return Output(state, null, pts, palmScale, measurement)
        }

        // 1-Finger Virtual Scroll Trackpad mode (zero confusion, no flick guessing)
        if (state == ControllerState.SCROLL_TRACK) {
            if (!indexExt || isOpenPalm || allFourCurled || middleExt) {
                state = ControllerState.ARMED
                stateEnteredAt = nowMs
                swipeStart = null
                trail.clear()
                return Output(state, null, pts, palmScale, measurement)
            }
            val dy = pts[8].y - scrollAnchorY
            val deadzone = palmScale * 0.11f
            var scrollAction: GestureAction? = null
            if (abs(dy) > deadzone) {
                val mag = ((abs(dy) - deadzone) / palmScale).coerceIn(0f, 1f)
                val interval = (480L - (mag * 290f).toLong()).coerceIn(190L, 480L)
                if (nowMs - lastScrollTickAt >= interval) {
                    lastScrollTickAt = nowMs
                    val fingerDown = dy > 0
                    scrollAction = if (fingerDown xor config.invertScroll) {
                        GestureAction.SCROLL_STEP_DOWN
                    } else {
                        GestureAction.SCROLL_STEP_UP
                    }
                }
            }
            return Output(state, scrollAction, pts, palmScale, measurement)
        }

        if (state == ControllerState.PINCH_DRAG) {
            if (pinchRatio > (pinchThreshold + 0.14f) || allFourCurled) {
                state = ControllerState.ARMED
                stateEnteredAt = nowMs
                swipeStart = null
                trail.clear()
                return Output(state, null, pts, palmScale, measurement)
            }
            if (config.autoLearnWeights && (nowMs - stateEnteredAt) > 400L) {
                weightManager.observeSustainedPinch(pinchRatio)
            }
            val dy = pts[8].y - pinchAnchorY
            val deadzone = palmScale * 0.08f
            var volAction: GestureAction? = null
            if (abs(dy) > deadzone) {
                val magnitude = ((abs(dy) - deadzone) / palmScale).coerceIn(0f, 1f)
                val minInterval = (config.volumeTickBaseMs * 0.35f).toLong().coerceAtLeast(80L)
                val intervalMs = (config.volumeTickBaseMs - (magnitude * (config.volumeTickBaseMs - minInterval)).toLong())
                    .coerceIn(minInterval, config.volumeTickBaseMs)
                if (nowMs - lastVolTickAt >= intervalMs) {
                    lastVolTickAt = nowMs
                    volAction = if (dy < 0) GestureAction.VOLUME_UP else GestureAction.VOLUME_DOWN
                }
            }
            return Output(state, volAction, pts, palmScale, measurement)
        }

        // 1. Velocity-Gated Flick Detection (Horizontal Slides, optional Vertical)
        val anchor = swipeStart
        if (anchor == null) {
            if (speed >= config.swipeMinSpeed && velRef != null && !isOneFingerPoint) {
                swipeStart = velRef
                clearHoldTimers()
            }
        } else {
            val elapsed = nowMs - anchor.first
            if (elapsed > 360L || speed < 0.50f) {
                swipeStart = null
            } else {
                val dx = (trackPoint.x - anchor.second.x) / palmScale
                val dy = (trackPoint.y - anchor.second.y) / palmScale
                val sameDirection = (dx * vx + dy * vy) > 0f
                val minTravel = config.swipeThresholdPalm

                if (sameDirection) {
                    if (abs(dx) >= minTravel && abs(dx) > abs(dy) * 1.75f && config.enableSwipeLeftRight) {
                        val action = if (dx > 0) GestureAction.SWIPE_RIGHT else GestureAction.SWIPE_LEFT
                        return triggerCooldown(action, nowMs, pts, palmScale, measurement)
                    }
                    if (abs(dy) >= minTravel && abs(dy) > abs(dx) * 1.75f && config.enableSwipeUpDown) {
                        val handDown = dy > 0
                        val action = if (handDown xor config.invertScroll) GestureAction.SWIPE_DOWN else GestureAction.SWIPE_UP
                        return triggerCooldown(action, nowMs, pts, palmScale, measurement)
                    }
                } else {
                    swipeStart = null
                }
            }
        }

        // 2. Stationary Holds
        if (!isStationary) {
            clearHoldTimers()
            return Output(state, null, pts, palmScale, measurement)
        }

        if (config.enableIndexTrackScroll && isOneFingerPoint) {
            if (indexScrollStartAt == 0L) indexScrollStartAt = nowMs
            if (nowMs - indexScrollStartAt >= 180L) {
                state = ControllerState.SCROLL_TRACK
                stateEnteredAt = nowMs
                scrollAnchorY = pts[8].y
                lastScrollTickAt = 0L
                swipeStart = null
                clearHoldTimers()
                return Output(state, null, pts, palmScale, measurement)
            }
        } else {
            indexScrollStartAt = 0L
        }

        if (config.enablePinchVolume && isPinchPosture) {
            if (pinchCandidateStartAt == 0L) pinchCandidateStartAt = nowMs
            if (nowMs - pinchCandidateStartAt >= 120L) {
                state = ControllerState.PINCH_DRAG
                stateEnteredAt = nowMs
                pinchAnchorY = pts[8].y
                lastVolTickAt = 0L
                swipeStart = null
                clearHoldTimers()
                return Output(state, null, pts, palmScale, measurement)
            }
        } else {
            pinchCandidateStartAt = 0L
        }

        if (config.enablePeacePlayPause && isPeace) {
            if (peaceStartAt == 0L) peaceStartAt = nowMs
            if (nowMs - peaceStartAt >= config.peaceHoldMs) {
                return triggerCooldown(GestureAction.PLAY_PAUSE, nowMs, pts, palmScale, measurement)
            }
        } else {
            peaceStartAt = 0L
        }

        if (config.enableFistBack && allFourCurled) {
            if (fistStartAt == 0L) fistStartAt = nowMs
            if (nowMs - fistStartAt >= config.fistHoldMs) {
                if (config.autoLearnWeights) {
                    weightManager.observeFistConfirmed(maxOf(rIndex, rMiddle, rRing, rPinky))
                }
                return triggerCooldown(GestureAction.BACK, nowMs, pts, palmScale, measurement)
            }
        } else {
            fistStartAt = 0L
        }

        return Output(state, null, pts, palmScale, measurement)
    }

    private fun triggerCooldown(
        action: GestureAction,
        nowMs: Long,
        pts: List<Point2D>,
        palmScale: Float,
        measurement: HandMeasurement
    ): Output {
        state = ControllerState.COOLDOWN
        stateEnteredAt = nowMs
        swipeStart = null
        settledSinceMs = 0L
        clearHoldTimers()
        trail.clear()
        return Output(state, action, pts, palmScale, measurement)
    }

    private fun clearHoldTimers() {
        openPalmStartAt = 0L
        indexScrollStartAt = 0L
        peaceStartAt = 0L
        fistStartAt = 0L
        pinchCandidateStartAt = 0L
    }

    private fun ratio(pts: List<Point2D>, tip: Int, pip: Int): Float =
        dist(pts[0], pts[tip]) / dist(pts[0], pts[pip]).coerceAtLeast(0.001f)

    private fun dist(a: Point2D, b: Point2D): Float = hypot(a.x - b.x, a.y - b.y)
}
