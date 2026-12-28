// SPDX-FileCopyrightText: 2026 David Ventura
// SPDX-License-Identifier: GPL-3.0-only

package dev.davidv.motionsickness.motion

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.davidv.motionsickness.MainActivity
import dev.davidv.motionsickness.MotionApp
import dev.davidv.motionsickness.R
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * Hosts motion-cue overlays and opt-in vehicle detection. Google Play Services Activity
 * Recognition Transition API is preferred; Android LocationManager speed is retained as a
 * fallback for devices where the Play Services API is missing or invalid. Activity Recognition
 * itself does not require a Google account sign-in, but it does require working Play Services.
 */
enum class CuesState { Stopped, Monitoring, Running, Paused }

class MotionCuesService : Service() {

    private lateinit var overlay: CueOverlay
    private lateinit var sensorManager: SensorManager
    private lateinit var locationManager: LocationManager
    private var motionEstimator: MotionEstimator? = null
    private var locationListener: LocationListener? = null
    private var activityTransitionPendingIntent: PendingIntent? = null
    private var activityTransitionsRegistered = false

    private val scope = CoroutineScope(Dispatchers.Main)
    private var motionJob: Job? = null
    private var manualRequested = false
    private var autoMonitoringEnabled = false
    private var autoActivated = false
    private var highSpeedSinceMs = 0L
    private var lowSpeedSinceMs = 0L
    private var previousLocation: Location? = null
    private var cuesVisible = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        overlay = CueOverlay(this)
        sensorManager = getSystemService(SensorManager::class.java)
        locationManager = getSystemService(LocationManager::class.java)
        scope.launch {
            (application as MotionApp).settings.settings.collect {
                overlay.setDotColor(it.dotColor)
                overlay.setMode(it.mode)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch {
                    // A deliberate Stop means disable automatic monitoring too. This keeps the
                    // launcher from restoring it on the next app open.
                    (application as MotionApp).settings.update { it.copy(autoDetection = false) }
                    stopSelfCleanly()
                }
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                pause()
                return START_STICKY
            }
            ACTION_RESUME -> {
                manualRequested = true
                startManualCues()
                return START_STICKY
            }
            ACTION_START_MANUAL -> {
                manualRequested = true
                startManualCues()
                return START_STICKY
            }
            ACTION_AUTO_MONITOR -> {
                beginAutoMonitoring()
                return START_STICKY
            }
            ACTION_DISABLE_AUTO -> {
                disableAutoMonitoring()
                return if (manualRequested || cuesVisible) START_STICKY else START_NOT_STICKY
            }
            ACTION_VEHICLE_ENTER -> {
                startForegroundForCurrentMode()
                handleVehicleTransition(entered = true)
                return START_STICKY
            }
            ACTION_VEHICLE_EXIT -> {
                startForegroundForCurrentMode()
                handleVehicleTransition(entered = false)
                return START_STICKY
            }
            null -> {
                // START_STICKY restarts can arrive with a null intent after process death.
                // Restore the saved auto-monitoring preference rather than unexpectedly showing
                // cues continuously as if the user had requested manual mode.
                scope.launch {
                    val saved = (application as MotionApp).settings.settings.first()
                    if (saved.autoDetection && hasAutoDetectionPermission()) {
                        beginAutoMonitoring()
                    } else {
                        manualRequested = true
                        startManualCues()
                    }
                }
                return START_STICKY
            }
            else -> {
                manualRequested = true
                startManualCues()
                return START_STICKY
            }
        }
    }

    private fun startManualCues() {
        if (!Settings.canDrawOverlays(this)) {
            // startForegroundService() must still be promoted before this service exits.
            startForegroundForCurrentMode()
            stopForeground(STOP_FOREGROUND_REMOVE)
            _state.value = CuesState.Stopped
            stopSelf()
            return
        }
        startForegroundForCurrentMode()
        if (!startCueRendering()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            _state.value = CuesState.Stopped
            stopSelf()
        } else {
            _state.value = CuesState.Running
        }
    }

    private fun beginAutoMonitoring() {
        if (!hasAutoDetectionPermission()) {
            // Be safe if permission was revoked after the settings screen launched this service.
            startForegroundForCurrentMode()
            stopForeground(STOP_FOREGROUND_REMOVE)
            _state.value = CuesState.Stopped
            stopSelf()
            return
        }
        autoMonitoringEnabled = true
        startForegroundForCurrentMode()
        registerActivityTransitions()
        if (hasLocationPermission()) registerLocationUpdates()
        if (!cuesVisible) _state.value = CuesState.Monitoring
        startForegroundForCurrentMode()
    }

    private fun registerLocationUpdates() {
        unregisterLocationUpdates()
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                onVehicleLocation(location)
            }
            @Deprecated("Deprecated by Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        locationListener = listener

        var registered = false
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (locationManager.isProviderEnabled(provider)) {
                    locationManager.requestLocationUpdates(
                        provider,
                        LOCATION_INTERVAL_MS,
                        0f,
                        listener,
                        Looper.getMainLooper(),
                    )
                    registered = true
                }
            } catch (_: SecurityException) {
                // A user can revoke location permission while the service is alive.
            } catch (_: IllegalArgumentException) {
                // Provider is not implemented by this firmware.
            }
        }
        if (!registered && !cuesVisible) _state.value = CuesState.Monitoring
    }

    private fun onVehicleLocation(location: Location) {
        if (!autoMonitoringEnabled) return
        if (location.hasAccuracy() && location.accuracy > MAX_LOCATION_ACCURACY_METERS) return

        val now = android.os.SystemClock.elapsedRealtime()
        val previous = previousLocation
        val calculatedSpeed = if (location.hasSpeed()) {
            location.speed
        } else if (previous != null) {
            val seconds = (location.time - previous.time) / 1000f
            if (seconds > 0f) previous.distanceTo(location) / seconds else 0f
        } else {
            0f
        }
        previousLocation = location
        val speed = max(0f, calculatedSpeed)

        if (speed >= VEHICLE_START_SPEED_MPS) {
            lowSpeedSinceMs = 0L
            if (highSpeedSinceMs == 0L) highSpeedSinceMs = now
            if (!autoActivated && now - highSpeedSinceMs >= START_CONFIRMATION_MS) {
                autoActivated = true
                if (Settings.canDrawOverlays(this) && startCueRendering()) {
                    _state.value = CuesState.Running
                    startForegroundForCurrentMode()
                } else {
                    autoActivated = false
                    _state.value = CuesState.Monitoring
                }
            }
        } else {
            highSpeedSinceMs = 0L
            if (autoActivated && speed <= VEHICLE_STOP_SPEED_MPS) {
                if (lowSpeedSinceMs == 0L) lowSpeedSinceMs = now
                if (now - lowSpeedSinceMs >= STOP_CONFIRMATION_MS) {
                    autoActivated = false
                    lowSpeedSinceMs = 0L
                    if (!manualRequested) {
                        stopCueRendering()
                        _state.value = CuesState.Monitoring
                        startForegroundForCurrentMode()
                    }
                }
            } else {
                lowSpeedSinceMs = 0L
            }
        }
    }

    private fun registerActivityTransitions() {
        if (!hasActivityRecognitionPermission()) {
            Log.w(TAG, "Activity Recognition permission not granted; using location fallback when available")
            return
        }

        val transitions = listOf(
            ActivityTransition.Builder()
                .setActivityType(DetectedActivity.IN_VEHICLE)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                .build(),
            ActivityTransition.Builder()
                .setActivityType(DetectedActivity.IN_VEHICLE)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT)
                .build(),
        )
        val request = ActivityTransitionRequest(transitions)
        val callbackIntent = Intent(this, ActivityTransitionReceiver::class.java)
            .setAction(ACTION_ACTIVITY_TRANSITION_CALLBACK)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val callback = PendingIntent.getBroadcast(this, ACTIVITY_TRANSITION_REQUEST_CODE, callbackIntent, flags)
        activityTransitionPendingIntent = callback

        try {
            ActivityRecognition.getClient(this)
                .requestActivityTransitionUpdates(request, callback)
                .addOnSuccessListener {
                    activityTransitionsRegistered = true
                    Log.i(TAG, "Google Activity Recognition vehicle transitions registered")
                }
                .addOnFailureListener { error ->
                    activityTransitionsRegistered = false
                    Log.w(TAG, "Google Activity Recognition unavailable; keeping location fallback active", error)
                }
        } catch (error: Exception) {
            activityTransitionsRegistered = false
            Log.w(TAG, "Could not connect to Google Activity Recognition; using location fallback", error)
        }
    }

    private fun unregisterActivityTransitions() {
        val callback = activityTransitionPendingIntent ?: return
        try {
            ActivityRecognition.getClient(this).removeActivityTransitionUpdates(callback)
                .addOnFailureListener { error ->
                    Log.w(TAG, "Could not remove Google Activity Recognition updates", error)
                }
        } catch (error: Exception) {
            Log.w(TAG, "Error while removing Google Activity Recognition updates", error)
        }
        activityTransitionPendingIntent = null
        activityTransitionsRegistered = false
    }

    /**
     * Restores monitoring if Android recreated this service for a transition PendingIntent, then
     * shows/hides the overlay for the vehicle boundary reported by Google's transition classifier.
     */
    private fun handleVehicleTransition(entered: Boolean) {
        scope.launch {
            if (!autoMonitoringEnabled) {
                val saved = (application as MotionApp).settings.settings.first()
                if (!saved.autoDetection || !hasAutoDetectionPermission()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    _state.value = CuesState.Stopped
                    stopSelf()
                    return@launch
                }
                beginAutoMonitoring()
            }

            if (entered) {
                autoActivated = true
                lowSpeedSinceMs = 0L
                if (Settings.canDrawOverlays(this@MotionCuesService) && startCueRendering()) {
                    _state.value = CuesState.Running
                } else {
                    autoActivated = false
                    _state.value = CuesState.Monitoring
                }
            } else {
                autoActivated = false
                highSpeedSinceMs = 0L
                lowSpeedSinceMs = 0L
                if (!manualRequested) stopCueRendering()
                _state.value = if (cuesVisible) CuesState.Running else CuesState.Monitoring
            }
            startForegroundForCurrentMode()
        }
    }

    private fun startCueRendering(): Boolean {
        if (cuesVisible) return true
        val sensors = when (val lookup = findMotionSensors(sensorManager)) {
            is SensorLookup.Available -> lookup.sensors
            is SensorLookup.Missing -> return false
        }
        if (!Settings.canDrawOverlays(this)) return false

        startForegroundForCurrentMode()
        val estimator = motionEstimator ?: MotionEstimator(sensorManager, sensors)
            .also { motionEstimator = it }
        estimator.start()
        overlay.show()
        motionJob?.cancel()
        motionJob = scope.launch {
            estimator.motion.collectLatest { overlay.setMotion(it) }
        }
        cuesVisible = true
        startForegroundForCurrentMode()
        return true
    }

    private fun stopCueRendering() {
        motionJob?.cancel()
        motionJob = null
        motionEstimator?.stop()
        overlay.hide()
        cuesVisible = false
    }

    private fun disableAutoMonitoring() {
        autoMonitoringEnabled = false
        unregisterActivityTransitions()
        unregisterLocationUpdates()
        highSpeedSinceMs = 0L
        lowSpeedSinceMs = 0L
        previousLocation = null
        if (autoActivated && !manualRequested) stopCueRendering()
        autoActivated = false

        if (!manualRequested && !cuesVisible) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            _state.value = CuesState.Stopped
            stopSelf()
        } else if (cuesVisible) {
            _state.value = CuesState.Running
        }
    }

    private fun unregisterLocationUpdates() {
        locationListener?.let {
            try { locationManager.removeUpdates(it) } catch (_: SecurityException) {}
        }
        locationListener = null
    }

    private fun pause() {
        manualRequested = false
        autoMonitoringEnabled = false
        unregisterActivityTransitions()
        scope.launch {
            (application as MotionApp).settings.update { it.copy(autoDetection = false) }
        }
        autoActivated = false
        unregisterLocationUpdates()
        stopCueRendering()
        highSpeedSinceMs = 0L
        lowSpeedSinceMs = 0L
        _state.value = CuesState.Paused
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(CuesState.Paused))
    }

    private fun stopSelfCleanly() {
        manualRequested = false
        autoMonitoringEnabled = false
        autoActivated = false
        unregisterActivityTransitions()
        unregisterLocationUpdates()
        stopCueRendering()
        stopForeground(STOP_FOREGROUND_REMOVE)
        _state.value = CuesState.Stopped
        stopSelf()
    }

    private fun hasAutoDetectionPermission(): Boolean =
        hasActivityRecognitionPermission() || hasLocationPermission()

    private fun hasActivityRecognitionPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Manifest.permission.ACTIVITY_RECOGNITION
        } else {
            "com.google.android.gms.permission.ACTIVITY_RECOGNITION"
        }
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    override fun onDestroy() {
        _state.value = CuesState.Stopped
        unregisterActivityTransitions()
        unregisterLocationUpdates()
        scope.cancel()
        stopCueRendering()
        super.onDestroy()
    }

    private fun startForegroundForCurrentMode() {
        val notifState = when {
            _state.value == CuesState.Paused -> CuesState.Paused
            autoMonitoringEnabled && !cuesVisible -> CuesState.Monitoring
            else -> CuesState.Running
        }
        val notif = buildNotification(notifState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                autoMonitoringEnabled && hasLocationPermission()
            ) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            startForeground(NOTIFICATION_ID, notif, types)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
    }

    private fun buildNotification(state: CuesState): Notification {
        val channelId = "motion_cues"
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    channelId,
                    getString(R.string.motion_cues_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { setShowBadge(false) },
            )
        }
        val openAppPi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, MotionCuesService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val (toggleAction, toggleLabel, text) = when (state) {
            CuesState.Paused -> Triple(
                ACTION_RESUME,
                R.string.motion_cues_notification_resume,
                R.string.motion_cues_notification_text_paused,
            )
            CuesState.Monitoring -> Triple(
                ACTION_STOP,
                R.string.motion_cues_notification_stop,
                R.string.motion_cues_notification_text_monitoring,
            )
            CuesState.Running, CuesState.Stopped -> Triple(
                ACTION_PAUSE,
                R.string.motion_cues_notification_pause,
                R.string.motion_cues_notification_text,
            )
        }
        val togglePi = PendingIntent.getService(
            this, 2,
            Intent(this, MotionCuesService::class.java).setAction(toggleAction),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(getString(R.string.motion_cues_notification_title))
            .setContentText(getString(text))
            .setContentIntent(openAppPi)
            .addAction(0, getString(toggleLabel), togglePi)
            .addAction(0, getString(R.string.motion_cues_notification_stop), stopPi)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "MotionCuesService"
        private const val NOTIFICATION_ID = 1001
        private const val ACTIVITY_TRANSITION_REQUEST_CODE = 901
        private const val LOCATION_INTERVAL_MS = 3_000L
        private const val MAX_LOCATION_ACCURACY_METERS = 100f
        // A sustained speed of ~11 km/h is above normal walking pace and works for slow buses.
        private const val VEHICLE_START_SPEED_MPS = 3.0f
        private const val VEHICLE_STOP_SPEED_MPS = 1.4f
        private const val START_CONFIRMATION_MS = 20_000L
        private const val STOP_CONFIRMATION_MS = 120_000L

        const val ACTION_STOP = "dev.davidv.motionsickness.ACTION_STOP"
        const val ACTION_PAUSE = "dev.davidv.motionsickness.ACTION_PAUSE"
        const val ACTION_RESUME = "dev.davidv.motionsickness.ACTION_RESUME"
        const val ACTION_START_MANUAL = "dev.davidv.motionsickness.ACTION_START_MANUAL"
        const val ACTION_AUTO_MONITOR = "dev.davidv.motionsickness.ACTION_AUTO_MONITOR"
        const val ACTION_DISABLE_AUTO = "dev.davidv.motionsickness.ACTION_DISABLE_AUTO"
        const val ACTION_ACTIVITY_TRANSITION_CALLBACK = "dev.davidv.motionsickness.ACTIVITY_TRANSITION_CALLBACK"
        const val ACTION_VEHICLE_ENTER = "dev.davidv.motionsickness.ACTION_VEHICLE_ENTER"
        const val ACTION_VEHICLE_EXIT = "dev.davidv.motionsickness.ACTION_VEHICLE_EXIT"

        private val _state = MutableStateFlow(CuesState.Stopped)
        val state: StateFlow<CuesState> = _state.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, MotionCuesService::class.java).setAction(ACTION_START_MANUAL)
            context.startForegroundService(intent)
        }

        fun enableAutoDetection(context: Context) {
            val intent = Intent(context, MotionCuesService::class.java).setAction(ACTION_AUTO_MONITOR)
            context.startForegroundService(intent)
        }

        fun disableAutoDetection(context: Context) {
            val intent = Intent(context, MotionCuesService::class.java).setAction(ACTION_DISABLE_AUTO)
            context.startService(intent)
        }

        fun pause(context: Context) {
            context.startService(Intent(context, MotionCuesService::class.java).setAction(ACTION_PAUSE))
        }

        fun stop(context: Context) {
            val intent = Intent(context, MotionCuesService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
