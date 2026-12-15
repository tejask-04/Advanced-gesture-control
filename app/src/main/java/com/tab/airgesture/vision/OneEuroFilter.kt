package com.tab.airgesture.vision

import com.tab.airgesture.model.Point2D
import kotlin.math.PI
import kotlin.math.abs

class OneEuroFilter1D(
    private val minCutoff: Float = 1.2f,
    private val beta: Float = 0.08f,
    private val dCutoff: Float = 1.0f
) {
    private var prevValue: Float? = null
    private var prevDerivative: Float = 0f
    private var prevTimestampMs: Long = 0L

    fun reset() {
        prevValue = null
        prevDerivative = 0f
        prevTimestampMs = 0L
    }

    fun filter(value: Float, timestampMs: Long): Float {
        val lastVal = prevValue
        if (lastVal == null) {
            prevValue = value
            prevTimestampMs = timestampMs
            return value
        }

        val dt = ((timestampMs - prevTimestampMs).coerceAtLeast(1L)) / 1000f
        prevTimestampMs = timestampMs

        val derivative = (value - lastVal) / dt
        val alphaD = alpha(dt, dCutoff)
        val smoothedDerivative = lerp(prevDerivative, derivative, alphaD)
        prevDerivative = smoothedDerivative

        val cutoff = minCutoff + beta * abs(smoothedDerivative)
        val alphaX = alpha(dt, cutoff)
        val filtered = lerp(lastVal, value, alphaX)
        prevValue = filtered
        return filtered
    }

    private fun alpha(dt: Float, cutoff: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoff)
        return 1f / (1f + tau / dt)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + t * (b - a)
}

class LandmarkOneEuroSmoother {
    private val xFilters = Array(21) { OneEuroFilter1D(minCutoff = 1.4f, beta = 0.12f) }
    private val yFilters = Array(21) { OneEuroFilter1D(minCutoff = 1.4f, beta = 0.12f) }

    fun reset() {
        for (i in 0 until 21) {
            xFilters[i].reset()
            yFilters[i].reset()
        }
    }

    fun smooth(raw: List<Point2D>, timestampMs: Long): List<Point2D> {
        if (raw.size != 21) return raw
        return List(21) { i ->
            Point2D(
                x = xFilters[i].filter(raw[i].x, timestampMs),
                y = yFilters[i].filter(raw[i].y, timestampMs)
            )
        }
    }
}
