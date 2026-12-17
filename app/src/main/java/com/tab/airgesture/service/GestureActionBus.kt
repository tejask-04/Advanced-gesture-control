package com.tab.airgesture.service

import com.tab.airgesture.model.GestureAction
import com.tab.airgesture.model.GestureConfig
import com.tab.airgesture.model.TelemetryState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class CalibratedWeightsPayload(
    val extendMinRatio: Float? = null,
    val curlMaxRatio: Float? = null,
    val pinchEnterThreshold: Float? = null,
    val swipeMultiplier: Float? = null
)

object GestureActionBus {
    private val _config = MutableStateFlow(GestureConfig())
    val config = _config.asStateFlow()

    private val _telemetry = MutableStateFlow(TelemetryState())
    val telemetry = _telemetry.asStateFlow()

    private val _actions = MutableSharedFlow<GestureAction>(extraBufferCapacity = 16)
    val actions = _actions.asSharedFlow()

    private val _resetWeightsEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val resetWeightsEvents = _resetWeightsEvents.asSharedFlow()

    private val _applyCalibrationEvents = MutableSharedFlow<CalibratedWeightsPayload>(extraBufferCapacity = 8)
    val applyCalibrationEvents = _applyCalibrationEvents.asSharedFlow()

    fun updateConfig(transform: (GestureConfig) -> GestureConfig) {
        _config.update(transform)
    }

    fun updateTelemetry(transform: (TelemetryState) -> TelemetryState) {
        _telemetry.update(transform)
    }

    fun emitAction(action: GestureAction) {
        _actions.tryEmit(action)
    }

    fun requestResetWeights() {
        _resetWeightsEvents.tryEmit(Unit)
    }

    fun applyCalibratedWeights(payload: CalibratedWeightsPayload) {
        _applyCalibrationEvents.tryEmit(payload)
    }
}
