package com.anekar.wakelock.ui

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.anekar.wakelock.data.WakelockSecurity
import com.anekar.wakelock.data.database.WakelockDatabase
import com.anekar.wakelock.data.model.AlarmEntity
import com.anekar.wakelock.data.model.MissionDifficulty
import com.anekar.wakelock.domain.math.MathMissionGenerator
import com.anekar.wakelock.service.AlarmForegroundService
import com.anekar.wakelock.service.GymLocationService
import com.anekar.wakelock.service.PunishmentGauntletService
import com.anekar.wakelock.service.WakeUpSurveillanceService
import com.anekar.wakelock.ui.theme.*
import com.anekar.wakelock.widget.WakelockWidgetProvider
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

fun formatCooldownTime(millis: Long): String {
    if (millis <= 0L) return "00h 00m 00s"
    val totalSeconds = millis / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return String.format("%02dh %02dm %02ds", hours, minutes, seconds)
}

private fun formatGymTimerHms(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val h = safe / 3600
    val m = (safe % 3600) / 60
    val s = safe % 60
    return String.format("%02d:%02d:%02d", h, m, s)
}

class AlarmTriggerActivity : ComponentActivity() {

    private var alarmId by mutableLongStateOf(-1L)
    private var isWakeUpCheck by mutableStateOf(false)
    private var isPunishment by mutableStateOf(false)
    private var isGymMode by mutableStateOf(false)
    private var currentCheckNumber by mutableIntStateOf(1)
    private var totalChecksNumber by mutableIntStateOf(1)
    private var failedCheckIndex by mutableIntStateOf(0)
    private var currentAlarm by mutableStateOf<AlarmEntity?>(null)
    private var isLockdownActive = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            km.requestDismissKeyguard(this, null)
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )

        handleIncomingIntent(intent)

        setContent {
            WakelockTheme {
                TriggerScreenContent()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(incomingIntent: Intent?) {
        if (incomingIntent == null) return
        val prefs = getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)

        alarmId = incomingIntent.getLongExtra("ALARM_ID", -1L)
        isPunishment = incomingIntent.getBooleanExtra("IS_PUNISHMENT", prefs.getBoolean("is_punishment_active", false))

        if (isPunishment) {
            // Punishment Gauntlet always stays strictly locked down
            isGymMode = false
            isWakeUpCheck = false
            isLockdownActive = true
            prefs.edit()
                .putBoolean("is_lockdown_active", true)
                .putLong("active_alarm_id", alarmId)
                .putBoolean("is_punishment_active", true)
                .apply()
            WakelockWidgetProvider.requestUpdate(this)
            loadAlarmData(alarmId)
            return
        }

        isGymMode = incomingIntent.getBooleanExtra("IS_GYM_MODE", false)
        if (isGymMode) {
            // Gym Mode allows switching apps (e.g. calls / Fake GPS) while alarm keeps ringing continuously in background
            isWakeUpCheck = false
            isLockdownActive = false
            prefs.edit().putBoolean("is_lockdown_active", false).apply()
            loadAlarmData(if (alarmId > 0) alarmId else prefs.getLong("gym_alarm_id", -1L))
            return
        }

        isWakeUpCheck = incomingIntent.getBooleanExtra("IS_WAKEUP_CHECK", false)

        failedCheckIndex = incomingIntent.getIntExtra(
            "FAILED_CHECK_INDEX",
            prefs.getInt("failed_check_index", 0)
        )

        if (incomingIntent.hasExtra("CURRENT_CHECK")) {
            currentCheckNumber = incomingIntent.getIntExtra("CURRENT_CHECK", 1)
            prefs.edit().putInt("cached_current_check", currentCheckNumber).apply()
        } else {
            currentCheckNumber = prefs.getInt("cached_current_check", 1)
        }

        if (incomingIntent.hasExtra("TOTAL_CHECKS")) {
            totalChecksNumber = incomingIntent.getIntExtra("TOTAL_CHECKS", 1)
            prefs.edit().putInt("cached_total_checks", totalChecksNumber).apply()
        } else {
            totalChecksNumber = prefs.getInt("cached_total_checks", 1)
        }

        isLockdownActive = true
        prefs.edit()
            .putBoolean("is_lockdown_active", true)
            .putLong("active_alarm_id", alarmId)
            .putBoolean("is_punishment_active", false)
            .putBoolean("is_wakeup_active", isWakeUpCheck)
            .putInt("failed_check_index", failedCheckIndex)
            .apply()

        WakelockWidgetProvider.requestUpdate(this)
        loadAlarmData(alarmId)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (isLockdownActive && !isGymMode) {
            bringToFront()
        }
    }

    private fun bringToFront() {
        val reopenIntent = Intent(this, AlarmTriggerActivity::class.java).apply {
            putExtra("ALARM_ID", alarmId)
            putExtra("IS_WAKEUP_CHECK", isWakeUpCheck)
            putExtra("IS_PUNISHMENT", isPunishment)
            putExtra("IS_GYM_MODE", isGymMode)
            putExtra("CURRENT_CHECK", currentCheckNumber)
            putExtra("TOTAL_CHECKS", totalChecksNumber)
            putExtra("FAILED_CHECK_INDEX", failedCheckIndex)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        startActivity(reopenIntent)
    }

    private fun loadAlarmData(targetId: Long) {
        CoroutineScope(Dispatchers.IO).launch {
            val db = WakelockDatabase.getDatabase(applicationContext)
            var alarm = if (targetId > 0) db.alarmDao().getAlarmById(targetId) else null
            if (alarm == null) {
                alarm = db.alarmDao().getAllAlarms().firstOrNull()
            }
            withContext(Dispatchers.Main) {
                currentAlarm = alarm
            }
        }
    }

    @Composable
    private fun TriggerScreenContent() {
        val alarm = currentAlarm

        when {
            isPunishment -> {
                val resolvedAlarm = alarm ?: AlarmEntity(
                    hour = 0,
                    minute = 0,
                    masterPinHash = "",
                    penaltyRoundsCount = 100
                )
                AlarmWorkflowScreen(resolvedAlarm)
            }
            isGymMode -> {
                GymProtocolActiveScreen(alarm)
            }
            isWakeUpCheck -> {
                val requiresQrForCheck = alarm != null &&
                                         alarm.qrPayload.isNotBlank() &&
                                         currentCheckNumber <= alarm.qrChecksCount

                if (requiresQrForCheck) {
                    WakeUpQrScannerScreen(
                        currentCheck = currentCheckNumber,
                        totalChecks = totalChecksNumber,
                        expectedPayload = alarm!!.qrPayload,
                        onVerified = { confirmAwakeSuccess() },
                        onTimeout = { triggerCheckFailurePenalty(alarm) }
                    )
                } else {
                    WakeUpCheckScreen(
                        currentCheck = currentCheckNumber,
                        totalChecks = totalChecksNumber,
                        onTimeout = { triggerCheckFailurePenalty(alarm) }
                    )
                }
            }
            alarm != null -> {
                AlarmWorkflowScreen(alarm)
            }
            else -> {
                Box(
                    modifier = Modifier.fillMaxSize().background(PureBlack),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = LaserGreen)
                }
            }
        }
    }

    @Composable
    private fun GymProtocolActiveScreen(alarm: AlarmEntity?) {
        val prefs = remember { getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE) }

        var isGymActive by remember { mutableStateOf(prefs.getBoolean("is_gym_active", true)) }
        var isRinging by remember { mutableStateOf(prefs.getBoolean("is_gym_alarm_ringing", true)) }
        var isInsideGym by remember { mutableStateOf(prefs.getBoolean("is_currently_inside_gym", false)) }
        var accumulatedSec by remember { mutableIntStateOf(prefs.getInt("gym_accumulated_seconds", 0)) }
        var targetSec by remember { mutableIntStateOf(prefs.getInt("gym_target_seconds", alarm?.gymStayTargetSeconds ?: 3600)) }
        var windowEndTime by remember { mutableLongStateOf(prefs.getLong("gym_window_end_time", 0L)) }
        var distanceToGym by remember { mutableFloatStateOf(prefs.getFloat("gym_last_distance_m", -1f)) }
        var distanceToHome by remember { mutableFloatStateOf(prefs.getFloat("gym_last_home_distance_m", -1f)) }
        var accuracyMeters by remember { mutableFloatStateOf(prefs.getFloat("gym_last_accuracy_m", -1f)) }
        var statusText by remember { mutableStateOf(prefs.getString("gym_status_message", "ACQUIRING GPS...") ?: "ACQUIRING GPS...") }
        var liveWindowRemainingMillis by remember {
            mutableLongStateOf((windowEndTime - System.currentTimeMillis()).coerceAtLeast(0L))
        }

        var showPinDialog by remember { mutableStateOf(false) }

        // Poll live GPS telemetry from GymLocationService every 500ms
        LaunchedEffect(Unit) {
            isLockdownActive = false
            while (true) {
                isGymActive = prefs.getBoolean("is_gym_active", false)
                isRinging = prefs.getBoolean("is_gym_alarm_ringing", false)
                isInsideGym = prefs.getBoolean("is_currently_inside_gym", false)
                accumulatedSec = prefs.getInt("gym_accumulated_seconds", 0)
                targetSec = prefs.getInt("gym_target_seconds", alarm?.gymStayTargetSeconds ?: 3600).coerceAtLeast(1)
                windowEndTime = prefs.getLong("gym_window_end_time", 0L)
                distanceToGym = prefs.getFloat("gym_last_distance_m", -1f)
                distanceToHome = prefs.getFloat("gym_last_home_distance_m", -1f)
                accuracyMeters = prefs.getFloat("gym_last_accuracy_m", -1f)
                statusText = prefs.getString("gym_status_message", "ACQUIRING GPS...") ?: "ACQUIRING GPS..."
                liveWindowRemainingMillis = (windowEndTime - System.currentTimeMillis()).coerceAtLeast(0L)

                // Race-condition safe: Never finish() if 100-round Punishment Gauntlet is taking over
                val punishmentNow = prefs.getBoolean("is_punishment_active", false)
                if (!isGymActive && !isPunishment && !punishmentNow) {
                    finish()
                    break
                }

                delay(500L)
            }
        }

        val infiniteTransition = rememberInfiniteTransition(label = "gymPulse")
        val pulseScale by infiniteTransition.animateFloat(
            initialValue = 0.94f,
            targetValue = 1.06f,
            animationSpec = infiniteRepeatable(
                animation = tween(650, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "gymPulseScale"
        )

        val accentColor = when {
            isRinging -> ThreatCrimson
            isInsideGym -> LaserGreen
            else -> WarningAmber
        }

        val progressRatio = (accumulatedSec.toFloat() / targetSec.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

        Box(
            modifier = Modifier.fillMaxSize().background(PureBlack).padding(22.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = if (isRinging) "GYM LOCATION ALARM ACTIVE" else "GYM WORKOUT PROTOCOL",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = accentColor,
                    letterSpacing = 1.5.sp,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = if (isRinging) {
                        "NO DISMISS BUTTON // REACH GYM TO SILENCE ALARM"
                    } else if (isInsideGym) {
                        "ARRIVED AT GYM // WORKOUT TIMER RUNNING"
                    } else {
                        "TIMER PAUSED // RETURN TO GYM TO RESUME"
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(28.dp))

                // Status Beacon Circle
                Box(
                    modifier = Modifier
                        .size(160.dp)
                        .scale(if (isRinging) pulseScale else 1f)
                        .background(DarkSurface, CircleShape)
                        .border(3.dp, accentColor, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = if (isInsideGym) Icons.Default.CheckCircle else Icons.Default.LocationOn,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(42.dp)
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (distanceToGym >= 0f) {
                                if (distanceToGym < 1000f) "${distanceToGym.toInt()} m"
                                else String.format("%.2f km", distanceToGym / 1000f)
                            } else {
                                "GPS..."
                            },
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 22.sp,
                            color = TextPrimary
                        )
                        Text(
                            text = "TO GYM",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TextMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                // Live Telemetry Card
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, accentColor, RoundedCornerShape(8.dp)),
                    colors = CardDefaults.cardColors(containerColor = DarkSurface),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = statusText,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = accentColor,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )

                        HorizontalDivider(color = SubtleBorder, thickness = 1.dp)

                        // Workout Progress
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("WORKOUT QUOTA", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextMuted)
                            Text(
                                text = "${formatGymTimerHms(accumulatedSec)} / ${formatGymTimerHms(targetSec)}",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = if (isInsideGym) LaserGreen else TextPrimary
                            )
                        }

                        LinearProgressIndicator(
                            progress = { progressRatio },
                            modifier = Modifier.fillMaxWidth().height(5.dp),
                            color = LaserGreen,
                            trackColor = SubtleBorder
                        )

                        // Window Countdown
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("PENALTY DEADLINE", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextMuted)
                            Text(
                                text = formatCooldownTime(liveWindowRemainingMillis),
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = WarningAmber
                            )
                        }

                        // GPS Accuracy + Optional Home Shield Distance
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (accuracyMeters >= 0f) "GPS ACCURACY: ±${accuracyMeters.toInt()}m" else "GPS ACCURACY: --",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TextSecondary
                            )
                            if (distanceToHome >= 0f) {
                                Text(
                                    text = "HOME: ${distanceToHome.toInt()}m",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                // Always allow minimizing Gym UI — alarm sound & GPS tracking continue uninterrupted in background
                Button(
                    onClick = {
                        isLockdownActive = false
                        finish()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, if (isRinging) SubtleBorder else LaserGreen, RoundedCornerShape(8.dp))
                ) {
                    Text(
                        text = if (isRinging) {
                            "MINIMIZE SCREEN (ALARM KEEPS RINGING)"
                        } else {
                            "MINIMIZE (TRACKING CONTINUES IN BACKGROUND)"
                        },
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = if (isRinging) TextPrimary else LaserGreen
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = "[ EMERGENCY MASTER PIN ]",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = TextMuted,
                    modifier = Modifier.clickable { showPinDialog = true }
                )

                Spacer(modifier = Modifier.height(10.dp))
            }

            if (showPinDialog && alarm != null) {
                MasterPinVerificationDialog(
                    correctHash = alarm.masterPinHash,
                    isCooldownActive = false,
                    cooldownRemainingMillis = 0L,
                    onDismiss = { showPinDialog = false },
                    onSuccess = {
                        isLockdownActive = false
                        val stopGymIntent = Intent(this@AlarmTriggerActivity, GymLocationService::class.java).apply {
                            action = GymLocationService.ACTION_TERMINATE_WITH_PIN
                        }
                        startService(stopGymIntent)
                        finish()
                    }
                )
            }
        }
    }

    private fun confirmAwakeSuccess() {
        isLockdownActive = false
        getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("is_lockdown_active", false)
            .apply()

        val serviceIntent = Intent(this@AlarmTriggerActivity, WakeUpSurveillanceService::class.java).apply {
            action = WakeUpSurveillanceService.ACTION_CONFIRM_AWAKE
        }
        startService(serviceIntent)
        WakelockWidgetProvider.requestUpdate(this)
        finish()
    }

    private fun triggerCheckFailurePenalty(alarm: AlarmEntity?) {
        isWakeUpCheck = false
        failedCheckIndex = currentCheckNumber.coerceAtLeast(1)
        val prefs = getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)
        prefs.edit().putInt("failed_check_index", failedCheckIndex).apply()

        val sirenIntent = Intent(this@AlarmTriggerActivity, AlarmForegroundService::class.java).apply {
            action = AlarmForegroundService.ACTION_START_ALARM
            putExtra(AlarmForegroundService.EXTRA_ALARM_ID, alarm?.id ?: alarmId)
            putExtra("FAILED_CHECK_INDEX", failedCheckIndex)
        }
        startService(sirenIntent)
    }

    @Composable
    private fun AlarmWorkflowScreen(alarm: AlarmEntity) {
        var isDismissed by remember { mutableStateOf(false) }
        var isQrVerified by remember { mutableStateOf(alarm.qrPayload.isBlank() || isPunishment) }

        if (!isDismissed && !isPunishment) {
            RingingAlarmScreen(
                hasQr = alarm.qrPayload.isNotBlank(),
                onDismiss = {
                    isDismissed = true
                    val muteIntent = Intent(this@AlarmTriggerActivity, AlarmForegroundService::class.java).apply {
                        action = AlarmForegroundService.ACTION_MUTE_TEMPORARY
                    }
                    startService(muteIntent)
                }
            )
        } else if (!isQrVerified) {
            InitialAlarmQrScannerScreen(
                expectedPayload = alarm.qrPayload,
                onVerified = { isQrVerified = true }
            )
        } else {
            MathGauntletScreen(alarm)
        }
    }

    @Composable
    private fun RingingAlarmScreen(hasQr: Boolean, onDismiss: () -> Unit) {
        val infiniteTransition = rememberInfiniteTransition(label = "alarmPulse")
        val pulseScale by infiniteTransition.animateFloat(
            initialValue = 0.92f,
            targetValue = 1.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(500, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulseScale"
        )

        Box(
            modifier = Modifier.fillMaxSize().background(PureBlack).padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "CRITICAL ALARM ACTIVE",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = ThreatCrimson,
                    letterSpacing = 2.sp
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = if (failedCheckIndex > 0) {
                        "CHECK #$failedCheckIndex MISSED // ${failedCheckIndex + 2}X PENALTY ARMED"
                    } else if (hasQr) {
                        "DISMISS TO SCAN DESK QR & UNLOCK MISSION"
                    } else {
                        "DISMISS TO START CALM SOLVING"
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = if (failedCheckIndex > 0) ThreatCrimson else LaserGreen,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(60.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.size(240.dp).scale(pulseScale),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = ThreatCrimson)
                ) {
                    Text(
                        text = if (hasQr) "DISMISS &\nSCAN DESK QR" else "DISMISS &\nSOLVE MISSION",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = TextPrimary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    @Composable
    private fun InitialAlarmQrScannerScreen(
        expectedPayload: String,
        onVerified: () -> Unit
    ) {
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        var mismatchWarning by remember { mutableStateOf<String?>(null) }
        val hasMatchedOnce = remember { AtomicBoolean(false) }
        var lastMismatchTime by remember { mutableLongStateOf(0L) }

        CameraQrScannerView(
            headerTitle = "DESK ANCHOR SCANNER",
            subTitle = "SCAN REGISTERED DESK QR TO UNLOCK MATH MISSION",
            mismatchWarning = mismatchWarning,
            onScanned = { scannedData ->
                if (hasMatchedOnce.get()) return@CameraQrScannerView
                if (scannedData.trim() == expectedPayload.trim()) {
                    if (hasMatchedOnce.compareAndSet(false, true)) {
                        vibrateSuccess(vibrator)
                        onVerified()
                    }
                } else {
                    val now = System.currentTimeMillis()
                    if (now - lastMismatchTime > 1200L) {
                        lastMismatchTime = now
                        vibrateError(vibrator)
                        mismatchWarning = "TARGET MISMATCH // SCAN REGISTERED DESK QR"
                    }
                }
            }
        )
    }

    @Composable
    private fun WakeUpQrScannerScreen(
        currentCheck: Int,
        totalChecks: Int,
        expectedPayload: String,
        onVerified: () -> Unit,
        onTimeout: () -> Unit
    ) {
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        var checkTimeLeft by remember { mutableIntStateOf(45) }
        var mismatchWarning by remember { mutableStateOf<String?>(null) }
        val hasCompletedCheck = remember(currentCheck) { AtomicBoolean(false) }
        var lastMismatchTime by remember { mutableLongStateOf(0L) }

        LaunchedEffect(currentCheck) {
            checkTimeLeft = 45
            while (checkTimeLeft > 0) {
                delay(1000L)
                checkTimeLeft--
            }
            if (hasCompletedCheck.compareAndSet(false, true)) {
                onTimeout()
            }
        }

        CameraQrScannerView(
            headerTitle = "CHECK $currentCheck OF $totalChecks // QR REQUIRED",
            subTitle = "REMAINING TIME: ${checkTimeLeft}s (ALIGN WITH DESK QR)",
            timeLeftRatio = checkTimeLeft / 45f,
            mismatchWarning = mismatchWarning,
            onScanned = { scannedData ->
                if (hasCompletedCheck.get()) return@CameraQrScannerView
                if (scannedData.trim() == expectedPayload.trim()) {
                    if (hasCompletedCheck.compareAndSet(false, true)) {
                        vibrateSuccess(vibrator)
                        onVerified()
                    }
                } else {
                    val now = System.currentTimeMillis()
                    if (now - lastMismatchTime > 1200L) {
                        lastMismatchTime = now
                        vibrateError(vibrator)
                        mismatchWarning = "TARGET MISMATCH // SCAN REGISTERED DESK QR"
                    }
                }
            }
        )
    }

    @Composable
    private fun CameraQrScannerView(
        headerTitle: String,
        subTitle: String,
        timeLeftRatio: Float? = null,
        mismatchWarning: String? = null,
        onScanned: (String) -> Unit
    ) {
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val latestOnScanned by rememberUpdatedState(onScanned)
        val mainHandler = remember { Handler(Looper.getMainLooper()) }
        val cameraExecutor = remember { Executors.newSingleThreadExecutor() }

        DisposableEffect(Unit) {
            onDispose {
                cameraExecutor.shutdown()
            }
        }

        var hasCameraPermission by remember {
            mutableStateOf(
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            )
        }
        val permissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission()
        ) { granted ->
            hasCameraPermission = granted
        }

        LaunchedEffect(Unit) {
            if (!hasCameraPermission) {
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        var isTorchOn by remember { mutableStateOf(false) }
        var cameraControl by remember { mutableStateOf<CameraControl?>(null) }

        Box(
            modifier = Modifier.fillMaxSize().background(PureBlack)
        ) {
            if (hasCameraPermission) {
                AndroidView(
                    factory = { ctx ->
                        val previewView = PreviewView(ctx)
                        val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                        cameraProviderFuture.addListener({
                            val cameraProvider = cameraProviderFuture.get()
                            val preview = Preview.Builder().build().also {
                                it.setSurfaceProvider(previewView.surfaceProvider)
                            }

                            val options = BarcodeScannerOptions.Builder()
                                .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                                .build()
                            val scanner = BarcodeScanning.getClient(options)

                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()

                            analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                processImageProxyInternal(scanner, imageProxy) { raw ->
                                    mainHandler.post {
                                        latestOnScanned(raw)
                                    }
                                }
                            }

                            try {
                                cameraProvider.unbindAll()
                                val cam = cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    analysis
                                )
                                cameraControl = cam.cameraControl
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }, ContextCompat.getMainExecutor(ctx))
                        previewView
                    },
                    modifier = Modifier.fillMaxSize()
                )

                Box(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(260.dp)
                            .border(
                                width = 2.dp,
                                color = if (mismatchWarning != null) ThreatCrimson else LaserGreen,
                                shape = RoundedCornerShape(16.dp)
                            )
                    )
                }

                Column(
                    modifier = Modifier.fillMaxSize().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = headerTitle,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = LaserGreen,
                        letterSpacing = 1.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = subTitle,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TextPrimary,
                        textAlign = TextAlign.Center
                    )

                    if (timeLeftRatio != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { timeLeftRatio },
                            modifier = Modifier.fillMaxWidth(0.7f).height(4.dp),
                            color = if (timeLeftRatio <= 0.25f) ThreatCrimson else LaserGreen,
                            trackColor = SubtleBorder
                        )
                    }

                    if (mismatchWarning != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = mismatchWarning,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = ThreatCrimson,
                            textAlign = TextAlign.Center
                        )
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    IconButton(
                        onClick = {
                            isTorchOn = !isTorchOn
                            cameraControl?.enableTorch(isTorchOn)
                        },
                        modifier = Modifier
                            .size(56.dp)
                            .background(DarkSurface, CircleShape)
                            .border(1.dp, SubtleBorder, CircleShape)
                    ) {
                        Icon(
                            imageVector = if (isTorchOn) Icons.Default.FlashOn else Icons.Default.FlashOff,
                            contentDescription = "Torch Toggle",
                            tint = if (isTorchOn) LaserGreen else TextMuted
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (isTorchOn) "MANUAL TORCH ON" else "TORCH OFF (TAP TO TOGGLE)",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = TextMuted
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                }
            }
        }
    }

    private fun processImageProxyInternal(
        scanner: com.google.mlkit.vision.barcode.BarcodeScanner,
        imageProxy: ImageProxy,
        onScanned: (String) -> Unit
    ) {
        @androidx.camera.core.ExperimentalGetImage
        val mediaImage = imageProxy.image
        if (mediaImage != null) {
            val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
            scanner.process(image)
                .addOnSuccessListener { barcodes ->
                    for (barcode in barcodes) {
                        val raw = barcode.rawValue
                        if (!raw.isNullOrBlank()) {
                            onScanned(raw)
                            break
                        }
                    }
                }
                .addOnCompleteListener { imageProxy.close() }
        } else {
            imageProxy.close()
        }
    }

    @Composable
    private fun WakeUpCheckScreen(currentCheck: Int, totalChecks: Int, onTimeout: () -> Unit) {
        val remainingChecks = (totalChecks - currentCheck).coerceAtLeast(0)
        var checkTimeLeft by remember { mutableIntStateOf(30) }
        val hasCompletedCheck = remember(currentCheck) { AtomicBoolean(false) }

        LaunchedEffect(currentCheck) {
            checkTimeLeft = 30
            while (checkTimeLeft > 0) {
                delay(1000L)
                checkTimeLeft--
            }
            if (hasCompletedCheck.compareAndSet(false, true)) {
                onTimeout()
            }
        }

        val infiniteTransition = rememberInfiniteTransition(label = "pulse")
        val scale by infiniteTransition.animateFloat(
            initialValue = 0.95f,
            targetValue = 1.05f,
            animationSpec = infiniteRepeatable(
                animation = tween(600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulseScale"
        )

        Box(
            modifier = Modifier.fillMaxSize().background(PureBlack).padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "WAKELOCK // SURVEILLANCE ACTIVE",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = LaserGreen,
                    letterSpacing = 1.5.sp
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "CHECK $currentCheck OF $totalChecks",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "REMAINING CHECKS: $remainingChecks",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = WarningAmber
                )

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = "TIME TO CONFIRM: ${checkTimeLeft}s",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (checkTimeLeft <= 10) ThreatCrimson else LaserGreen
                )
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { checkTimeLeft / 30f },
                    modifier = Modifier.fillMaxWidth(0.7f).height(4.dp),
                    color = if (checkTimeLeft <= 10) ThreatCrimson else LaserGreen,
                    trackColor = SubtleBorder
                )

                Spacer(modifier = Modifier.height(50.dp))

                Button(
                    onClick = {
                        if (hasCompletedCheck.compareAndSet(false, true)) {
                            confirmAwakeSuccess()
                        }
                    },
                    modifier = Modifier.size(220.dp).scale(scale),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = LaserGreen)
                ) {
                    Text(
                        text = "I AM AWAKE",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = PureBlack
                    )
                }
            }
        }
    }

    @Composable
    private fun MathGauntletScreen(alarm: AlarmEntity) {
        val prefs = getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)

        val totalRounds = if (isPunishment) {
            prefs.getInt("punishment_total_rounds", alarm.penaltyRoundsCount.coerceAtLeast(100))
        } else {
            val baseRounds = alarm.roundsCount
            val multiplier = if (failedCheckIndex > 0) (failedCheckIndex + 2) else 1
            (baseRounds * multiplier).coerceAtLeast(1)
        }

        var currentRound by remember {
            mutableIntStateOf(if (isPunishment) prefs.getInt("punishment_current_round", 1) else 1)
        }

        val difficulty = if (isPunishment) MissionDifficulty.FIVE_DIGIT else alarm.missionDifficulty
        var problem by remember { mutableStateOf(MathMissionGenerator.generateProblem(difficulty)) }
        var userInput by remember { mutableStateOf("") }
        var feedbackMessage by remember { mutableStateOf<String?>(null) }
        var isAnswerCorrect by remember { mutableStateOf(false) }
        var isAdvancingRound by remember { mutableStateOf(false) }
        var showPinDialog by remember { mutableStateOf(false) }

        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator

        val roundTimeCap = if (isPunishment) 75 else alarm.timeoutSeconds
        var timeLeft by remember { mutableIntStateOf(roundTimeCap) }
        var activityWatchdogKey by remember { mutableIntStateOf(0) }
        var isAlarmCurrentlyBlasting by remember { mutableStateOf(false) }

        val cooldownEndTime = remember { prefs.getLong("punishment_cooldown_end_time", 0L) }
        var liveCooldownMillis by remember {
            mutableLongStateOf((cooldownEndTime - System.currentTimeMillis()).coerceAtLeast(0L))
        }

        LaunchedEffect(cooldownEndTime) {
            if (isPunishment && cooldownEndTime > System.currentTimeMillis()) {
                while (true) {
                    val remaining = cooldownEndTime - System.currentTimeMillis()
                    liveCooldownMillis = remaining.coerceAtLeast(0L)
                    if (remaining <= 0L) break
                    delay(1000L)
                }
            } else {
                liveCooldownMillis = 0L
            }
        }

        LaunchedEffect(Unit) {
            val muteGauntlet = Intent(this@AlarmTriggerActivity, PunishmentGauntletService::class.java).apply {
                action = PunishmentGauntletService.ACTION_MUTE_SIREN
            }
            startService(muteGauntlet)

            val muteAlarm = Intent(this@AlarmTriggerActivity, AlarmForegroundService::class.java).apply {
                action = AlarmForegroundService.ACTION_MUTE_TEMPORARY
            }
            startService(muteAlarm)

            isAlarmCurrentlyBlasting = false
        }

        LaunchedEffect(currentRound, problem, activityWatchdogKey) {
            timeLeft = roundTimeCap
            while (timeLeft > 0) {
                delay(1000L)
                timeLeft--
            }

            isAlarmCurrentlyBlasting = true
            vibrateError(vibrator)

            if (isPunishment) {
                val blastIntent = Intent(this@AlarmTriggerActivity, PunishmentGauntletService::class.java).apply {
                    action = PunishmentGauntletService.ACTION_BLAST_SIREN
                }
                startService(blastIntent)

                feedbackMessage = "75s TIMEOUT! PROGRESS WIPED TO ROUND 1 // SIREN ACTIVE"
                currentRound = 1
                prefs.edit().putInt("punishment_current_round", 1).apply()
                WakelockWidgetProvider.requestUpdate(this@AlarmTriggerActivity)
                userInput = ""
                isAdvancingRound = false
                problem = MathMissionGenerator.generateProblem(difficulty)
                activityWatchdogKey++
            } else {
                val sirenIntent = Intent(this@AlarmTriggerActivity, AlarmForegroundService::class.java).apply {
                    action = AlarmForegroundService.ACTION_RESUME_TONE
                    putExtra(AlarmForegroundService.EXTRA_ALARM_ID, alarm.id)
                }
                startService(sirenIntent)
                feedbackMessage = "INACTIVITY DETECTED // SIREN ACTIVE"
            }
        }

        fun onUserActivityInput(digit: String? = null, isBackspace: Boolean = false) {
            if (isAdvancingRound) return

            val muteGauntlet = Intent(this@AlarmTriggerActivity, PunishmentGauntletService::class.java).apply {
                action = PunishmentGauntletService.ACTION_MUTE_SIREN
            }
            startService(muteGauntlet)

            val muteAlarm = Intent(this@AlarmTriggerActivity, AlarmForegroundService::class.java).apply {
                action = AlarmForegroundService.ACTION_MUTE_TEMPORARY
            }
            startService(muteAlarm)

            isAlarmCurrentlyBlasting = false
            feedbackMessage = null

            if (isBackspace) {
                if (userInput.isNotEmpty()) {
                    userInput = userInput.dropLast(1)
                }
            } else if (digit != null && userInput.length < 15) {
                userInput += digit
            }

            activityWatchdogKey++
        }

        Box(
            modifier = Modifier.fillMaxSize().background(PureBlack)
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isPunishment) "BRUTAL GAUNTLET: ROUND $currentRound OF $totalRounds" else "ROUND $currentRound OF $totalRounds",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = if (isPunishment || failedCheckIndex > 0) ThreatCrimson else LaserGreen
                    )
                    Text(
                        text = "${timeLeft}s",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = if (timeLeft <= 15) ThreatCrimson else TextPrimary
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { timeLeft.toFloat() / roundTimeCap.toFloat() },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = if (isPunishment || timeLeft <= 15) ThreatCrimson else LaserGreen,
                    trackColor = SubtleBorder
                )

                if (isPunishment && liveCooldownMillis > 0L) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, ThreatCrimson, RoundedCornerShape(6.dp)),
                        colors = CardDefaults.cardColors(containerColor = DarkSurface),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "MASTER PIN LOCKOUT",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = ThreatCrimson
                            )
                            Text(
                                text = formatCooldownTime(liveCooldownMillis),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = WarningAmber
                            )
                        }
                    }
                }

                Text(
                    text = if (isAlarmCurrentlyBlasting) "PRESS ANY KEY TO MUTE" else "TYPE/BACKSPACE RESETS 75s // 0s WIPES PROGRESS TO 1",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isAlarmCurrentlyBlasting) ThreatCrimson else LaserGreen,
                    modifier = Modifier.padding(top = 6.dp)
                )

                Spacer(modifier = Modifier.height(14.dp))

                if (feedbackMessage != null) {
                    Text(
                        text = feedbackMessage!!,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = if (isAnswerCorrect) LaserGreen else ThreatCrimson,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            1.dp,
                            if (feedbackMessage != null && !isAnswerCorrect) ThreatCrimson else SubtleBorder,
                            RoundedCornerShape(8.dp)
                        ),
                    colors = CardDefaults.cardColors(containerColor = DarkSurface),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.End
                    ) {
                        problem.terms.forEachIndexed { index, num ->
                            Text(
                                text = if (index == 0) "  $num" else "+ $num",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary,
                                textAlign = TextAlign.End
                            )
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 8.dp),
                            color = SubtleBorder,
                            thickness = 1.dp
                        )
                        Text(
                            text = if (userInput.isEmpty()) "ENTER SUM" else userInput,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (userInput.isEmpty()) TextMuted else LaserGreen,
                            textAlign = TextAlign.End
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                NumericKeypad(
                    onDigit = { digit -> onUserActivityInput(digit = digit) },
                    onBackspace = { onUserActivityInput(isBackspace = true) },
                    onSubmit = {
                        if (isAdvancingRound) return@NumericKeypad
                        val isCorrect = MathMissionGenerator.validateAnswer(userInput, problem.correctSum)
                        if (isCorrect) {
                            isAdvancingRound = true
                            feedbackMessage = "CORRECT ANSWER ✓"
                            isAnswerCorrect = true
                            if (isAlarmCurrentlyBlasting) {
                                val muteIntent = Intent(this@AlarmTriggerActivity, PunishmentGauntletService::class.java).apply {
                                    action = PunishmentGauntletService.ACTION_MUTE_SIREN
                                }
                                startService(muteIntent)
                                isAlarmCurrentlyBlasting = false
                            }

                            CoroutineScope(Dispatchers.Main).launch {
                                delay(300)
                                if (currentRound < totalRounds) {
                                    currentRound++
                                    if (isPunishment) {
                                        prefs.edit().putInt("punishment_current_round", currentRound).apply()
                                        WakelockWidgetProvider.requestUpdate(this@AlarmTriggerActivity)
                                    }
                                    problem = MathMissionGenerator.generateProblem(difficulty)
                                    userInput = ""
                                    feedbackMessage = null
                                    isAdvancingRound = false
                                    activityWatchdogKey++
                                } else {
                                    onGauntletCompleted(alarm)
                                }
                            }
                        } else {
                            vibrateError(vibrator)
                            feedbackMessage = "WRONG! TRY AGAIN"
                            isAnswerCorrect = false
                            userInput = ""
                            activityWatchdogKey++
                        }
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = if (isPunishment && liveCooldownMillis > 0L) {
                        "[ EMERGENCY MASTER PIN (LOCKED: ${formatCooldownTime(liveCooldownMillis)}) ]"
                    } else {
                        "[ EMERGENCY MASTER PIN ]"
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = if (isPunishment && liveCooldownMillis > 0L) WarningAmber else TextMuted,
                    modifier = Modifier.clickable { showPinDialog = true }
                )
            }

            if (showPinDialog) {
                MasterPinVerificationDialog(
                    correctHash = alarm.masterPinHash,
                    isCooldownActive = isPunishment && liveCooldownMillis > 0L,
                    cooldownRemainingMillis = liveCooldownMillis,
                    onDismiss = { showPinDialog = false },
                    onSuccess = {
                        isLockdownActive = false
                        prefs.edit()
                            .putBoolean("is_lockdown_active", false)
                            .putBoolean("is_punishment_active", false)
                            .putInt("failed_check_index", 0)
                            .commit()

                        if (isPunishment) {
                            val serviceIntent = Intent(this@AlarmTriggerActivity, PunishmentGauntletService::class.java).apply {
                                action = PunishmentGauntletService.ACTION_TERMINATE_WITH_PIN
                            }
                            startService(serviceIntent)
                        } else {
                            stopService(Intent(this@AlarmTriggerActivity, AlarmForegroundService::class.java))
                        }
                        WakelockWidgetProvider.requestUpdate(this@AlarmTriggerActivity)
                        finish()
                    }
                )
            }
        }
    }

    private fun onGauntletCompleted(alarm: AlarmEntity) {
        isLockdownActive = false
        val prefs = getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)
        val wasPenalty = failedCheckIndex > 0

        prefs.edit()
            .putBoolean("is_lockdown_active", false)
            .putInt("failed_check_index", 0)
            .commit()
        failedCheckIndex = 0

        if (isPunishment) {
            val serviceIntent = Intent(this, PunishmentGauntletService::class.java).apply {
                action = PunishmentGauntletService.ACTION_COMPLETE_GAUNTLET
            }
            startService(serviceIntent)
            WakelockWidgetProvider.requestUpdate(this)
            finish()
        } else {
            val stopAlarmIntent = Intent(this, AlarmForegroundService::class.java).apply {
                action = AlarmForegroundService.ACTION_STOP_ALARM
            }
            startService(stopAlarmIntent)

            if (wasPenalty) {
                val resumeIntent = Intent(this, WakeUpSurveillanceService::class.java).apply {
                    action = WakeUpSurveillanceService.ACTION_RESUME_FROM_PENALTY
                    putExtra(WakeUpSurveillanceService.EXTRA_ALARM_ID, alarm.id)
                }
                startService(resumeIntent)
            } else if (alarm.wakeUpTotalDurationSeconds > 0) {
                val surveillanceIntent = Intent(this, WakeUpSurveillanceService::class.java).apply {
                    action = WakeUpSurveillanceService.ACTION_START_SURVEILLANCE
                    putExtra(WakeUpSurveillanceService.EXTRA_ALARM_ID, alarm.id)
                }
                startService(surveillanceIntent)
            }
            WakelockWidgetProvider.requestUpdate(this)
            finish()
        }
    }

    private fun vibrateSuccess(vibrator: Vibrator) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            vibrator.vibrate(120)
        }
    }

    private fun vibrateError(vibrator: Vibrator) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(250, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            vibrator.vibrate(250)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!isLockdownActive || isGymMode) {
            finish()
        }
    }
}

