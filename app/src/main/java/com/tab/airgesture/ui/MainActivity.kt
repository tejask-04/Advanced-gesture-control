package com.tab.airgesture.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.tab.airgesture.model.CalibrationTarget
import com.tab.airgesture.model.ControllerState
import com.tab.airgesture.model.Point2D
import com.tab.airgesture.service.AirGestureCameraService
import com.tab.airgesture.service.CalibratedWeightsPayload
import com.tab.airgesture.service.GestureActionBus
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AirGestureDashboard()
                }
            }
        }
    }
}

@Composable
fun AirGestureDashboard() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val telemetry by GestureActionBus.telemetry.collectAsStateWithLifecycle()
    val config by GestureActionBus.config.collectAsStateWithLifecycle()

    val powerManager = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager }

    var hasCamera by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var isBatteryUnrestricted by remember {
        mutableStateOf(powerManager.isIgnoringBatteryOptimizations(context.packageName))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                isBatteryUnrestricted = powerManager.isIgnoringBatteryOptimizations(context.packageName)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasCamera = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    // Guided Calibration State
    var runFullWizard by remember { mutableStateOf(false) }
    var calibrationStatusMsg by remember { mutableStateOf("") }
    var calibSamples by remember { mutableStateOf(emptyList<Float>()) }
    var swipePeaksSpeed by remember { mutableStateOf(emptyList<Float>()) }
    var swipePeaksTravel by remember { mutableStateOf(emptyList<Float>()) }
    var lastFlickCapturedMs by remember { mutableLongStateOf(0L) }

    fun startCalibration(target: CalibrationTarget, fullWizard: Boolean) {
        runFullWizard = fullWizard
        calibSamples = emptyList()
        swipePeaksSpeed = emptyList()
        swipePeaksTravel = emptyList()
        lastFlickCapturedMs = 0L
        calibrationStatusMsg = "Waiting for hand..."
        GestureActionBus.updateConfig { it.copy(calibrationTarget = target) }
    }

    fun finishOrAdvance(current: CalibrationTarget) {
        calibSamples = emptyList()
        swipePeaksSpeed = emptyList()
        swipePeaksTravel = emptyList()
        lastFlickCapturedMs = 0L
        if (!runFullWizard) {
            calibrationStatusMsg = "Calibrated ${current.title}!"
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
            calibrationStatusMsg = "All 6 commands calibrated and saved!"
        }
        GestureActionBus.updateConfig { it.copy(calibrationTarget = next) }
    }

    // Collect live calibration samples when a target is active
    LaunchedEffect(telemetry.measurement, config.calibrationTarget) {
        val target = config.calibrationTarget
        val m = telemetry.measurement ?: return@LaunchedEffect
        if (target == CalibrationTarget.NONE) return@LaunchedEffect

        val now = SystemClock.uptimeMillis()
        when (target) {
            CalibrationTarget.OPEN_PALM -> {
                if (m.speedPalmPerSec < 0.65f && m.minExtRatio > 0.98f) {
                    val updated = calibSamples + m.minExtRatio
                    calibSamples = updated
                    calibrationStatusMsg = "Hold steady: ${updated.size}/16 frames"
                    if (updated.size >= 16) {
                        val avg = updated.average().toFloat()
                        val calibratedExt = (avg * 0.90f).coerceIn(1.02f, 1.15f)
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(extendMinRatio = calibratedExt))
                        finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.SWIPE_VERTICAL -> {
                if (now - lastFlickCapturedMs > 450L &&
                    m.speedPalmPerSec > 0.95f &&
                    abs(m.vy) > abs(m.vx) * 1.4f &&
                    abs(m.trailDyPalm) > 0.25f
                ) {
                    lastFlickCapturedMs = now
                    val speeds = swipePeaksSpeed + m.speedPalmPerSec
                    val travels = swipePeaksTravel + abs(m.trailDyPalm)
                    swipePeaksSpeed = speeds
                    swipePeaksTravel = travels
                    calibrationStatusMsg = "Captured vertical flick ${speeds.size}/2"
                    if (speeds.size >= 2) {
                        val minSpeed = (speeds.average().toFloat() * 0.52f).coerceIn(0.95f, 1.85f)
                        val travel = (travels.average().toFloat() * 0.65f).coerceIn(0.28f, 0.72f)
                        GestureActionBus.updateConfig {
                            it.copy(swipeMinSpeed = minSpeed, swipeThresholdPalm = travel)
                        }
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(swipeMultiplier = travel))
                        finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.SWIPE_HORIZONTAL -> {
                if (now - lastFlickCapturedMs > 450L &&
                    m.speedPalmPerSec > 0.95f &&
                    abs(m.vx) > abs(m.vy) * 1.4f &&
                    abs(m.trailDxPalm) > 0.25f
                ) {
                    lastFlickCapturedMs = now
                    val speeds = swipePeaksSpeed + m.speedPalmPerSec
                    val travels = swipePeaksTravel + abs(m.trailDxPalm)
                    swipePeaksSpeed = speeds
                    swipePeaksTravel = travels
                    calibrationStatusMsg = "Captured horizontal flick ${speeds.size}/2"
                    if (speeds.size >= 2) {
                        val minSpeed = ((config.swipeMinSpeed + speeds.average().toFloat() * 0.52f) * 0.5f)
                            .coerceIn(0.95f, 1.85f)
                        val travel = ((config.swipeThresholdPalm + travels.average().toFloat() * 0.65f) * 0.5f)
                            .coerceIn(0.28f, 0.72f)
                        GestureActionBus.updateConfig {
                            it.copy(swipeMinSpeed = minSpeed, swipeThresholdPalm = travel)
                        }
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(swipeMultiplier = travel))
                        finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.PINCH -> {
                if (m.speedPalmPerSec < 0.65f && m.pinchRatio < 0.42f) {
                    val updated = calibSamples + m.pinchRatio
                    calibSamples = updated
                    calibrationStatusMsg = "Hold pinch steady: ${updated.size}/16 frames"
                    if (updated.size >= 16) {
                        val avgPinch = updated.average().toFloat()
                        val thresh = (avgPinch + 0.08f).coerceIn(0.20f, 0.38f)
                        GestureActionBus.updateConfig { it.copy(pinchThreshold = thresh) }
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(pinchEnterThreshold = thresh))
                        finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.PEACE -> {
                if (m.speedPalmPerSec < 0.65f && m.indexExtRatio > 1.02f && m.middleExtRatio > 1.02f &&
                    m.ringCurlRatio < 1.01f && m.pinkyCurlRatio < 1.01f
                ) {
                    val updated = calibSamples + maxOf(m.ringCurlRatio, m.pinkyCurlRatio)
                    calibSamples = updated
                    calibrationStatusMsg = "Hold Peace sign: ${updated.size}/16 frames"
                    if (updated.size >= 16) {
                        val avgCurl = updated.average().toFloat()
                        val curlThresh = (avgCurl + 0.04f).coerceIn(0.84f, 0.97f)
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(curlMaxRatio = curlThresh))
                        finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.FIST -> {
                if (m.speedPalmPerSec < 0.65f && m.maxCurlRatio < 1.02f) {
                    val updated = calibSamples + m.maxCurlRatio
                    calibSamples = updated
                    calibrationStatusMsg = "Hold tight fist: ${updated.size}/16 frames"
                    if (updated.size >= 16) {
                        val avgCurl = updated.average().toFloat()
                        val curlThresh = (avgCurl + 0.04f).coerceIn(0.84f, 0.97f)
                        GestureActionBus.applyCalibratedWeights(CalibratedWeightsPayload(curlMaxRatio = curlThresh))
                        finishOrAdvance(target)
                    }
                }
            }

            CalibrationTarget.NONE -> Unit
        }
    }

    val running = telemetry.state != ControllerState.STOPPED

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            "AirGesture Controller (Tab S9 FE)",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        // Active Calibration Wizard Panel
        if (config.calibrationTarget != CalibrationTarget.NONE) {
            val target = config.calibrationTarget
            val progress = when (target) {
                CalibrationTarget.SWIPE_VERTICAL, CalibrationTarget.SWIPE_HORIZONTAL ->
                    (swipePeaksSpeed.size / 2f).coerceIn(0f, 1f)
                else -> (calibSamples.size / 16f).coerceIn(0f, 1f)
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF172554))
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(target.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(target.instruction, style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text(calibrationStatusMsg, style = MaterialTheme.typography.bodySmall, color = Color(0xFF93C5FD))
                    HandSkeletonBox(landmarks = telemetry.landmarks, heightDp = 150)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = {
                            runFullWizard = false
                            GestureActionBus.updateConfig { it.copy(calibrationTarget = CalibrationTarget.NONE) }
                        }) { Text("Cancel") }
                        if (runFullWizard) {
                            TextButton(onClick = { finishOrAdvance(target) }) { Text("Skip Step") }
                        }
                    }
                }
            }
        }

        // Status + Controls
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "State: ${telemetry.state}  •  ${telemetry.fps} FPS  •  ${telemetry.inferenceMs} ms (${telemetry.activeDelegate})",
                    style = MaterialTheme.typography.titleSmall
                )
                Text("Last Action: ${telemetry.lastAction}", style = MaterialTheme.typography.bodyMedium)

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        enabled = hasCamera && !running,
                        onClick = {
                            ContextCompat.startForegroundService(
                                context,
                                Intent(context, AirGestureCameraService::class.java)
                            )
                        }
                    ) { Text("Start") }

                    OutlinedButton(
                        enabled = running,
                        onClick = {
                            val action = if (telemetry.state == ControllerState.PAUSED_USER) {
                                AirGestureCameraService.ACTION_RESUME
                            } else {
                                AirGestureCameraService.ACTION_PAUSE
                            }
                            context.startService(
                                Intent(context, AirGestureCameraService::class.java).setAction(action)
                            )
                        }
                    ) {
                        Text(if (telemetry.state == ControllerState.PAUSED_USER) "Resume" else "Pause")
                    }

                    OutlinedButton(
                        enabled = running,
                        onClick = {
                            GestureActionBus.updateConfig { it.copy(calibrationTarget = CalibrationTarget.NONE) }
                            context.startService(
                                Intent(context, AirGestureCameraService::class.java)
                                    .setAction(AirGestureCameraService.ACTION_STOP)
                            )
                        }
                    ) { Text("Stop") }
                }
            }
        }

        // Built-in Swipe Test Strip
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Swipe Test Strip (Flick Left/Right or Up/Down)", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(15) { index ->
                        Box(
                            modifier = Modifier
                                .size(width = 140.dp, height = 72.dp)
                                .background(
                                    if (index % 2 == 0) Color(0xFF1E3A5F) else Color(0xFF284B63),
                                    RoundedCornerShape(10.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Card #${index + 1}", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // Permissions & One UI Setup
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Permissions & One UI Setup", style = MaterialTheme.typography.titleMedium)

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (hasCamera) "Camera: Granted" else "Camera: Required")
                    if (!hasCamera) {
                        Button(onClick = {
                            val perms = buildList {
                                add(Manifest.permission.CAMERA)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    add(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }.toTypedArray()
                            permLauncher.launch(perms)
                        }) { Text("Grant") }
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (telemetry.isAccessibilityConnected) "Accessibility: Active" else "Accessibility: Disabled")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                }
                            )
                        }) { Text("App Info (Restricted)") }
                        Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }) { Text("Open Settings") }
