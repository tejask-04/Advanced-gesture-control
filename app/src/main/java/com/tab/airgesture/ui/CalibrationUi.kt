package com.tab.airgesture.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.tab.airgesture.model.CalibrationTarget
import com.tab.airgesture.model.GestureConfig
import com.tab.airgesture.model.Point2D
import com.tab.airgesture.model.TelemetryState
import com.tab.airgesture.service.CalibratedWeightsPayload
import com.tab.airgesture.service.GestureActionBus
import kotlin.math.abs

@Stable
class CalibrationHolder {
    var runFullWizard by mutableStateOf(false)
    var statusMsg by mutableStateOf("")
    var calibSamples by mutableStateOf(emptyList<Float>())
    var swipePeaksSpeed by mutableStateOf(emptyList<Float>())
    var swipePeaksTravel by mutableStateOf(emptyList<Float>())
    var lastFlickCapturedMs by mutableLongStateOf(0L)

    fun start(target: CalibrationTarget, fullWizard: Boolean) {
        runFullWizard = fullWizard
        calibSamples = emptyList()
        swipePeaksSpeed = emptyList()
        swipePeaksTravel = emptyList()
        lastFlickCapturedMs = 0L
        statusMsg = "Waiting for hand..."
        GestureActionBus.updateConfig { it.copy(calibrationTarget = target) }
    }

    fun cancel() {
        runFullWizard = false
        calibSamples = emptyList()
        swipePeaksSpeed = emptyList()
        swipePeaksTravel = emptyList()
        GestureActionBus.updateConfig { it.copy(calibrationTarget = CalibrationTarget.NONE) }
    }

    fun finishOrAdvance(current: CalibrationTarget) {
        calibSamples = emptyList()
        swipePeaksSpeed = emptyList()
        swipePeaksTravel = emptyList()
        lastFlickCapturedMs = 0L
        if (!runFullWizard) {
            statusMsg = "Calibrated ${current.title}!"
            GestureActionBus.updateConfig { it.copy(calibrationTarget = CalibrationTarget.NONE) }
            return
        }
        val next = when (current) {
            CalibrationTarget.OPEN_PALM -> CalibrationTarget.SWIPE_VERTICAL
            CalibrationTarget.SWIPE_VERTICAL -> CalibrationTarget.SWIPE_HORIZONTAL
            CalibrationTarget.SWIPE_HORIZONTAL -> CalibrationTarget.PINCH
            CalibrationTarget.PINCH -> CalibrationTarget.PEACE
            CalibrationTarget.PEACE -> CalibrationTarget.FIST
            CalibrationTarget.FIST, CalibrationTarget.NONE -> CalibrationTarget.NONE
        }
        if (next == CalibrationTarget.NONE) {
            runFullWizard = false
            statusMsg = "All 6 commands calibrated and saved!"
        }
        GestureActionBus.updateConfig { it.copy(calibrationTarget = next) }
    }
}

