package com.tab.airgesture.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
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
import com.tab.airgesture.model.ControllerState
import com.tab.airgesture.service.AirGestureCameraService
import com.tab.airgesture.service.GestureActionBus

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

        // Status + Controls
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "State: ${telemetry.state}  •  ${telemetry.fps} FPS  •  ${telemetry.inferenceMs} ms (${telemetry.activeDelegate})",
                    style = MaterialTheme.typography.titleSmall
                )
                Text("Last Action: ${telemetry.lastAction}", style = MaterialTheme.typography.bodyMedium)

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val running = telemetry.state != ControllerState.STOPPED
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
                            context.startService(
                                Intent(context, AirGestureCameraService::class.java)
                                    .setAction(AirGestureCameraService.ACTION_STOP)
                            )
                        }
                    ) { Text("Stop") }
                }
            }
        }

        // Built-in Horizontal Carousel + Vertical Scroll Sandbox
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Swipe Test Strip (Flick Left/Right or Up/Down)", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(15) { index ->
                        Box(
                            modifier = Modifier
                                .size(width = 140.dp, height = 76.dp)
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
                    }
                }

                if (!isBatteryUnrestricted) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("One UI Battery: Restricted")
                        OutlinedButton(onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                }
                            )
                        }) { Text("Set Unrestricted") }
                    }
                }
            }
        }

        // Live Landmark Canvas
        if (config.showDebugLandmarks) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Live Hand Landmark Preview (ROI Normalized)", style = MaterialTheme.typography.titleSmall)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp)
                            .background(Color(0xFF12141A), RoundedCornerShape(12.dp))
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val pts = telemetry.landmarks
                            if (pts.size == 21) {
                                HandLandmarker.HAND_CONNECTIONS.forEach { conn ->
                                    val s = pts[conn.start()]
                                    val e = pts[conn.end()]
                                    drawLine(
                                        color = Color(0xFF38BDF8),
                                        start = Offset(s.x * size.width, s.y * size.height),
                                        end = Offset(e.x * size.width, e.y * size.height),
                                        strokeWidth = 4f
                                    )
                                }
                                pts.forEachIndexed { idx, p ->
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
            }
        }

        // Self-Learning & Calibration
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Self-Learning & Calibration", style = MaterialTheme.typography.titleMedium)

                val lw = telemetry.learnedWeights
                ToggleRow("Auto-Learn Jitter & Anatomy", config.autoLearnWeights) { v ->
                    GestureActionBus.updateConfig { it.copy(autoLearnWeights = v) }
                }
                Text(
                    "Learned: Filter=${"%.2f".format(lw.filterMinCutoff)}Hz • Pinch=${"%.2f".format(lw.pinchEnterThreshold)} • " +
                        "Curl<${"%.2f".format(lw.curlMaxRatio)} (${lw.samplesLearned} samples)",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF94A3B8)
                )
                OutlinedButton(onClick = { GestureActionBus.requestResetWeights() }) {
                    Text("Reset Learned Profile")
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                Text("Ultrawide ROI Crop: ${(config.roiScale * 100).toInt()}%")
                Slider(
                    value = config.roiScale,
                    onValueChange = { v -> GestureActionBus.updateConfig { it.copy(roiScale = v) } },
                    valueRange = 0.50f..1.0f
                )

                Text("Flick Travel Threshold: ${"%.2f".format(config.swipeThresholdPalm)}x palm")
                Slider(
                    value = config.swipeThresholdPalm,
                    onValueChange = { v -> GestureActionBus.updateConfig { it.copy(swipeThresholdPalm = v) } },
                    valueRange = 0.25f..0.90f
                )

                Text("Cooldown Lockout: ${config.cooldownMs} ms")
                Slider(
                    value = config.cooldownMs.toFloat(),
                    onValueChange = { v -> GestureActionBus.updateConfig { it.copy(cooldownMs = v.toLong()) } },
                    valueRange = 400f..1500f
                )

                ToggleRow("Invert Vertical Scroll", config.invertScroll) { v ->
                    GestureActionBus.updateConfig { it.copy(invertScroll = v) }
                }
                ToggleRow("Experimental Mali GPU Delegate", config.useGpuDelegate) { v ->
                    GestureActionBus.updateConfig { it.copy(useGpuDelegate = v) }
                }
                ToggleRow("Show Live Landmark Preview", config.showDebugLandmarks) { v ->
                    GestureActionBus.updateConfig { it.copy(showDebugLandmarks = v) }
                }
                ToggleRow("Peace Sign → Play/Pause", config.enablePeacePlayPause) { v ->
                    GestureActionBus.updateConfig { it.copy(enablePeacePlayPause = v) }
                }
                ToggleRow("Closed Fist → Back", config.enableFistBack) { v ->
                    GestureActionBus.updateConfig { it.copy(enableFistBack = v) }
                }
            }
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
