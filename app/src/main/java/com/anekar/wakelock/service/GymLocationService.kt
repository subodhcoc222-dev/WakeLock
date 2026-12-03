package com.anekar.wakelock.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.anekar.wakelock.R
import com.anekar.wakelock.data.database.WakelockDatabase
import com.anekar.wakelock.data.model.AlarmEntity
import com.anekar.wakelock.service.audio.AudioHijackManager
import com.anekar.wakelock.ui.AlarmTriggerActivity
import com.anekar.wakelock.util.NotificationHelper
import com.anekar.wakelock.widget.WakelockWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GymLocationService : Service() {

    private lateinit var audioHijackManager: AudioHijackManager
    private lateinit var locationManager: LocationManager
    private var wakeLock: PowerManager.WakeLock? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tickerJob: Job? = null
    private var isGpsListenerRegistered = false
    private var isNetworkListenerRegistered = false
    private var isGpsOffWarningShown = false

    // Active Protocol State
    private var alarmId: Long = -1L
    private var activeAlarm: AlarmEntity? = null
    private var gymLat: Double = 0.0
    private var gymLng: Double = 0.0
    private var gymRadiusMeters: Float = 45f
    private var homeLat: Double = 0.0
    private var homeLng: Double = 0.0
    private var hasHomeShield: Boolean = false
    private var homeExclusionMeters: Float = 35f
    private var accuracyGateMeters: Float = 35f
    private var targetStaySeconds: Int = 3600
    private var windowEndTimeMillis: Long = 0L

    // Live Tracking State
    private var accumulatedSeconds: Int = 0
    private var hasArrivedAtGym: Boolean = false
    private var isAlarmRinging: Boolean = false
    private var isCurrentlyInsideGym: Boolean = false
    private var consecutiveInsideFixes: Int = 0
    private var consecutiveOutsideFixes: Int = 0
    private var lastGpsFixTimeMillis: Long = 0L
    private var lastValidFixTimeMillis: Long = 0L
    private var lastDistanceToGym: Float = -1f
    private var lastDistanceToHome: Float = -1f
    private var lastAccuracyMeters: Float = -1f
    private var statusMessage: String = "ACQUIRING GPS SIGNAL..."

    companion object {
        const val ACTION_START_GYM_SESSION = "ACTION_START_GYM_SESSION"
        const val ACTION_WINDOW_EXPIRED = "ACTION_WINDOW_EXPIRED"
        const val ACTION_TERMINATE_WITH_PIN = "ACTION_TERMINATE_WITH_PIN"
        const val EXTRA_ALARM_ID = "EXTRA_ALARM_ID"

        private const val WINDOW_EXPIRY_REQUEST_CODE = 9100
        private const val NOTIFICATION_GPS_WARNING_ID = 1006
        private const val GPS_FALLBACK_TIMEOUT_MS = 45_000L
        private const val ROOF_HOLD_DISPLAY_DELAY_MS = 25_000L
        private const val HYSTERESIS_BUFFER_METERS = 15f
        private const val NETWORK_FAR_EXIT_MARGIN_METERS = 150f
    }

    private val gpsLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            lastGpsFixTimeMillis = System.currentTimeMillis()
            if (isGpsOffWarningShown) {
                clearGpsOffWarningNotification()
            }
            processLocationFix(location, isGpsSource = true)
        }

        override fun onProviderEnabled(provider: String) {
            clearGpsOffWarningNotification()
            registerLocationProvidersIfNeeded()
        }

        override fun onProviderDisabled(provider: String) {
            handleGpsDisabledOnMain()
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private val networkFallbackListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val now = System.currentTimeMillis()
            // Strict GPS-First Priority: Only evaluate Network fallback when GPS has been silent > 45s
            if (now - lastGpsFixTimeMillis > GPS_FALLBACK_TIMEOUT_MS) {
                processLocationFix(location, isGpsSource = false)
            }
        }

        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    override fun onCreate() {
        super.onCreate()
        audioHijackManager = AudioHijackManager(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "WAKELOCK::GymLocationServiceWakeLock"
        ).apply {
            setReferenceCounted(false)
            // 13-hour cap to safely cover maximum 12-hour penalty window + buffer
            acquire(13 * 60 * 60 * 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)

        // ANTI-ZOMBIE GUARD: If OS revives service with null intent after session finished
        if (intent == null || intent.action == null) {
            val isGymStillActive = prefs.getBoolean("is_gym_active", false)
            if (!isGymStillActive) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            restoreActiveSessionFromPrefs()
            return START_STICKY
        }

        when (intent.action) {
            ACTION_START_GYM_SESSION -> {
                val incomingId = intent.getLongExtra(EXTRA_ALARM_ID, -1L)
                val alreadyActive = prefs.getBoolean("is_gym_active", false)
                val existingGymId = prefs.getLong("gym_alarm_id", -1L)

                if (alreadyActive && existingGymId == incomingId && tickerJob?.isActive == true) {
                    return START_STICKY
                }

                if (incomingId != -1L) {
                    alarmId = incomingId
                    startGymForeground(
                        title = "WAKELOCK // GYM ALARM ACTIVE",
                        body = "Go to gym to silence alarm and start workout timer.",
                        isUrgent = true
                    )
                    initializeNewGymSession(incomingId)
                } else {
                    stopSelf()
                }
            }

            ACTION_WINDOW_EXPIRED -> {
                // Always satisfy Android 8-15 foreground service contract immediately when woken via getForegroundService
                startGymForeground(
                    title = "WAKELOCK // GYM DEADLINE CHECK",
                    body = "Verifying gym workout quota...",
                    isUrgent = false
                )

                val isGymStillActive = prefs.getBoolean("is_gym_active", false)
                if (!isGymStillActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }

                if (alarmId == -1L) {
                    alarmId = prefs.getLong("gym_alarm_id", -1L)
                }

                val savedAccumulated = prefs.getInt("gym_accumulated_seconds", accumulatedSeconds)
                val savedTarget = prefs.getInt("gym_target_seconds", targetStaySeconds)
                targetStaySeconds = savedTarget

                if (savedAccumulated >= savedTarget && savedTarget > 0) {
                    completeGymSessionSuccess()
                } else {
                    triggerWindowExpiredPenalty()
                }
            }

            ACTION_TERMINATE_WITH_PIN -> {
                terminateGymSessionCleanly(showCompleteNotification = false)
            }
        }

        return START_STICKY
    }

    private fun initializeNewGymSession(targetAlarmId: Long) {
        serviceScope.launch {
            val db = WakelockDatabase.getDatabase(applicationContext)
            val alarm = db.alarmDao().getAlarmById(targetAlarmId)
            if (alarm == null) {
                withContext(Dispatchers.Main) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return@launch
            }

            activeAlarm = alarm
            gymLat = alarm.gymLat
            gymLng = alarm.gymLng
            gymRadiusMeters = alarm.gymRadiusMeters.coerceIn(25, 300).toFloat()
            homeLat = alarm.homeLat
            homeLng = alarm.homeLng
            hasHomeShield = alarm.hasHomeShield && (homeLat != 0.0 || homeLng != 0.0)
            homeExclusionMeters = alarm.homeExclusionMeters.coerceIn(15, 150).toFloat()
            accuracyGateMeters = alarm.gymAccuracyGateMeters.coerceIn(20, 100).toFloat()
            targetStaySeconds = alarm.gymStayTargetSeconds.coerceAtLeast(30)

            val windowSec = alarm.gymWindowDurationSeconds.coerceAtLeast(targetStaySeconds + 60)
            windowEndTimeMillis = System.currentTimeMillis() + (windowSec * 1000L)

            accumulatedSeconds = 0
            hasArrivedAtGym = false
            isAlarmRinging = true
            isCurrentlyInsideGym = false
            consecutiveInsideFixes = 0
            consecutiveOutsideFixes = 0
            lastGpsFixTimeMillis = System.currentTimeMillis()
            lastValidFixTimeMillis = 0L
            lastDistanceToGym = -1f
            lastDistanceToHome = -1f
            lastAccuracyMeters = -1f
            statusMessage = "GO TO GYM // ALARM ACTIVE"

            // Synchronous commit so an instant reboot is always caught by BootReceiver
            persistLiveTelemetry(syncCommit = true)
            scheduleWindowExpiryHardwareAlarm(windowEndTimeMillis)
            WakelockWidgetProvider.requestUpdate(applicationContext)

            withContext(Dispatchers.Main) {
                audioHijackManager.startAlarmTone(alarm.ringtoneUri)
                registerLocationProvidersIfNeeded()
                launchGymActivityScreen(targetAlarmId)
                startSessionTicker()
            }
        }
    }

    private fun restoreActiveSessionFromPrefs() {
        val prefs = getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)
        alarmId = prefs.getLong("gym_alarm_id", -1L)
        accumulatedSeconds = prefs.getInt("gym_accumulated_seconds", 0)
        targetStaySeconds = prefs.getInt("gym_target_seconds", 3600)
        windowEndTimeMillis = prefs.getLong("gym_window_end_time", 0L)
        hasArrivedAtGym = prefs.getBoolean("gym_has_ever_arrived", false)
        isCurrentlyInsideGym = prefs.getBoolean("is_currently_inside_gym", false)
        isAlarmRinging = prefs.getBoolean("is_gym_alarm_ringing", !isCurrentlyInsideGym)
        consecutiveInsideFixes = 0
        consecutiveOutsideFixes = 0
        lastGpsFixTimeMillis = System.currentTimeMillis()
        lastValidFixTimeMillis = System.currentTimeMillis()

        startGymForeground(
            title = if (isAlarmRinging) "WAKELOCK // GYM ALARM ACTIVE" else "WAKELOCK // GYM TRACKING",
            body = "Resuming active gym location session...",
            isUrgent = isAlarmRinging
        )

        serviceScope.launch {
            val db = WakelockDatabase.getDatabase(applicationContext)
            val alarm = if (alarmId > 0) db.alarmDao().getAlarmById(alarmId) else null
            if (alarm == null) {
                withContext(Dispatchers.Main) { terminateGymSessionCleanly(false) }
                return@launch
            }

            activeAlarm = alarm
            gymLat = alarm.gymLat
            gymLng = alarm.gymLng
            gymRadiusMeters = alarm.gymRadiusMeters.coerceIn(25, 300).toFloat()
            homeLat = alarm.homeLat
            homeLng = alarm.homeLng
            hasHomeShield = alarm.hasHomeShield && (homeLat != 0.0 || homeLng != 0.0)
            homeExclusionMeters = alarm.homeExclusionMeters.coerceIn(15, 150).toFloat()
            accuracyGateMeters = alarm.gymAccuracyGateMeters.coerceIn(20, 100).toFloat()

            if (System.currentTimeMillis() >= windowEndTimeMillis && windowEndTimeMillis > 0L) {
                withContext(Dispatchers.Main) {
                    if (accumulatedSeconds >= targetStaySeconds) {
                        completeGymSessionSuccess()
                    } else {
                        triggerWindowExpiredPenalty()
                    }
                }
                return@launch
            }

            scheduleWindowExpiryHardwareAlarm(windowEndTimeMillis)
            WakelockWidgetProvider.requestUpdate(applicationContext)

            withContext(Dispatchers.Main) {
                if (isAlarmRinging) {
                    audioHijackManager.startAlarmTone(alarm.ringtoneUri)
                }
                registerLocationProvidersIfNeeded()
                startSessionTicker()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerLocationProvidersIfNeeded() {
        val hasFine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFine) {
            statusMessage = "GPS PERMISSION MISSING // GRANT IN APP"
            persistLiveTelemetry()
            return
        }

        try {
            val gpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
            if (gpsEnabled) {
                if (!isGpsListenerRegistered) {
                    lastGpsFixTimeMillis = System.currentTimeMillis()
                    locationManager.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        2000L, // Fast 2s precision polling
                        0f,
                        gpsLocationListener,
                        Looper.getMainLooper()
                    )
                    isGpsListenerRegistered = true

                    // Use last known GPS fix ONLY if very fresh (< 15 seconds old)
                    val recentGps = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    if (recentGps != null && (System.currentTimeMillis() - recentGps.time) < 15_000L) {
                        lastGpsFixTimeMillis = System.currentTimeMillis()
                        processLocationFix(recentGps, isGpsSource = true)
                    }
                }
                if (isGpsOffWarningShown) {
                    clearGpsOffWarningNotification()
                }
            } else {
                handleGpsDisabledOnMain()
            }

            val netEnabled = locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            if (netEnabled && !isNetworkListenerRegistered) {
                locationManager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    10000L,
                    0f,
                    networkFallbackListener,
                    Looper.getMainLooper()
                )
                isNetworkListenerRegistered = true
            }
        } catch (e: Exception) {
            e.printStackTrace()
            statusMessage = "GPS INIT ERROR"
            persistLiveTelemetry()
        }
    }

    private fun stopLocationUpdates() {
        try {
            if (isGpsListenerRegistered) {
                locationManager.removeUpdates(gpsLocationListener)
                isGpsListenerRegistered = false
            }
            if (isNetworkListenerRegistered) {
                locationManager.removeUpdates(networkFallbackListener)
                isNetworkListenerRegistered = false
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun startAlarmForPausedStateOnMain(reasonMessage: String) {
        val stateChanged = isCurrentlyInsideGym || !isAlarmRinging || statusMessage != reasonMessage
        isCurrentlyInsideGym = false
        consecutiveInsideFixes = 0
        statusMessage = reasonMessage

        if (!isAlarmRinging) {
            isAlarmRinging = true
            audioHijackManager.startAlarmTone(activeAlarm?.ringtoneUri ?: "")
        }

        persistLiveTelemetry()
        updateLiveNotification()
        if (stateChanged) {
            WakelockWidgetProvider.requestUpdate(applicationContext)
        }
    }

    private fun handleGpsDisabledOnMain() {
        startAlarmForPausedStateOnMain("GPS OFF // TURN ON FROM TOP PANEL")
        showGpsOffWarningNotification()
    }

    private fun showGpsOffWarningNotification() {
        if (isGpsOffWarningShown) return
        isGpsOffWarningShown = true

        // Opens Gym HUD directly (never opens Android Settings, compatible with AppBlock)
        val openHudIntent = Intent(this, AlarmTriggerActivity::class.java).apply {
            putExtra("ALARM_ID", alarmId)
            putExtra("IS_GYM_MODE", true)
            putExtra("IS_WAKEUP_CHECK", false)
            putExtra("IS_PUNISHMENT", false)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val tapPendingIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_GPS_WARNING_ID,
            openHudIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val warningNotif = NotificationCompat.Builder(this, NotificationHelper.CHANNEL_GYM_ALERT_ID)
            .setSmallIcon(R.drawable.ic_lock_alarm)
            .setContentTitle("⚠ LOCATION / GPS BAND HAI!")
            .setContentText("Quick Panel se Location ON karein — nahi to 100-round penalty lagegi!")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "Phone ka GPS/Location OFF hai. Timer pause ho gaya hai aur alarm baj raha hai. Upar Notification Panel se turant Location ON karein, warna window khatam hone par 100-round penalty lag jayegi!"
                )
            )
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(tapPendingIntent)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_GPS_WARNING_ID, warningNotif)
    }

    private fun clearGpsOffWarningNotification() {
        if (!isGpsOffWarningShown) return
        isGpsOffWarningShown = false
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_GPS_WARNING_ID)
        WakelockWidgetProvider.requestUpdate(applicationContext)
    }

    private fun processLocationFix(location: Location, isGpsSource: Boolean) {
        if (gymLat == 0.0 && gymLng == 0.0) {
            statusMessage = "GYM LOCATION NOT CALIBRATED"
            persistLiveTelemetry()
            return
        }

        val accuracy = location.accuracy
        lastAccuracyMeters = accuracy

        // Compute exact geodesic distances
        val gymResults = FloatArray(1)
        Location.distanceBetween(location.latitude, location.longitude, gymLat, gymLng, gymResults)
        val distToGym = gymResults[0]

        var distToHome = -1f
        var isOutsideHome = true
        var isCloserToGym = true
        if (hasHomeShield) {
            val homeResults = FloatArray(1)
            Location.distanceBetween(location.latitude, location.longitude, homeLat, homeLng, homeResults)
            distToHome = homeResults[0]

            // Dual-Anchor Voronoi + Home Exclusion Shield (Bulletproof for 120m close gyms)
            isOutsideHome = distToHome > homeExclusionMeters
            isCloserToGym = distToGym < distToHome
        }

        // UNIVERSAL ROOF-HOLD SAFETY FOR NETWORK FALLBACK
        if (!isGpsSource) {
            if (!isCurrentlyInsideGym) {
                if (hasHomeShield || accuracy > accuracyGateMeters) {
                    return
                }
            } else {
                val unmistakableFarThreshold = gymRadiusMeters + accuracy + NETWORK_FAR_EXIT_MARGIN_METERS
                if (distToGym <= unmistakableFarThreshold) {
                    statusMessage = "INSIDE GYM ✓ // ROOF HOLD ACTIVE"
                    persistLiveTelemetry()
                    return
                }
                lastDistanceToGym = distToGym
                lastDistanceToHome = distToHome
                consecutiveInsideFixes = 0
                consecutiveOutsideFixes++
                if (consecutiveOutsideFixes >= 2) {
                    startAlarmForPausedStateOnMain("LEFT GYM (${formatDistance(distToGym)}) // ALARM RINGING")
                }
                return
            }
        }

        // LAYER 1: Strict Accuracy Gate for GPS (allows 0f for mock/test GPS providers)
        if (accuracy > accuracyGateMeters) {
            statusMessage = if (isCurrentlyInsideGym) {
                "INSIDE GYM ✓ // ROOF HOLD (±${accuracy.toInt()}m)"
            } else {
                "WEAK GPS SIGNAL (±${accuracy.toInt()}m) // LOCKING..."
            }
            persistLiveTelemetry()
            return
        }

        lastDistanceToGym = distToGym
        lastDistanceToHome = distToHome
        lastValidFixTimeMillis = System.currentTimeMillis()

        // LAYER 2: Hysteresis + 2-Fix Entry Lock
        val effectiveRadius = if (isCurrentlyInsideGym) {
            gymRadiusMeters + HYSTERESIS_BUFFER_METERS
        } else {
            gymRadiusMeters
        }

        val qualifiesAsInside = (distToGym <= effectiveRadius) && isOutsideHome && isCloserToGym

        if (qualifiesAsInside) {
            consecutiveOutsideFixes = 0
            consecutiveInsideFixes++

            if (!isCurrentlyInsideGym && consecutiveInsideFixes >= 2) {
                isCurrentlyInsideGym = true
                onEnteredGymZone()
            } else if (!isCurrentlyInsideGym) {
                statusMessage = "VERIFYING GYM ARRIVAL (1/2)..."
            } else {
                statusMessage = "INSIDE GYM ✓ // TIMER RUNNING"
            }
        } else {
            consecutiveInsideFixes = 0
            consecutiveOutsideFixes++

            val immediateExitBecauseHome = hasHomeShield && !isOutsideHome && accuracy <= 25f
            if (isCurrentlyInsideGym && (immediateExitBecauseHome || consecutiveOutsideFixes >= 2)) {
                val pauseMsg = if (hasHomeShield && !isOutsideHome) {
                    "AT HOME ZONE // PAUSED - ALARM RINGING"
                } else {
                    "LEFT GYM (${formatDistance(distToGym)}) // ALARM RINGING"
                }
                startAlarmForPausedStateOnMain(pauseMsg)
                return
            } else if (!isCurrentlyInsideGym) {
                // Ensure alarm stays ringing whenever user is outside gym before quota completes
                if (!isAlarmRinging) {
                    isAlarmRinging = true
                    audioHijackManager.startAlarmTone(activeAlarm?.ringtoneUri ?: "")
                }
                statusMessage = if (hasHomeShield && !isOutsideHome) {
                    "AT HOME // GO TO GYM (${formatDistance(distToGym)})"
                } else if (!hasArrivedAtGym) {
                    "DISTANCE TO GYM: ${formatDistance(distToGym)}"
                } else {
                    "OUTSIDE GYM (${formatDistance(distToGym)}) // ALARM RINGING"
                }
            }
        }

        persistLiveTelemetry()
    }

    private fun onEnteredGymZone() {
        val wasFirstArrival = !hasArrivedAtGym
        val wasRinging = isAlarmRinging
        hasArrivedAtGym = true
        statusMessage = "INSIDE GYM ✓ // TIMER RUNNING"

        if (isAlarmRinging) {
            isAlarmRinging = false
            audioHijackManager.stopAlarmTone()
        }

        if (wasFirstArrival || wasRinging) {
            audioHijackManager.playDoubleBeep()
        }

        if (wasFirstArrival) {
            postArrivalConfirmationAlert()
        }

        persistLiveTelemetry()
        updateLiveNotification()
        WakelockWidgetProvider.requestUpdate(applicationContext)
    }

    private fun startSessionTicker() {
        tickerJob?.cancel()
        tickerJob = serviceScope.launch {
            var tickCounter = 0
            while (isActive) {
                delay(1000L)
                tickCounter++

                val now = System.currentTimeMillis()

                // 1. Check Window Expiry
                if (windowEndTimeMillis > 0L && now >= windowEndTimeMillis) {
                    withContext(Dispatchers.Main) {
                        if (accumulatedSeconds >= targetStaySeconds) {
                            completeGymSessionSuccess()
                        } else {
                            triggerWindowExpiredPenalty()
                        }
                    }
                    break
                }

                // 2. Ping & Verify GPS Provider Status Every 1 Second
                val gpsEnabled = try {
                    locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
                } catch (e: Exception) {
                    false
                }

                if (!gpsEnabled) {
                    withContext(Dispatchers.Main) {
                        handleGpsDisabledOnMain()
                    }
                } else {
                    if (isGpsOffWarningShown || !isGpsListenerRegistered) {
                        withContext(Dispatchers.Main) {
                            clearGpsOffWarningNotification()
                            registerLocationProvidersIfNeeded()
                        }
                    }

                    // UNIVERSAL INDOOR ROOF HOLD
                    if (isCurrentlyInsideGym && lastValidFixTimeMillis > 0L && (now - lastValidFixTimeMillis > ROOF_HOLD_DISPLAY_DELAY_MS)) {
                        statusMessage = "INSIDE GYM ✓ // ROOF HOLD ACTIVE"
                    }
                }

                // 3. Accumulate Workout Seconds while Verified Inside Gym
                if (isCurrentlyInsideGym) {
                    accumulatedSeconds++
                    if (accumulatedSeconds >= targetStaySeconds) {
                        persistLiveTelemetry(syncCommit = true)
                        withContext(Dispatchers.Main) {
                            completeGymSessionSuccess()
                        }
                        break
                    }
                }

                persistLiveTelemetry()

                if (tickCounter % 2 == 0) {
                    withContext(Dispatchers.Main) {
                        updateLiveNotification()
                    }
                }

                // Smooth 30s Apple Ring & Battery Bar sync (Chronometer ticks live at 0% CPU in between)
                if (tickCounter % 30 == 0) {
                    WakelockWidgetProvider.requestUpdate(applicationContext)
                }
            }
        }
    }

    private fun completeGymSessionSuccess() {
        audioHijackManager.stopAlarmTone()
        audioHijackManager.playDoubleBeep()
        terminateGymSessionCleanly(showCompleteNotification = true)
    }

    private fun triggerWindowExpiredPenalty() {
        val prefs = getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)
        val targetId = if (alarmId != -1L) alarmId else prefs.getLong("gym_alarm_id", -1L)
        audioHijackManager.stopAlarmTone()

        // Mark punishment active BEFORE clearing is_gym_active to eliminate Gym HUD finish() race condition
        prefs.edit()
            .putBoolean("is_punishment_active", true)
            .putLong("active_alarm_id", targetId)
            .commit()

        terminateGymSessionCleanly(showCompleteNotification = false)

        val punishmentIntent = Intent(applicationContext, PunishmentGauntletService::class.java).apply {
            action = PunishmentGauntletService.ACTION_START_PUNISHMENT
            putExtra(PunishmentGauntletService.EXTRA_ALARM_ID, targetId)
        }
        ContextCompat.startForegroundService(applicationContext, punishmentIntent)
        WakelockWidgetProvider.requestUpdate(applicationContext)
    }

    private fun terminateGymSessionCleanly(showCompleteNotification: Boolean) {
        tickerJob?.cancel()
        tickerJob = null
        stopLocationUpdates()
        cancelWindowExpiryHardwareAlarm()
        clearGpsOffWarningNotification()
        audioHijackManager.stopAlarmTone()

        isAlarmRinging = false
        isCurrentlyInsideGym = false

        val prefs = getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("is_gym_active", false)
            .putBoolean("is_gym_alarm_ringing", false)
            .putBoolean("is_currently_inside_gym", false)
            .putBoolean("gym_has_ever_arrived", false)
            .putInt("gym_accumulated_seconds", 0)
            .putLong("gym_window_end_time", 0L)
            .putLong("gym_alarm_id", -1L)
            .putString("gym_status_message", "")
            .commit()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NotificationHelper.NOTIFICATION_GYM_ID)
        nm.cancel(NOTIFICATION_GPS_WARNING_ID)

        if (showCompleteNotification) {
            val completeNotif = NotificationCompat.Builder(this, NotificationHelper.CHANNEL_GYM_ALERT_ID)
                .setSmallIcon(R.drawable.ic_lock_alarm)
                .setContentTitle("GYM SESSION COMPLETE ✓")
                .setContentText("Target workout time (${formatDurationShort(targetStaySeconds)}) finished. Safe to exit gym!")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()
            nm.notify(NotificationHelper.NOTIFICATION_GYM_COMPLETE_ID, completeNotif)
        }

        WakelockWidgetProvider.requestUpdate(applicationContext)

        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun persistLiveTelemetry(syncCommit: Boolean = false) {
        val prefs = getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putBoolean("is_gym_active", true)
            .putLong("gym_alarm_id", alarmId)
            .putBoolean("is_gym_alarm_ringing", isAlarmRinging)
            .putBoolean("is_currently_inside_gym", isCurrentlyInsideGym)
            .putBoolean("gym_has_ever_arrived", hasArrivedAtGym)
            .putInt("gym_accumulated_seconds", accumulatedSeconds)
            .putInt("gym_target_seconds", targetStaySeconds)
            .putLong("gym_window_end_time", windowEndTimeMillis)
            .putFloat("gym_last_distance_m", lastDistanceToGym)
            .putFloat("gym_last_home_distance_m", lastDistanceToHome)
            .putFloat("gym_last_accuracy_m", lastAccuracyMeters)
            .putString("gym_status_message", statusMessage)

        if (syncCommit) {
            editor.commit()
        } else {
            editor.apply()
        }
    }

    private fun buildWindowExpiryPendingIntent(): PendingIntent {
        val intent = Intent(applicationContext, GymLocationService::class.java).apply {
            action = ACTION_WINDOW_EXPIRED
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(
                applicationContext,
                WINDOW_EXPIRY_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getService(
                applicationContext,
                WINDOW_EXPIRY_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    private fun scheduleWindowExpiryHardwareAlarm(triggerAtMillis: Long) {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = buildWindowExpiryPendingIntent()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pendingIntent
            )
        } else {
            alarmManager.setExact(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pendingIntent
            )
        }
    }

    private fun cancelWindowExpiryHardwareAlarm() {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(buildWindowExpiryPendingIntent())
    }

    private fun launchGymActivityScreen(targetAlarmId: Long) {
        val gymActivityIntent = Intent(this, AlarmTriggerActivity::class.java).apply {
            putExtra("ALARM_ID", targetAlarmId)
            putExtra("IS_GYM_MODE", true)
            putExtra("IS_WAKEUP_CHECK", false)
            putExtra("IS_PUNISHMENT", false)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        try {
            startActivity(gymActivityIntent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun postArrivalConfirmationAlert() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notif = NotificationCompat.Builder(this, NotificationHelper.CHANNEL_GYM_ALERT_ID)
            .setSmallIcon(R.drawable.ic_lock_alarm)
            .setContentTitle("GYM ARRIVAL CONFIRMED ✓")
            .setContentText("Alarm silenced. Workout timer (${formatDurationShort(targetStaySeconds)}) started!")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        nm.notify(NotificationHelper.NOTIFICATION_GYM_COMPLETE_ID, notif)
    }

    private fun buildGymNotification(title: String, body: String, isUrgent: Boolean): Notification {
        val tapIntent = Intent(this, AlarmTriggerActivity::class.java).apply {
            putExtra("ALARM_ID", alarmId)
            putExtra("IS_GYM_MODE", true)
            putExtra("IS_WAKEUP_CHECK", false)
            putExtra("IS_PUNISHMENT", false)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            NotificationHelper.NOTIFICATION_GYM_ID,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val channelId = if (isUrgent) NotificationHelper.CHANNEL_ALARM_ID else NotificationHelper.CHANNEL_GYM_TRACKING_ID
        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_lock_alarm)
            .setContentTitle(title)
            .setContentText(body)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(!isUrgent)

        if (isUrgent) {
            builder
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setFullScreenIntent(pendingIntent, true)
        } else {
            builder.setPriority(NotificationCompat.PRIORITY_LOW)
        }

        return builder.build()
    }

    private fun startGymForeground(title: String, body: String, isUrgent: Boolean) {
        val notification = buildGymNotification(title, body, isUrgent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasLocPerm = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

            val fgsType = if (hasLocPerm) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            }

            try {
                ServiceCompat.startForeground(
                    this,
                    NotificationHelper.NOTIFICATION_GYM_ID,
                    notification,
                    fgsType
                )
            } catch (se: SecurityException) {
                // Safe fallback on Android 14/15 if background location permission was revoked by OS
                ServiceCompat.startForeground(
                    this,
                    NotificationHelper.NOTIFICATION_GYM_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            }
        } else {
            startForeground(NotificationHelper.NOTIFICATION_GYM_ID, notification)
        }
    }

    private fun updateLiveNotification() {
        val remainingWindowSec = ((windowEndTimeMillis - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L).toInt()
        val progressText = "${formatHms(accumulatedSeconds)} / ${formatHms(targetStaySeconds)}"
        val windowText = "Window left: ${formatDurationShort(remainingWindowSec)}"

        val (title, body) = when {
            isAlarmRinging && accumulatedSeconds > 0 -> Pair(
                "GYM PAUSED // ALARM RINGING ($progressText)",
                "$statusMessage • $windowText"
            )
            isAlarmRinging -> Pair(
                "GYM ALARM RINGING // GO TO GYM",
                "$statusMessage • $windowText"
            )
            isCurrentlyInsideGym -> Pair(
                "INSIDE GYM ✓ // $progressText",
                "$statusMessage • $windowText"
            )
            else -> Pair(
                "GYM PAUSED // $progressText",
                "$statusMessage • $windowText"
            )
        }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(
            NotificationHelper.NOTIFICATION_GYM_ID,
            buildGymNotification(title, body, isUrgent = false)
        )
    }

    private fun formatDistance(meters: Float): String {
        return if (meters < 1000f) "${meters.toInt()}m" else String.format("%.2f km", meters / 1000f)
    }

    private fun formatHms(totalSeconds: Int): String {
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    private fun formatDurationShort(totalSeconds: Int): String {
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            m > 0 -> "${m}m"
            else -> "${totalSeconds}s"
        }
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        stopLocationUpdates()
        clearGpsOffWarningNotification()
        audioHijackManager.stopAlarmTone()
        serviceScope.cancel()
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
