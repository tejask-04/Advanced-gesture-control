package com.tab.airgesture.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.tab.airgesture.model.CalibrationTarget
import com.tab.airgesture.model.ControllerState
import com.tab.airgesture.ui.MainActivity
import com.tab.airgesture.vision.AdaptiveWeightManager
import com.tab.airgesture.vision.FaceEyeEngine
import com.tab.airgesture.vision.GestureClassifier
import com.tab.airgesture.vision.HandLandmarkerEngine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

class AirGestureCameraService : LifecycleService() {

    private val analyzerExecutor = Executors.newSingleThreadExecutor()
    private lateinit var weightManager: AdaptiveWeightManager
    private lateinit var classifier: GestureClassifier
    private lateinit var engine: HandLandmarkerEngine
    private lateinit var faceEyeEngine: FaceEyeEngine

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var isUserPaused = false
    private var lastAnalyzedFrameMs = 0L
    private var lastEyeFrameMs = 0L
    private var lastHandSeenMs = 0L
    private var fpsWindowStart = 0L
    private var fpsFrames = 0
    private var currentFps = 0

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    unbindCamera()
                    GestureActionBus.updateTelemetry { it.copy(state = ControllerState.PAUSED_SCREEN_OFF) }
                }
                Intent.ACTION_USER_PRESENT -> {
                    if (!isUserPaused) bindCamera()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForegroundCompat()

        weightManager = AdaptiveWeightManager(this)
        classifier = GestureClassifier(weightManager)
        GestureActionBus.updateTelemetry { it.copy(learnedWeights = weightManager.current) }

        lifecycleScope.launch {
            GestureActionBus.resetWeightsEvents.collect {
                val reset = weightManager.reset()
                GestureActionBus.updateTelemetry { it.copy(learnedWeights = reset) }
            }
        }

        lifecycleScope.launch {
            GestureActionBus.applyCalibrationEvents.collect { p ->
                val updated = weightManager.applyCalibrated(
                    extendMinRatio = p.extendMinRatio,
                    curlMaxRatio = p.curlMaxRatio,
                    pinchEnterThreshold = p.pinchEnterThreshold,
                    swipeMultiplier = p.swipeMultiplier
                )
                GestureActionBus.updateTelemetry { it.copy(learnedWeights = updated) }
            }
        }

        faceEyeEngine = FaceEyeEngine(
            context = this,
            configProvider = { GestureActionBus.config.value }
        ) { action, status ->
            val cfg = GestureActionBus.config.value
            if (cfg.calibrationTarget == CalibrationTarget.NONE && action != null) {
                GestureActionBus.emitAction(action)
            }
            GestureActionBus.updateTelemetry {
                it.copy(
                    eyeStatus = status,
                    lastAction = action?.name ?: it.lastAction
                )
            }
        }
        faceEyeEngine.init()

        engine = HandLandmarkerEngine(this) { points, latencyMs, delegateName ->
            val now = SystemClock.uptimeMillis()
            val cfg = GestureActionBus.config.value

            if (points.isNotEmpty()) lastHandSeenMs = now

            val out = if (points.isEmpty()) {
                classifier.onNoHand(now, cfg.cooldownMs)
            } else {
                classifier.process(points, now, cfg)
            }

            if (cfg.calibrationTarget == CalibrationTarget.NONE) {
                out.action?.let { GestureActionBus.emitAction(it) }
            }

            fpsFrames++
            if (now - fpsWindowStart >= 1_000L) {
                currentFps = fpsFrames
                fpsFrames = 0
                fpsWindowStart = now
            }

            val eyeLabel = when {
                !cfg.enableEyeComplement -> "Off"
                points.isNotEmpty() -> "Yielded (Hand)"
                else -> GestureActionBus.telemetry.value.eyeStatus
            }

            GestureActionBus.updateTelemetry {
                it.copy(
                    state = if (isUserPaused) ControllerState.PAUSED_USER else out.state,
                    activeDelegate = delegateName,
                    inferenceMs = latencyMs,
                    fps = currentFps,
                    eyeStatus = eyeLabel,
                    lastAction = out.action?.name ?: it.lastAction,
                    landmarks = out.smoothedLandmarks,
                    palmScale = out.palmScale,
                    measurement = out.measurement,
                    learnedWeights = weightManager.current
                )
            }
        }

        engine.init(preferGpu = GestureActionBus.config.value.useGpuDelegate)

        lifecycleScope.launch {
            GestureActionBus.config
                .map { it.useGpuDelegate }
                .distinctUntilChanged()
                .collect { useGpu ->
                    engine.init(preferGpu = useGpu)
                }
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, filter)
        bindCamera()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_PAUSE -> {
                isUserPaused = true
                classifier.resetToIdle(SystemClock.uptimeMillis())
                GestureActionBus.updateTelemetry { it.copy(state = ControllerState.PAUSED_USER) }
                refreshNotification()
            }
            ACTION_RESUME -> {
                isUserPaused = false
                if (boundCamera == null) bindCamera()
                GestureActionBus.updateTelemetry { it.copy(state = ControllerState.IDLE) }
                refreshNotification()
            }
            ACTION_STOP -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()

                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                analysis.setAnalyzer(analyzerExecutor) { proxy ->
                    if (isUserPaused) {
                        proxy.close()
                        return@setAnalyzer
                    }
                    val now = SystemClock.uptimeMillis()
                    val cfg = GestureActionBus.config.value
                    val currentState = GestureActionBus.telemetry.value.state
                    val isCalibrating = cfg.calibrationTarget != CalibrationTarget.NONE

                    // Additive Eye Complement runs ONLY when hand is absent (IDLE) & never competes with active hand gestures
                    val shouldRunEye = cfg.enableEyeComplement &&
                        !isCalibrating &&
                        currentState == ControllerState.IDLE &&
                        (now - lastHandSeenMs > 450L) &&
                        (now - lastEyeFrameMs >= 145L) &&
                        !faceEyeEngine.isBusy()

                    if (shouldRunEye) {
                        lastEyeFrameMs = now
                        faceEyeEngine.processFrame(proxy)
                        return@setAnalyzer
                    }

                    val minIntervalMs = if (currentState == ControllerState.IDLE && !isCalibrating) 95L else 25L
                    if (now - lastAnalyzedFrameMs < minIntervalMs) {
                        proxy.close()
                        return@setAnalyzer
                    }
                    lastAnalyzedFrameMs = now
                    engine.processFrame(proxy, cfg.roiScale)
                }

                val camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
                boundCamera = camera

                camera.cameraInfo.cameraState.observe(this) { camState ->
                    if (camState.type == CameraState.Type.CLOSED && camState.error != null) {
                        GestureActionBus.updateTelemetry { it.copy(state = ControllerState.PAUSED_CAMERA_IN_USE) }
                    }
                }

                GestureActionBus.updateTelemetry { it.copy(state = ControllerState.IDLE) }
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to bind CameraX", t)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun unbindCamera() {
        cameraProvider?.unbindAll()
        boundCamera = null
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun refreshNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val toggleAction = if (isUserPaused) ACTION_RESUME else ACTION_PAUSE
        val toggleTitle = if (isUserPaused) "Resume" else "Pause"
        val togglePending = PendingIntent.getService(
            this, 1, Intent(this, AirGestureCameraService::class.java).setAction(toggleAction), PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this, 2, Intent(this, AirGestureCameraService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("AirGesture Controller")
            .setContentText(if (isUserPaused) "Paused (camera idle)" else "Monitoring Hand + Eye")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, toggleTitle, togglePending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "AirGesture Camera Service", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(screenReceiver)
        unbindCamera()
        engine.close()
        faceEyeEngine.close()
        analyzerExecutor.shutdown()
        GestureActionBus.updateTelemetry {
            it.copy(state = ControllerState.STOPPED, landmarks = emptyList(), fps = 0, eyeStatus = "Off", measurement = null)
        }
    }

    companion object {
        private const val TAG = "AirGestureCameraSvc"
        private const val CHANNEL_ID = "air_gesture_cam"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_PAUSE = "com.tab.airgesture.PAUSE"
        const val ACTION_RESUME = "com.tab.airgesture.RESUME"
        const val ACTION_STOP = "com.tab.airgesture.STOP"
    }
}