@Composable
fun rememberCalibrationHolder(telemetry: TelemetryState, config: GestureConfig): CalibrationHolder {
    val holder = remember { CalibrationHolder() }

    LaunchedEffect(telemetry.measurement, config.calibrationTarget) {
        val target = config.calibrationTarget
        val m = telemetry.measurement ?: return@LaunchedEffect
        if (target == CalibrationTarget.NONE) return@LaunchedEffect

        val now = SystemClock.uptimeMillis()
        when (target) {
            CalibrationTarget.OPEN_PALM -> {
                if (m.speedPalmPerSec < 0.65f && m.minExtRatio > 0.98f) {
                    val updated = holder.calibSamples + m.minExtRatio
                    holder.calibSamples = updated
                    holder.statusMsg = "Hold steady: ${updated.size}/16 frames"
                    if (updated.size >= 16) {
                        val avg = updated.average().toFloat()
                        val calibratedExt = (avg * 0.90f).coerceIn(1.02f, 1.15f)
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(extendMinRatio = calibratedExt))
                        holder.finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.SWIPE_VERTICAL -> {
                if (now - holder.lastFlickCapturedMs > 450L &&
                    m.speedPalmPerSec > 0.95f &&
                    abs(m.vy) > abs(m.vx) * 1.4f &&
                    abs(m.trailDyPalm) > 0.25f
                ) {
                    holder.lastFlickCapturedMs = now
                    val speeds = holder.swipePeaksSpeed + m.speedPalmPerSec
                    val travels = holder.swipePeaksTravel + abs(m.trailDyPalm)
                    holder.swipePeaksSpeed = speeds
                    holder.swipePeaksTravel = travels
                    holder.statusMsg = "Captured vertical flick ${speeds.size}/2"
                    if (speeds.size >= 2) {
                        val minSpeed = (speeds.average().toFloat() * 0.52f).coerceIn(0.95f, 1.85f)
                        val travel = (travels.average().toFloat() * 0.65f).coerceIn(0.28f, 0.72f)
                        GestureActionBus.updateConfig {
                            it.copy(swipeMinSpeed = minSpeed, swipeThresholdPalm = travel)
                        }
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(swipeMultiplier = travel))
                        holder.finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.SWIPE_HORIZONTAL -> {
                if (now - holder.lastFlickCapturedMs > 450L &&
                    m.speedPalmPerSec > 0.95f &&
                    abs(m.vx) > abs(m.vy) * 1.4f &&
                    abs(m.trailDxPalm) > 0.25f
                ) {
                    holder.lastFlickCapturedMs = now
                    val speeds = holder.swipePeaksSpeed + m.speedPalmPerSec
                    val travels = holder.swipePeaksTravel + abs(m.trailDxPalm)
                    holder.swipePeaksSpeed = speeds
                    holder.swipePeaksTravel = travels
                    holder.statusMsg = "Captured horizontal flick ${speeds.size}/2"
                    if (speeds.size >= 2) {
                        val minSpeed = ((config.swipeMinSpeed + speeds.average().toFloat() * 0.52f) * 0.5f)
                            .coerceIn(0.95f, 1.85f)
                        val travel = ((config.swipeThresholdPalm + travels.average().toFloat() * 0.65f) * 0.5f)
                            .coerceIn(0.28f, 0.72f)
                        GestureActionBus.updateConfig {
                            it.copy(swipeMinSpeed = minSpeed, swipeThresholdPalm = travel)
                        }
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(swipeMultiplier = travel))
                        holder.finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.PINCH -> {
                if (m.speedPalmPerSec < 0.65f && m.pinchRatio < 0.42f) {
                    val updated = holder.calibSamples + m.pinchRatio
                    holder.calibSamples = updated
                    holder.statusMsg = "Hold pinch steady: ${updated.size}/16 frames"
                    if (updated.size >= 16) {
                        val avgPinch = updated.average().toFloat()
                        val thresh = (avgPinch + 0.08f).coerceIn(0.20f, 0.38f)
                        GestureActionBus.updateConfig { it.copy(pinchThreshold = thresh) }
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(pinchEnterThreshold = thresh))
                        holder.finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.PEACE -> {
                if (m.speedPalmPerSec < 0.65f && m.indexExtRatio > 1.02f && m.middleExtRatio > 1.02f &&
                    m.ringCurlRatio < 1.01f && m.pinkyCurlRatio < 1.01f
                ) {
                    val updated = holder.calibSamples + maxOf(m.ringCurlRatio, m.pinkyCurlRatio)
                    holder.calibSamples = updated
                    holder.statusMsg = "Hold Peace sign: ${updated.size}/16 frames"
                    if (updated.size >= 16) {
                        val avgCurl = updated.average().toFloat()
                        val curlThresh = (avgCurl + 0.04f).coerceIn(0.84f, 0.97f)
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(curlMaxRatio = curlThresh))
                        holder.finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.FIST -> {
                if (m.speedPalmPerSec < 0.65f && m.maxCurlRatio < 1.02f) {
                    val updated = holder.calibSamples + m.maxCurlRatio
                    holder.calibSamples = updated
                    holder.statusMsg = "Hold tight fist: ${updated.size}/16 frames"
                    if (updated.size >= 16) {
                        val avgCurl = updated.average().toFloat()
                        val curlThresh = (avgCurl + 0.04f).coerceIn(0.84f, 0.97f)
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(curlMaxRatio = curlThresh))
                        holder.finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.NONE -> Unit
        }
    }
    return holder
}

@Composable
fun CalibrationWizardCard(holder: CalibrationHolder, telemetry: TelemetryState, config: GestureConfig) {
    val target = config.calibrationTarget
    val progress = when (target) {
        CalibrationTarget.SWIPE_VERTICAL, CalibrationTarget.SWIPE_HORIZONTAL ->
            (holder.swipePeaksSpeed.size / 2f).coerceIn(0f, 1f)
        else -> (holder.calibSamples.size / 16f).coerceIn(0f, 1f)
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF172554))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(target.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(target.instruction, style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Text(holder.statusMsg, style = MaterialTheme.typography.bodySmall, color = Color(0xFF93C5FD))
            HandSkeletonBox(landmarks = telemetry.landmarks, heightDp = 150)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { holder.cancel() }) { Text("Cancel") }
                if (holder.runFullWizard) {
                    TextButton(onClick = { holder.finishOrAdvance(target) }) { Text("Skip Step") }
                }
            }
        }
    }
}

@Composable
fun CalibrationControlsCard(
    holder: CalibrationHolder,
    telemetry: TelemetryState,
    config: GestureConfig,
    running: Boolean
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Command Calibration & Controls", style = MaterialTheme.typography.titleMedium)

            Button(
                enabled = running,
                modifier = Modifier.fillMaxWidth(),
                onClick = { holder.start(CalibrationTarget.OPEN_PALM, fullWizard = true) }
            ) {
                Text(if (running) "Calibrate All 6 Commands (Guided)" else "Tap Start Above to Calibrate")
            }

            if (holder.statusMsg.isNotEmpty() && config.calibrationTarget == CalibrationTarget.NONE) {
                Text(holder.statusMsg, style = MaterialTheme.typography.bodySmall, color = Color(0xFF4ADE80))
            }

            val lw = telemetry.learnedWeights
            ToggleRow("Auto-Learn Jitter & Anatomy", config.autoLearnWeights) { v ->
                GestureActionBus.updateConfig { it.copy(autoLearnWeights = v) }
            }
            Text(
                "Profile: Extend>${"%.2f".format(lw.extendMinRatio)} • Curl<${"%.2f".format(lw.curlMaxRatio)} • " +
                    "Pinch<${"%.2f".format(lw.pinchEnterThreshold)} • Filter=${"%.2f".format(lw.filterMinCutoff)}Hz (${lw.samplesLearned} samples)",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF94A3B8)
            )
            OutlinedButton(onClick = { GestureActionBus.requestResetWeights() }) {
                Text("Reset Learned Profile")
            }

            HorizontalDivider()

            CommandCalibrateHeader("1. Open Palm (Ready Clutch)", enabled = running) {
                holder.start(CalibrationTarget.OPEN_PALM, fullWizard = false)
            }
            Text("Hold Duration: ${config.armHoldMs} ms")
            Slider(
                value = config.armHoldMs.toFloat(),
                onValueChange = { v -> GestureActionBus.updateConfig { it.copy(armHoldMs = v.toLong()) } },
                valueRange = 250f..900f
            )

            HorizontalDivider()

            CommandCalibrateHeader("2. Swipe Up / Down (Scroll)", enabled = running) {
                holder.start(CalibrationTarget.SWIPE_VERTICAL, fullWizard = false)
            }
            ToggleRow("Enable Vertical Scroll", config.enableSwipeUpDown) { v ->
                GestureActionBus.updateConfig { it.copy(enableSwipeUpDown = v) }
            }
            ToggleRow("Invert Vertical Scroll", config.invertScroll) { v ->
                GestureActionBus.updateConfig { it.copy(invertScroll = v) }
            }

            CommandCalibrateHeader("3. Swipe Left / Right (Page / Slide)", enabled = running) {
                holder.start(CalibrationTarget.SWIPE_HORIZONTAL, fullWizard = false)
            }
            ToggleRow("Enable Horizontal Swipe", config.enableSwipeLeftRight) { v ->
                GestureActionBus.updateConfig { it.copy(enableSwipeLeftRight = v) }
            }
            Text("Flick Speed Gate: ${"%.2f".format(config.swipeMinSpeed)}x palm/s")
            Slider(
                value = config.swipeMinSpeed,
                onValueChange = { v -> GestureActionBus.updateConfig { it.copy(swipeMinSpeed = v) } },
                valueRange = 0.85f..2.20f
            )
            Text("Flick Travel Distance: ${"%.2f".format(config.swipeThresholdPalm)}x palm")
            Slider(
                value = config.swipeThresholdPalm,
                onValueChange = { v -> GestureActionBus.updateConfig { it.copy(swipeThresholdPalm = v) } },
                valueRange = 0.25f..0.85f
            )
            Text("Cooldown Lockout: ${config.cooldownMs} ms")
            Slider(
                value = config.cooldownMs.toFloat(),
                onValueChange = { v -> GestureActionBus.updateConfig { it.copy(cooldownMs = v.toLong()) } },
                valueRange = 350f..1400f
            )

            HorizontalDivider()

            CommandCalibrateHeader("4. Pinch & Drag (Volume)", enabled = running) {
                holder.start(CalibrationTarget.PINCH, fullWizard = false)
            }
            ToggleRow("Enable Pinch Volume", config.enablePinchVolume) { v ->
                GestureActionBus.updateConfig { it.copy(enablePinchVolume = v) }
            }
            Text("Pinch Gap Threshold: ${"%.2f".format(config.pinchThreshold)}x palm")
            Slider(
                value = config.pinchThreshold,
                onValueChange = { v -> GestureActionBus.updateConfig { it.copy(pinchThreshold = v) } },
                valueRange = 0.18f..0.40f
            )
            Text("Volume Step Base Interval: ${config.volumeTickBaseMs} ms")
            Slider(
                value = config.volumeTickBaseMs.toFloat(),
                onValueChange = { v -> GestureActionBus.updateConfig { it.copy(volumeTickBaseMs = v.toLong()) } },
                valueRange = 160f..500f
            )

            HorizontalDivider()

            CommandCalibrateHeader("5. Peace Sign (Play / Pause)", enabled = running) {
                holder.start(CalibrationTarget.PEACE, fullWizard = false)
            }
            ToggleRow("Enable Peace → Play/Pause", config.enablePeacePlayPause) { v ->
                GestureActionBus.updateConfig { it.copy(enablePeacePlayPause = v) }
            }
            Text("Peace Hold Duration: ${config.peaceHoldMs} ms")
            Slider(
                value = config.peaceHoldMs.toFloat(),
                onValueChange = { v -> GestureActionBus.updateConfig { it.copy(peaceHoldMs = v.toLong()) } },
                valueRange = 220f..850f
            )

            HorizontalDivider()

            CommandCalibrateHeader("6. Closed Fist (Back)", enabled = running) {
                holder.start(CalibrationTarget.FIST, fullWizard = false)
            }
            ToggleRow("Enable Fist → Back", config.enableFistBack) { v ->
                GestureActionBus.updateConfig { it.copy(enableFistBack = v) }
            }
            Text("Fist Hold Duration: ${config.fistHoldMs} ms")
            Slider(
                value = config.fistHoldMs.toFloat(),
                onValueChange = { v -> GestureActionBus.updateConfig { it.copy(fistHoldMs = v.toLong()) } },
                valueRange = 350f..1100f
            )

            HorizontalDivider()

            Text("Ultrawide ROI Crop: ${(config.roiScale * 100).toInt()}%")
            Slider(
                value = config.roiScale,
                onValueChange = { v -> GestureActionBus.updateConfig { it.copy(roiScale = v) } },
                valueRange = 0.50f..1.0f
            )
            ToggleRow("Experimental Mali GPU Delegate", config.useGpuDelegate) { v ->
                GestureActionBus.updateConfig { it.copy(useGpuDelegate = v) }
            }
            ToggleRow("Show Live Landmark Preview", config.showDebugLandmarks) { v ->
                GestureActionBus.updateConfig { it.copy(showDebugLandmarks = v) }
            }
        }
    }
}

@Composable
fun HandSkeletonBox(landmarks: List<Point2D>, heightDp: Int) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .background(Color(0xFF12141A), RoundedCornerShape(12.dp))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (landmarks.size == 21) {
                HandLandmarker.HAND_CONNECTIONS.forEach { conn ->
                    val s = landmarks[conn.start()]
                    val e = landmarks[conn.end()]
                    drawLine(
                        color = Color(0xFF38BDF8),
                        start = Offset(s.x * size.width, s.y * size.height),
                        end = Offset(e.x * size.width, e.y * size.height),
                        strokeWidth = 4f
                    )
                }
                landmarks.forEachIndexed { idx, p ->
                    drawCircle(
                        color = if (idx == 4 || idx == 8) Color(0xFFFACC15) else Color(0xFF34D399),
                        radius = 6f,
                        center = Offset(p.x * size.width, p.y * size.height)
                    )
                }
            }
        }
    }
}

@Composable
private fun CommandCalibrateHeader(title: String, enabled: Boolean, onCalibrate: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        OutlinedButton(enabled = enabled, onClick = onCalibrate) {
            Text("Calibrate")
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