@Composable
fun NumericKeypad(
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onSubmit: () -> Unit
) {
    val keys = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf("⌫", "0", "GO")
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        keys.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                row.forEach { key ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(58.dp)
                            .background(
                                if (key == "GO") LaserGreen else ElevatedSurface,
                                RoundedCornerShape(6.dp)
                            )
                            .border(1.dp, SubtleBorder, RoundedCornerShape(6.dp))
                            .clickable {
                                when (key) {
                                    "⌫" -> onBackspace()
                                    "GO" -> onSubmit()
                                    else -> onDigit(key)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = key,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            color = if (key == "GO") PureBlack else TextPrimary
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun MasterPinVerificationDialog(
    correctHash: String,
    isCooldownActive: Boolean = false,
    cooldownRemainingMillis: Long = 0L,
    onDismiss: () -> Unit,
    onSuccess: () -> Unit
) {
    var enteredPin by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }

    val isActuallyLocked = isCooldownActive && cooldownRemainingMillis > 0L

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DarkSurface,
        title = {
            Text(
                text = if (isActuallyLocked) "PIN OVERRIDE LOCKED" else "ENTER MASTER PIN",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = ThreatCrimson
            )
        },
        text = {
            Column {
                if (isActuallyLocked) {
                    Text(
                        text = "PENALTY COOLDOWN ACTIVE // BYPASS RESTRICTED",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = ThreatCrimson
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ElevatedSurface, RoundedCornerShape(6.dp))
                            .border(1.dp, WarningAmber, RoundedCornerShape(6.dp))
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "TIME REMAINING",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TextMuted
                            )
                            Text(
                                text = formatCooldownTime(cooldownRemainingMillis),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = WarningAmber
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Master PIN is completely disabled until cooldown timer hits zero.\nPowering off phone resets timer back to beginning.",
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                } else {
                    Text(
                        text = "Authorization required to override protocol.",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = enteredPin,
                        onValueChange = { if (it.length <= 8) enteredPin = it },
                        singleLine = true,
                        isError = isError,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = LaserGreen,
                            unfocusedBorderColor = SubtleBorder,
                            focusedTextColor = TextPrimary
                        )
                    )
                    if (isError) {
                        Text(
                            text = "INVALID PIN // ACCESS DENIED",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = ThreatCrimson,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (!isActuallyLocked) {
                Button(
                    onClick = {
                        if (WakelockSecurity.verifyPin(enteredPin, correctHash)) {
                            onSuccess()
                        } else {
                            isError = true
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = LaserGreen)
                ) {
                    Text("VERIFY", color = PureBlack, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", color = TextSecondary)
            }
        }
    )
}
