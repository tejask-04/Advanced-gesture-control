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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tab.airgesture.model.CalibrationTarget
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

    val calibHolder = rememberCalibrationHolder(telemetry = telemetry, config = config)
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

        if (config.calibrationTarget != CalibrationTarget.NONE) {
            CalibrationWizardCard(holder = calibHolder, telemetry = telemetry, config = config)
        }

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
                            calibHolder.cancel()
                            context.startService(
                                Intent(context, AirGestureCameraService::class.java)
                                    .setAction(AirGestureCameraService.ACTION_STOP)
                            )
                        }
                    ) { Text("Stop") }
                }
            }
        }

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
                        }) { Text("App Info") }
                        Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }) { Text("Settings") }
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
                        }) { Text("Unrestricted") }
                    }
                }
            }
        }

        if (config.showDebugLandmarks && config.calibrationTarget == CalibrationTarget.NONE) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Live Hand Landmark Preview (ROI Normalized)", style = MaterialTheme.typography.titleSmall)
                    HandSkeletonBox(landmarks = telemetry.landmarks, heightDp = 190)
                }
            }
        }

        CalibrationControlsCard(
            holder = calibHolder,
            telemetry = telemetry,
            config = config,
            running = running
        )
    }
}
