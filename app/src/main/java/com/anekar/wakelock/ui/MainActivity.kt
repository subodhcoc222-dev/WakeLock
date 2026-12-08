package com.anekar.wakelock.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.anekar.wakelock.auth.MasterSettingsDialog
import com.anekar.wakelock.auth.MasterTotpVerificationDialog
import com.anekar.wakelock.auth.SentinelKeySetupDialog
import com.anekar.wakelock.auth.WakeLockKeyStore
import com.anekar.wakelock.data.database.WakelockDatabase
import com.anekar.wakelock.data.model.AlarmEntity
import com.anekar.wakelock.data.model.MissionDifficulty
import com.anekar.wakelock.receiver.AlarmScheduler
import com.anekar.wakelock.service.GymLocationService
import com.anekar.wakelock.ui.components.PermissionAuditCards
import com.anekar.wakelock.ui.components.checkPermissions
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
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

private const val MAX_PAUSE_DAYS = 10L
private const val MAX_PAUSE_MILLIS = MAX_PAUSE_DAYS * 24L * 60L * 60L * 1000L

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            WakelockTheme {
                var showSplash by remember { mutableStateOf(true) }

                LaunchedEffect(Unit) {
                    delay(1200)
                    showSplash = false
                }

                if (showSplash) {
                    SplashScreen()
                } else {
                    MainDashboardScreen()
                }
            }
        }
    }
}

private fun formatDurationHm(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val h = safe / 3600
    val m = (safe % 3600) / 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m"
        h > 0 -> "${h}h 00m"
        else -> "${m}m"
    }
}

private fun formatHmsCompact(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val h = safe / 3600
    val m = (safe % 3600) / 60
    val s = safe % 60
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
}

private fun formatDaysSummary(daysOfWeek: List<Int>): String {
    val validSet = daysOfWeek.filter { it in Calendar.SUNDAY..Calendar.SATURDAY }.toSet()
    if (validSet.isEmpty() || validSet.size == 7) return "EVERYDAY"

    val orderedLabels = listOf(
        Calendar.MONDAY to "MON",
        Calendar.TUESDAY to "TUE",
        Calendar.WEDNESDAY to "WED",
        Calendar.THURSDAY to "THU",
        Calendar.FRIDAY to "FRI",
        Calendar.SATURDAY to "SAT",
        Calendar.SUNDAY to "SUN"
    )
    return orderedLabels.filter { validSet.contains(it.first) }.joinToString(" ") { it.second }
}

private fun computeMetersBetween(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Float {
    val res = FloatArray(1)
    Location.distanceBetween(lat1, lng1, lat2, lng2, res)
    return res[0]
}

@Composable
fun SplashScreen() {
    Box(
        modifier = Modifier.fillMaxSize().background(PureBlack),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "W A K E L O C K",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 28.sp,
                color = TextPrimary,
                letterSpacing = 4.sp
            )
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(
                modifier = Modifier.width(180.dp),
                color = SubtleBorder,
                thickness = 1.dp
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "ENGINEERED BY SUBODH ANEKAR",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                color = LaserGreen,
                letterSpacing = 2.sp
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "v2.1 // SENTINEL KEY + GYM GPS",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = TextMuted,
                letterSpacing = 1.sp
            )
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainDashboardScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val db = remember { WakelockDatabase.getDatabase(context) }
    val prefs = remember { context.getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE) }

    var alarms by remember { mutableStateOf<List<AlarmEntity>>(emptyList()) }
    var permissionState by remember { mutableStateOf(checkPermissions(context)) }
    var isTotpPaired by remember { mutableStateOf(WakeLockKeyStore.isTotpLocked(context)) }
    var isSurveillanceActive by remember { mutableStateOf(false) }
    var activeCurrentCheck by remember { mutableIntStateOf(1) }
    var activeTotalChecks by remember { mutableIntStateOf(1) }

    // Live Gym Session State
    var isGymActive by remember { mutableStateOf(prefs.getBoolean("is_gym_active", false)) }
    var gymAlarmId by remember { mutableLongStateOf(prefs.getLong("gym_alarm_id", -1L)) }
    var isGymRinging by remember { mutableStateOf(prefs.getBoolean("is_gym_alarm_ringing", false)) }
    var isInsideGym by remember { mutableStateOf(prefs.getBoolean("is_currently_inside_gym", false)) }
    var gymAccumulatedSec by remember { mutableIntStateOf(prefs.getInt("gym_accumulated_seconds", 0)) }
    var gymTargetSec by remember { mutableIntStateOf(prefs.getInt("gym_target_seconds", 3600)) }
    var gymWindowEndTime by remember { mutableLongStateOf(prefs.getLong("gym_window_end_time", 0L)) }
    var gymLastDistance by remember { mutableFloatStateOf(prefs.getFloat("gym_last_distance_m", -1f)) }
    var gymStatusMessage by remember { mutableStateOf(prefs.getString("gym_status_message", "") ?: "") }
    var lastStaleResolveTriggerMs by remember { mutableLongStateOf(0L) }

    val isSystemLocked = isSurveillanceActive || isGymActive

    // Dialog States
    var showConfigDialog by remember { mutableStateOf(false) }
    var editingAlarm by remember { mutableStateOf<AlarmEntity?>(null) }
    var showTotpUnlockDialog by remember { mutableStateOf(false) }
    var totpDialogTitle by remember { mutableStateOf("MASTER TOTP UNLOCK") }
    var pendingVerifiedAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var alarmForPauseOptions by remember { mutableStateOf<AlarmEntity?>(null) }

    // One-Time Setup, Master Settings & Safe Re-Pairing Dialog States
    var showOneTimeSetupDialog by remember { mutableStateOf(false) }
    var showMasterSettingsDialog by remember { mutableStateOf(false) }
    var showRePairDialog by remember { mutableStateOf(false) }

    fun requestMasterTotpGate(title: String, onAuthorized: () -> Unit) {
        if (!WakeLockKeyStore.isTotpLocked(context)) {
            isTotpPaired = false
            Toast.makeText(
                context,
                "Pair SENTINEL KEY once to unlock Master Controls",
                Toast.LENGTH_SHORT
            ).show()
            showOneTimeSetupDialog = true
            return
        }
        totpDialogTitle = title
        pendingVerifiedAction = onAuthorized
        showTotpUnlockDialog = true
    }

    fun syncLivePrefs() {
        isGymActive = prefs.getBoolean("is_gym_active", false)
        gymAlarmId = prefs.getLong("gym_alarm_id", -1L)
        isGymRinging = prefs.getBoolean("is_gym_alarm_ringing", false)
        isInsideGym = prefs.getBoolean("is_currently_inside_gym", false)
        gymAccumulatedSec = prefs.getInt("gym_accumulated_seconds", 0)
        gymTargetSec = prefs.getInt("gym_target_seconds", 3600).coerceAtLeast(1)
        gymWindowEndTime = prefs.getLong("gym_window_end_time", 0L)
        gymLastDistance = prefs.getFloat("gym_last_distance_m", -1f)
        gymStatusMessage = prefs.getString("gym_status_message", "") ?: ""

        // SELF-HEAL WATCHDOG: If OS killed service right past window expiry, force clean resolution
        val now = System.currentTimeMillis()
        if (isGymActive && gymWindowEndTime > 0L && now > (gymWindowEndTime + 15_000L)) {
            if (now - lastStaleResolveTriggerMs > 15_000L) {
                lastStaleResolveTriggerMs = now
                try {
                    val resolveIntent = Intent(context, GymLocationService::class.java).apply {
                        action = GymLocationService.ACTION_WINDOW_EXPIRED
                    }
                    ContextCompat.startForegroundService(context, resolveIntent)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    fun refreshAlarms() {
        CoroutineScope(Dispatchers.IO).launch {
            val list = db.alarmDao().getAllAlarms()
            val updatedPerms = checkPermissions(context)
            val totpLockedNow = WakeLockKeyStore.isTotpLocked(context)
            val activeInPrefs = prefs.getBoolean("is_surveillance_active", false)
            val activeInDb = list.any { it.isSurveillanceActive }
            val isRunning = activeInPrefs || activeInDb
            val curCheck = prefs.getInt("cached_current_check", 1)
            val totChecks = prefs.getInt("cached_total_checks", 1)

            // 365-Day Self-Heal: Keep all enabled alarms registered with hardware AlarmManager
            if (updatedPerms.hasExactAlarm) {
                list.filter { it.isEnabled }.forEach { alarm ->
                    AlarmScheduler.scheduleAlarm(context, alarm)
                }
            }

            // Sync all 4 Monochrome Home Screen Widgets
            WakelockWidgetProvider.requestUpdate(context)

            withContext(Dispatchers.Main) {
                alarms = list
                permissionState = updatedPerms
                isTotpPaired = totpLockedNow
                isSurveillanceActive = isRunning
                activeCurrentCheck = curCheck
                activeTotalChecks = totChecks
                syncLivePrefs()
            }
        }
    }

    // Live 1-second HUD refresh while dashboard is open
    LaunchedEffect(Unit) {
        while (true) {
            syncLivePrefs()
            val activeInPrefs = prefs.getBoolean("is_surveillance_active", false)
            if (activeInPrefs != isSurveillanceActive) {
                refreshAlarms()
            }
            delay(1000L)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshAlarms()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Scaffold(
        containerColor = PureBlack,
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    if (isSystemLocked) {
                        Toast.makeText(
                            context,
                            "ACTIVE PROTOCOL LOCKDOWN // CANNOT ADD PROTOCOLS RIGHT NOW",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        editingAlarm = null
                        showConfigDialog = true
                    }
                },
                containerColor = if (isSystemLocked) DarkSurface else LaserGreen,
                contentColor = if (isSystemLocked) TextMuted else PureBlack,
                shape = CircleShape
            ) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = "Add Alarm Protocol",
                    tint = if (isSystemLocked) TextMuted else PureBlack
                )
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // HEADER
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "WAKELOCK",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            letterSpacing = 2.sp,
                            color = TextPrimary
                        )
                        Text(
                            text = if (isTotpPaired) "SENTINEL KEY LOCKED ✓" else "SETUP REQUIRED",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = if (isTotpPaired) LaserGreen else WarningAmber
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isTotpPaired) {
                            Box(
                                modifier = Modifier
                                    .background(DarkSurface, RoundedCornerShape(4.dp))
                                    .border(1.dp, SubtleBorder, RoundedCornerShape(4.dp))
                                    .clickable {
                                        if (isSystemLocked) {
                                            Toast.makeText(
                                                context,
                                                "LOCKED DURING ACTIVE PROTOCOL",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        } else {
                                            requestMasterTotpGate("UNLOCK MASTER SETTINGS") {
                                                showMasterSettingsDialog = true
                                            }
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = "Master Settings",
                                        tint = TextSecondary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = "MASTER",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp,
                                        color = TextSecondary
                                    )
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .background(DarkSurface, RoundedCornerShape(4.dp))
                                .border(
                                    1.dp,
                                    when {
                                        isSystemLocked -> ThreatCrimson
                                        permissionState.isAllGranted && isTotpPaired -> LaserGreen
                                        else -> ThreatCrimson
                                    },
                                    RoundedCornerShape(4.dp)
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = when {
                                    isGymActive -> "GYM LOCKED"
                                    isSurveillanceActive -> "AWAKE LOCKED"
                                    permissionState.isAllGranted && isTotpPaired -> "ARMED"
                                    else -> "UNPROTECTED"
                                },
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                color = when {
                                    isSystemLocked -> ThreatCrimson
                                    permissionState.isAllGranted && isTotpPaired -> LaserGreen
                                    else -> ThreatCrimson
                                }
                            )
                        }
                    }
                }
            }

            // SEPARATED 1-TIME SENTINEL KEY SETUP CARD (PERMANENTLY BURNED ONCE LOCKED)
            if (!isTotpPaired) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, WarningAmber, RoundedCornerShape(8.dp)),
                        colors = CardDefaults.cardColors(containerColor = ElevatedSurface),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = WarningAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "PAIR SENTINEL KEY (1-TIME SETUP)",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = WarningAmber
                                )
                            }

                            Text(
                                text = "Static Master PIN is permanently disabled. Pair your accountability partner's SENTINEL KEY phone once via QR + BLE proximity. Setup QR burns permanently after verification.",
                                fontSize = 11.sp,
                                color = TextSecondary
                            )

                            Button(
                                onClick = { showOneTimeSetupDialog = true },
                                colors = ButtonDefaults.buttonColors(containerColor = LaserGreen),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "START 1-TIME PAIRING SETUP",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    color = PureBlack
                                )
                            }
                        }
                    }
                }
            }

            // LIVE ACTIVE GYM SESSION BANNER
            if (isGymActive) {
                item {
                    val accentColor = when {
                        isGymRinging -> ThreatCrimson
                        isInsideGym -> LaserGreen
                        else -> WarningAmber
                    }
                    val remainingWindowMillis = (gymWindowEndTime - System.currentTimeMillis()).coerceAtLeast(0L)
                    val progress = (gymAccumulatedSec.toFloat() / gymTargetSec.toFloat()).coerceIn(0f, 1f)

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, accentColor, RoundedCornerShape(8.dp))
                            .clickable {
                                val openIntent = Intent(context, AlarmTriggerActivity::class.java).apply {
                                    putExtra("ALARM_ID", gymAlarmId)
                                    putExtra("IS_GYM_MODE", true)
                                    putExtra("IS_WAKEUP_CHECK", false)
                                    putExtra("IS_PUNISHMENT", false)
                                }
                                context.startActivity(openIntent)
                            },
                        colors = CardDefaults.cardColors(containerColor = ElevatedSurface),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = if (isInsideGym) Icons.Default.CheckCircle else Icons.Default.LocationOn,
                                        contentDescription = null,
                                        tint = accentColor,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = when {
                                            isGymRinging -> "GYM ALARM RINGING"
                                            isInsideGym -> "INSIDE GYM ✓ // TRACKING"
                                            else -> "GYM SESSION PAUSED"
                                        },
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = accentColor
                                    )
                                }
                                Text(
                                    text = "OPEN HUD →",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    color = TextSecondary
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "QUOTA: ${formatHmsCompact(gymAccumulatedSec)} / ${formatHmsCompact(gymTargetSec)}",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = TextPrimary
                                )
                                Text(
                                    text = if (gymLastDistance >= 0f) {
                                        if (gymLastDistance < 1000f) "${gymLastDistance.toInt()}m"
                                        else String.format(Locale.US, "%.2fkm", gymLastDistance / 1000f)
                                    } else "GPS...",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }

                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                color = LaserGreen,
                                trackColor = SubtleBorder
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = gymStatusMessage.ifBlank { "TRACKING ACTIVE" },
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TextMuted,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "DEADLINE: ${formatCooldownTime(remainingWindowMillis)}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = WarningAmber
                                )
                            }
                        }
                    }
                }
            }

            if (isSurveillanceActive) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth().border(1.dp, ThreatCrimson, RoundedCornerShape(8.dp)),
                        colors = CardDefaults.cardColors(containerColor = ElevatedSurface),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier.size(10.dp).background(ThreatCrimson, CircleShape)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "ACTIVE SURVEILLANCE LOCKDOWN",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = ThreatCrimson,
                                    letterSpacing = 1.sp
                                )
                                Text(
                                    text = "Cycle in progress [Check $activeCurrentCheck of $activeTotalChecks]. Adding, modifying, or deleting protocols is disabled until complete.",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TextMuted
                                )
                            }
                        }
                    }
                }
            }

            item {
                PermissionAuditCards(state = permissionState, onRefresh = { refreshAlarms() })
            }

            item {
                Text(
                    text = "CONFIGURED PROTOCOLS",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextMuted,
                    letterSpacing = 1.2.sp
                )
            }

            if (alarms.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "NO ACTIVE TARGETS CONFIGURED\nTAP + TO INITIALIZE PROTOCOL",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = TextMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                items(alarms, key = { it.id }) { alarm ->
                    AlarmProtocolCard(
                        alarm = alarm,
                        onCardClick = {
                            if (isSystemLocked) {
                                Toast.makeText(
                                    context,
                                    "ACTIVE PROTOCOL LOCKDOWN // CANNOT MODIFY PROTOCOLS",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                requestMasterTotpGate("EDIT PROTOCOL // TOTP") {
                                    editingAlarm = alarm
                                    showConfigDialog = true
                                }
                            }
                        },
                        onToggle = {
                            if (isSystemLocked) {
                                Toast.makeText(
                                    context,
                                    "ACTIVE PROTOCOL LOCKDOWN // CANNOT TOGGLE PROTOCOL",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                if (alarm.isEnabled) {
                                    requestMasterTotpGate("PAUSE / SKIP PROTOCOL") {
                                        alarmForPauseOptions = alarm
                                    }
                                } else {
                                    // Re-arming an inactive protocol is always allowed immediately
                                    CoroutineScope(Dispatchers.IO).launch {
                                        val rearmed = alarm.copy(
                                            isEnabled = true,
                                            skipNextOnce = false,
                                            pauseUntilTimestamp = 0L
                                        )
                                        db.alarmDao().updateAlarm(rearmed)
                                        AlarmScheduler.scheduleAlarm(context, rearmed)
                                        refreshAlarms()
                                    }
                                }
                            }
                        },
                        onResumeEarly = {
                            if (!isSystemLocked) {
                                CoroutineScope(Dispatchers.IO).launch {
                                    val resumed = alarm.copy(
                                        isEnabled = true,
                                        skipNextOnce = false,
                                        pauseUntilTimestamp = 0L
                                    )
                                    db.alarmDao().updateAlarm(resumed)
                                    AlarmScheduler.scheduleAlarm(context, resumed)
                                    refreshAlarms()
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(context, "PROTOCOL RESUMED ✓", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                        onDelete = {
                            if (isSystemLocked) {
                                Toast.makeText(
                                    context,
                                    "ACTIVE PROTOCOL LOCKDOWN // CANNOT DELETE PROTOCOL",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                requestMasterTotpGate("DELETE PROTOCOL // TOTP") {
                                    CoroutineScope(Dispatchers.IO).launch {
                                        AlarmScheduler.cancelAlarm(context, alarm.id)
                                        db.alarmDao().deleteAlarm(alarm)
                                        refreshAlarms()
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }

        // MASTER TOTP + BLE PROXIMITY VERIFICATION DIALOG
        if (showTotpUnlockDialog) {
            MasterTotpVerificationDialog(
                title = totpDialogTitle,
                subtitle = "Partner's SENTINEL KEY phone must be within 3–5m to receive BLE beacon.",
                onDismiss = {
                    showTotpUnlockDialog = false
                    pendingVerifiedAction = null
                },
                onSuccess = {
                    val actionToRun = pendingVerifiedAction
                    showTotpUnlockDialog = false
                    pendingVerifiedAction = null
                    actionToRun?.invoke()
                },
                onRequireSetup = {
                    showOneTimeSetupDialog = true
                }
            )
        }

        // ONE-TIME SETUP DIALOG (BURNS QR PERMANENTLY AFTER VERIFICATION)
        if (showOneTimeSetupDialog) {
            SentinelKeySetupDialog(
                isRePairingMode = false,
                onDismiss = { showOneTimeSetupDialog = false },
                onPairedAndLocked = {
                    showOneTimeSetupDialog = false
                    isTotpPaired = true
                    refreshAlarms()
                }
            )
        }

        // MASTER SETTINGS DIALOG (ACCESSIBLE ONLY AFTER LIVE TOTP UNLOCK)
        if (showMasterSettingsDialog) {
            MasterSettingsDialog(
                onDismiss = { showMasterSettingsDialog = false },
                onStartRePair = { showRePairDialog = true }
            )
        }

        // SAFE RE-PAIRING DIALOG (3-MIN RAM-ONLY ROLLBACK)
        if (showRePairDialog) {
            SentinelKeySetupDialog(
                isRePairingMode = true,
                onDismiss = { showRePairDialog = false },
                onPairedAndLocked = {
                    showRePairDialog = false
                    isTotpPaired = true
                    refreshAlarms()
                }
            )
        }

        // PROTOCOL PAUSE OPTIONS (STRICTLY 2 OPTIONS ONLY: 1-TIME SKIP OR MAX 10 DAYS PAUSE)
        alarmForPauseOptions?.let { targetAlarm ->
            ProtocolDeactivationOptionsDialog(
                alarm = targetAlarm,
                onDismiss = { alarmForPauseOptions = null },
                onSkipOnce = {
                    CoroutineScope(Dispatchers.IO).launch {
                        val updated = targetAlarm.copy(
                            isEnabled = true,
                            skipNextOnce = true
                        )
                        db.alarmDao().updateAlarm(updated)
                        AlarmScheduler.scheduleAlarm(context, updated)
                        refreshAlarms()
                        withContext(Dispatchers.Main) {
                            alarmForPauseOptions = null
                            Toast.makeText(context, "NEXT CYCLE SKIPPED (1-TIME) ✓", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onPauseTillDate = { pauseTimestamp ->
                    CoroutineScope(Dispatchers.IO).launch {
                        val now = System.currentTimeMillis()
                        val clampedTimestamp = pauseTimestamp.coerceIn(now + 60_000L, now + MAX_PAUSE_MILLIS)
                        val updated = targetAlarm.copy(
                            isEnabled = true,
                            skipNextOnce = false,
                            pauseUntilTimestamp = clampedTimestamp
                        )
                        db.alarmDao().updateAlarm(updated)
                        AlarmScheduler.scheduleAlarm(context, updated)
                        refreshAlarms()
                        withContext(Dispatchers.Main) {
                            alarmForPauseOptions = null
                            Toast.makeText(context, "PAUSED (AUTO-RESUMES ON DATE) ✓", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
        }

        if (showConfigDialog) {
            AddOrEditProtocolDialog(
                alarmToEdit = editingAlarm,
                onDismiss = {
                    showConfigDialog = false
                    editingAlarm = null
                },
                onSave = { updatedAlarm ->
                    CoroutineScope(Dispatchers.IO).launch {
                        if (editingAlarm != null) {
                            db.alarmDao().updateAlarm(updatedAlarm)
                            AlarmScheduler.cancelAlarm(context, updatedAlarm.id)
                            AlarmScheduler.scheduleAlarm(context, updatedAlarm)
                        } else {
                            val id = db.alarmDao().insertAlarm(updatedAlarm)
                            val inserted = updatedAlarm.copy(id = id)
                            AlarmScheduler.scheduleAlarm(context, inserted)
                        }
                        refreshAlarms()
                        withContext(Dispatchers.Main) {
                            showConfigDialog = false
                            editingAlarm = null
                        }
                    }
                }
            )
        }
    }
}

@Composable
fun ProtocolDeactivationOptionsDialog(
    alarm: AlarmEntity,
    onDismiss: () -> Unit,
    onSkipOnce: () -> Unit,
    onPauseTillDate: (Long) -> Unit
) {
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DarkSurface,
        title = {
            Text(
                text = "PROTOCOL PAUSE CONTROLS",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = LaserGreen
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Permanent turn-off is disabled. Choose temporary suspension (auto-resumes automatically):",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = TextSecondary
                )

                // OPTION 1: SKIP NEXT CYCLE (1-TIME)
                Button(
                    onClick = onSkipOnce,
                    colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth().border(1.dp, SubtleBorder, RoundedCornerShape(6.dp))
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(
                            text = "1. SKIP NEXT CYCLE (1-TIME)",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = TextPrimary
                        )
                        Text(
                            text = "Skips only the upcoming alarm run. Re-arms automatically right afterwards.",
                            fontSize = 10.sp,
                            color = TextMuted
                        )
                    }
                }

                // OPTION 2: PAUSE UNTIL SPECIFIC DATE (HARD CAPPED AT MAX 10 DAYS)
                Button(
                    onClick = {
                        val now = System.currentTimeMillis()
                        val maxPauseMillis = now + MAX_PAUSE_MILLIS
                        val calendar = Calendar.getInstance()
                        val dateDialog = DatePickerDialog(
                            context,
                            { _, year, month, day ->
                                TimePickerDialog(
                                    context,
                                    { _, hour, minute ->
                                        val targetCal = Calendar.getInstance().apply {
                                            set(year, month, day, hour, minute, 0)
                                            set(Calendar.MILLISECOND, 0)
                                        }
                                        val selectedMillis = targetCal.timeInMillis
                                        val currentNow = System.currentTimeMillis()
                                        val currentMax = currentNow + MAX_PAUSE_MILLIS

                                        when {
                                            selectedMillis <= currentNow -> {
                                                Toast.makeText(
                                                    context,
                                                    "Select a future date/time within 10 days",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                            selectedMillis > currentMax -> {
                                                Toast.makeText(
                                                    context,
                                                    "Capped at maximum 10-day pause limit",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                                onPauseTillDate(currentMax)
                                            }
                                            else -> {
                                                onPauseTillDate(selectedMillis)
                                            }
                                        }
                                    },
                                    calendar.get(Calendar.HOUR_OF_DAY),
                                    calendar.get(Calendar.MINUTE),
                                    false
                                ).show()
                            },
                            calendar.get(Calendar.YEAR),
                            calendar.get(Calendar.MONTH),
                            calendar.get(Calendar.DAY_OF_MONTH)
                        )
                        dateDialog.datePicker.minDate = now
                        dateDialog.datePicker.maxDate = maxPauseMillis
                        dateDialog.show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth().border(1.dp, WarningAmber, RoundedCornerShape(6.dp))
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(
                            text = "2. PAUSE UNTIL DATE (MAX 10 DAYS)",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = WarningAmber
                        )
                        Text(
                            text = "Pick any resume date within 10 days. Protocol auto-activates when timer ends.",
                            fontSize = 10.sp,
                            color = TextMuted
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", color = TextSecondary, fontFamily = FontFamily.Monospace)
            }
        }
    )
}

@Composable
fun AlarmProtocolCard(
    alarm: AlarmEntity,
    onCardClick: () -> Unit,
    onToggle: () -> Unit,
    onResumeEarly: () -> Unit,
    onDelete: () -> Unit
) {
    val amPm = if (alarm.hour >= 12) "PM" else "AM"
    val displayHour = when {
        alarm.hour == 0 -> 12
        alarm.hour > 12 -> alarm.hour - 12
        else -> alarm.hour
    }
    val timeFormatted = String.format(Locale.US, "%02d:%02d", displayHour, alarm.minute)

    val audioBadge = if (alarm.ringtoneUri.isNotBlank()) " • [CUSTOM AUDIO]" else ""

    val isTemporarilySuspended = alarm.skipNextOnce || alarm.pauseUntilTimestamp > System.currentTimeMillis()
    val suspensionBadge = when {
        alarm.skipNextOnce -> " • [NEXT RUN SKIPPED]"
        alarm.pauseUntilTimestamp > System.currentTimeMillis() -> {
            val sdf = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
            " • [PAUSED TILL ${sdf.format(alarm.pauseUntilTimestamp)}]"
        }
        else -> ""
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (alarm.isGymMode && alarm.isEnabled) LaserGreen.copy(alpha = 0.45f) else SubtleBorder,
                RoundedCornerShape(8.dp)
            )
            .clickable { onCardClick() },
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .background(ElevatedSurface, RoundedCornerShape(4.dp))
                        .border(1.dp, if (alarm.isGymMode) LaserGreen else SubtleBorder, RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (alarm.isGymMode) "GPS // GYM LOCATION" else "MORNING WAKE-UP",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        color = if (alarm.isGymMode) LaserGreen else TextSecondary
                    )
                }

                Text(
                    text = formatDaysSummary(alarm.daysOfWeek),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 9.sp,
                    color = if (alarm.isGymMode && alarm.hasHomeShield) WarningAmber else TextMuted
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = timeFormatted,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 36.sp,
                        color = if (alarm.isEnabled) TextPrimary else TextMuted
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = amPm,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (alarm.isEnabled) LaserGreen else TextMuted,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDelete) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Delete Alarm",
                            tint = TextMuted
                        )
                    }
                    Switch(
                        checked = alarm.isEnabled,
                        onCheckedChange = { onToggle() },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = LaserGreen,
                            checkedTrackColor = ElevatedSurface,
                            uncheckedThumbColor = TextMuted,
                            uncheckedTrackColor = DarkSurface
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (alarm.isGymMode) {
                val stayDisplay = formatDurationHm(alarm.gymStayTargetSeconds)
                val windowDisplay = formatDurationHm(alarm.gymWindowDurationSeconds)
                val shieldBadge = if (alarm.hasHomeShield) " • [HOME SHIELD]" else ""
                Text(
                    text = "STAY: $stayDisplay • WINDOW: $windowDisplay • RADIUS: ${alarm.gymRadiusMeters}m$shieldBadge$audioBadge$suspensionBadge",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = if (suspensionBadge.isNotEmpty()) WarningAmber else LaserGreen
                )
            } else {
                val taperText = if (alarm.taperIntervalSeconds > 0) {
                    val tInt = if (alarm.taperIntervalSeconds < 60) "${alarm.taperIntervalSeconds}s" else "${alarm.taperIntervalSeconds / 60}m"
                    val tDur = if (alarm.taperDurationSeconds < 60) "${alarm.taperDurationSeconds}s" else "${alarm.taperDurationSeconds / 60}m"
                    "⚡ TAPER ($tDur @ $tInt) ➔ "
                } else {
                    ""
                }
                val intervalDisplay = when {
                    alarm.wakeUpIntervalSeconds < 60 -> "${alarm.wakeUpIntervalSeconds}s"
                    else -> "${alarm.wakeUpIntervalSeconds / 60}m"
                }
                val durationDisplay = when {
                    alarm.wakeUpTotalDurationSeconds < 3600 -> "${alarm.wakeUpTotalDurationSeconds / 60}m"
                    else -> "${alarm.wakeUpTotalDurationSeconds / 3600}h"
                }

                val qrBadge = if (alarm.qrPayload.isNotBlank()) {
                    val countText = if (alarm.qrChecksCount > 0) "QR: 1st ${alarm.qrChecksCount} checks" else "QR: Alarm only"
                    " • [$countText]"
                } else {
                    ""
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${alarm.missionDifficulty.displayName} [x${alarm.roundsCount}]",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                    Text(text = "•", color = TextMuted)
                    Text(
                        text = "CHECK: $taperText$intervalDisplay / $durationDisplay$qrBadge$audioBadge$suspensionBadge",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = if (suspensionBadge.isNotEmpty()) WarningAmber else LaserGreen
                    )
                }
            }

            if (isTemporarilySuspended) {
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .background(ElevatedSurface, RoundedCornerShape(6.dp))
                        .border(1.dp, LaserGreen, RoundedCornerShape(6.dp))
                        .clickable { onResumeEarly() }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "RESUME NOW (CANCEL PAUSE/SKIP) ✓",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = LaserGreen
                    )
                }
            }
        }
    }
}

@Composable
fun AddOrEditProtocolDialog(
    alarmToEdit: AlarmEntity?,
    onDismiss: () -> Unit,
    onSave: (AlarmEntity) -> Unit
) {
    val context = LocalContext.current

    // Protocol Mode Toggle
    var isGymMode by remember { mutableStateOf(alarmToEdit?.isGymMode ?: false) }

    var hour24 by remember { mutableIntStateOf(alarmToEdit?.hour ?: if (isGymMode) 18 else 5) }
    var minute by remember { mutableIntStateOf(alarmToEdit?.minute ?: 0) }
    val selectedDays = remember {
        mutableStateListOf<Int>().apply {
            addAll(
                alarmToEdit?.daysOfWeek ?: listOf(
                    Calendar.MONDAY,
                    Calendar.TUESDAY,
                    Calendar.WEDNESDAY,
                    Calendar.THURSDAY,
                    Calendar.FRIDAY,
                    Calendar.SATURDAY,
                    Calendar.SUNDAY
                )
            )
        }
    }

    // Morning Wake-Up State
    var difficulty by remember { mutableStateOf(alarmToEdit?.missionDifficulty ?: MissionDifficulty.TWO_DIGIT) }
    var rounds by remember { mutableIntStateOf(alarmToEdit?.roundsCount ?: 5) }
    var taperIntervalSec by remember { mutableIntStateOf(alarmToEdit?.taperIntervalSeconds ?: 300) }
    var taperDurationSec by remember { mutableIntStateOf(alarmToEdit?.taperDurationSeconds ?: 1800) }
    var wakeIntervalSec by remember { mutableIntStateOf(alarmToEdit?.wakeUpIntervalSeconds ?: 600) }
    var wakeDurationSec by remember { mutableIntStateOf(alarmToEdit?.wakeUpTotalDurationSeconds ?: 7200) }
    var qrPayload by remember { mutableStateOf(alarmToEdit?.qrPayload ?: "") }
    var qrChecksCount by remember { mutableIntStateOf(alarmToEdit?.qrChecksCount ?: 3) }
    var showQrRegistrationScanner by remember { mutableStateOf(false) }

    // Gym Location Protocol State
    val initStaySec = alarmToEdit?.gymStayTargetSeconds ?: 3600
    var gymStayHours by remember { mutableIntStateOf(initStaySec / 3600) }
    var gymStayMinutes by remember { mutableIntStateOf((initStaySec % 3600) / 60) }

    val initWindowSec = alarmToEdit?.gymWindowDurationSeconds ?: 10800
    var gymWindowHours by remember { mutableIntStateOf(initWindowSec / 3600) }
    var gymWindowMinutes by remember { mutableIntStateOf((initWindowSec % 3600) / 60) }

    var gymLat by remember { mutableDoubleStateOf(alarmToEdit?.gymLat ?: 0.0) }
    var gymLng by remember { mutableDoubleStateOf(alarmToEdit?.gymLng ?: 0.0) }
    var gymRadiusMeters by remember { mutableIntStateOf(alarmToEdit?.gymRadiusMeters ?: 45) }
    var gymAccuracyGateMeters by remember { mutableIntStateOf(alarmToEdit?.gymAccuracyGateMeters ?: 35) }

    var hasHomeShield by remember { mutableStateOf(alarmToEdit?.hasHomeShield ?: false) }
    var homeLat by remember { mutableDoubleStateOf(alarmToEdit?.homeLat ?: 0.0) }
    var homeLng by remember { mutableDoubleStateOf(alarmToEdit?.homeLng ?: 0.0) }
    var homeExclusionMeters by remember { mutableIntStateOf(alarmToEdit?.homeExclusionMeters ?: 35) }

    var showGymCalibrator by remember { mutableStateOf(false) }
    var showHomeCalibrator by remember { mutableStateOf(false) }
    var manualGymCoordInput by remember { mutableStateOf("") }
    var manualHomeCoordInput by remember { mutableStateOf("") }
    var showManualGymInput by remember { mutableStateOf(false) }
    var showManualHomeInput by remember { mutableStateOf(false) }

    // CUSTOM SIREN / BEEP FILE
    var customAudioPath by remember { mutableStateOf(alarmToEdit?.ringtoneUri ?: "") }
    val audioFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val directory = File(context.filesDir, "custom_sirens").apply { if (!exists()) mkdirs() }
                val targetFile = File(directory, "siren_${System.currentTimeMillis()}.mp3")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output)
                    }
                }
                customAudioPath = targetFile.absolutePath
                Toast.makeText(context, "CUSTOM AUDIO ARMED ✓", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(context, "FAILED TO LOAD AUDIO", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // PENALTY GAUNTLET OPTIONS
    var penaltyRounds by remember { mutableIntStateOf(alarmToEdit?.penaltyRoundsCount ?: 100) }
    var penaltyCooldownSec by remember { mutableLongStateOf(alarmToEdit?.penaltyCooldownSeconds ?: 43200L) }
    var errorMessage by remember { mutableStateOf("") }

    val displayHour = when {
        hour24 == 0 -> 12
        hour24 > 12 -> hour24 - 12
        else -> hour24
    }
    val amPm = if (hour24 >= 12) "PM" else "AM"

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DarkSurface,
        title = {
            Text(
                text = if (alarmToEdit != null) "EDIT PROTOCOL" else "CONFIGURE PROTOCOL",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = TextPrimary
            )
        },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 0. MODE SWITCHER (MORNING WAKE-UP vs GYM LOCATION)
                item {
                    Text("PROTOCOL TYPE", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextMuted)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .background(if (!isGymMode) LaserGreen else ElevatedSurface, RoundedCornerShape(6.dp))
                                .border(1.dp, if (!isGymMode) LaserGreen else SubtleBorder, RoundedCornerShape(6.dp))
                                .clickable {
                                    isGymMode = false
                                    if (alarmToEdit == null) {
                                        hour24 = 5
                                        minute = 0
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "MORNING WAKE-UP",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                color = if (!isGymMode) PureBlack else TextSecondary
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .background(if (isGymMode) LaserGreen else ElevatedSurface, RoundedCornerShape(6.dp))
                                .border(1.dp, if (isGymMode) LaserGreen else SubtleBorder, RoundedCornerShape(6.dp))
                                .clickable {
                                    isGymMode = true
                                    if (alarmToEdit == null) {
                                        hour24 = 18
                                        minute = 0
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "GYM LOCATION",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                color = if (isGymMode) PureBlack else TextSecondary
                            )
                        }
                    }
                }

                // 1. Time Selector
                item {
                    Text(
                        text = if (isGymMode) "GYM ALARM START TIME (TAP TO CHANGE)" else "TARGET TIME (TAP TO CHANGE)",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TextMuted
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ElevatedSurface, RoundedCornerShape(8.dp))
                            .border(1.dp, SubtleBorder, RoundedCornerShape(8.dp))
                            .clickable {
                                TimePickerDialog(
                                    context,
                                    { _, selectedH, selectedM ->
                                        hour24 = selectedH
                                        minute = selectedM
                                    },
                                    hour24,
                                    minute,
                                    false
                                ).show()
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = String.format(Locale.US, "%02d:%02d", displayHour, minute),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            Box(
                                modifier = Modifier
                                    .background(PureBlack, RoundedCornerShape(4.dp))
                                    .border(1.dp, LaserGreen, RoundedCornerShape(4.dp))
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = amPm,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = LaserGreen
                                )
                            }
                        }
                    }
                }

                // 2. Day Selector
                item {
                    Text("REPEAT PROTOCOL DAYS", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextMuted)
                    Spacer(modifier = Modifier.height(6.dp))
                    val dayPairs = listOf(
                        Calendar.MONDAY to "M",
                        Calendar.TUESDAY to "T",
                        Calendar.WEDNESDAY to "W",
                        Calendar.THURSDAY to "T",
                        Calendar.FRIDAY to "F",
                        Calendar.SATURDAY to "S",
                        Calendar.SUNDAY to "S"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        dayPairs.forEach { (dayNum, name) ->
                            val isSelected = selectedDays.contains(dayNum)
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .background(
                                        if (isSelected) LaserGreen else ElevatedSurface,
                                        CircleShape
                                    )
                                    .border(1.dp, if (isSelected) LaserGreen else SubtleBorder, CircleShape)
                                    .clickable {
                                        if (isSelected) selectedDays.remove(dayNum) else selectedDays.add(dayNum)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = name,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = if (isSelected) PureBlack else TextSecondary
                                )
                            }
                        }
                    }
                }

                // =========================================================
                // GYM LOCATION PROTOCOL CONFIGURATION BLOCK
                // =========================================================
                if (isGymMode) {
                    item {
                        ExactHoursMinutesPicker(
                            title = "GYM STAY TIMER (REQUIRED WORKOUT TIME)",
                            hours = gymStayHours,
                            minutes = gymStayMinutes,
                            maxHours = 5,
                            accentColor = LaserGreen,
                            quickPresets = listOf(
                                Triple(0, 2, "2m (Test)"),
                                Triple(0, 45, "45m"),
                                Triple(1, 0, "1h 00m"),
                                Triple(1, 30, "1h 30m"),
                                Triple(2, 0, "2h 00m")
                            ),
                            onHoursChange = { gymStayHours = it },
                            onMinutesChange = { gymStayMinutes = it }
                        )
                    }

                    item {
                        ExactHoursMinutesPicker(
                            title = "TOTAL PENALTY WINDOW (DEADLINE)",
                            hours = gymWindowHours,
                            minutes = gymWindowMinutes,
                            maxHours = 12,
                            accentColor = WarningAmber,
                            quickPresets = listOf(
                                Triple(0, 5, "5m (Test)"),
                                Triple(2, 0, "2h 00m"),
                                Triple(3, 0, "3h 00m"),
                                Triple(4, 0, "4h 00m")
                            ),
                            onHoursChange = { gymWindowHours = it },
                            onMinutesChange = { gymWindowMinutes = it }
                        )
                    }

                    item {
                        Text(
                            text = "S-TIER GPS PRECISION PRESET",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = LaserGreen
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = gymRadiusMeters <= 55 && hasHomeShield,
                                onClick = {
                                    gymRadiusMeters = 45
                                    homeExclusionMeters = 35
                                    gymAccuracyGateMeters = 30
                                    hasHomeShield = true
                                },
                                label = { Text("CLOSE GYM (120m)", fontSize = 10.sp, fontFamily = FontFamily.Monospace) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = LaserGreen,
                                    selectedLabelColor = PureBlack
                                )
                            )
                            FilterChip(
                                selected = gymRadiusMeters >= 100 && !hasHomeShield,
                                onClick = {
                                    gymRadiusMeters = 120
                                    gymAccuracyGateMeters = 50
                                    hasHomeShield = false
                                },
                                label = { Text("FAR GYM (1km+)", fontSize = 10.sp, fontFamily = FontFamily.Monospace) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = LaserGreen,
                                    selectedLabelColor = PureBlack
                                )
                            )
                        }
                    }

                    item {
                        val isGymSet = gymLat != 0.0 || gymLng != 0.0
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(ElevatedSurface, RoundedCornerShape(8.dp))
                                .border(1.dp, if (isGymSet) LaserGreen else ThreatCrimson, RoundedCornerShape(8.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (isGymSet) "GYM ANCHOR LOCKED ✓" else "GYM LOCATION REQUIRED",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    color = if (isGymSet) LaserGreen else ThreatCrimson
                                )
                                Text(
                                    text = if (showManualGymInput) "HIDE MANUAL" else "PASTE COORDS",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TextSecondary,
                                    modifier = Modifier.clickable { showManualGymInput = !showManualGymInput }
                                )
                            }

                            if (isGymSet) {
                                Text(
                                    text = String.format(Locale.US, "LAT: %.6f  |  LNG: %.6f", gymLat, gymLng),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TextPrimary
                                )
                            }

                            Button(
                                onClick = { showGymCalibrator = true },
                                colors = ButtonDefaults.buttonColors(containerColor = PureBlack),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.fillMaxWidth().border(1.dp, LaserGreen, RoundedCornerShape(6.dp))
                            ) {
                                Icon(Icons.Default.LocationOn, contentDescription = null, tint = LaserGreen, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isGymSet) "RE-CALIBRATE GYM (15s GPS)" else "CALIBRATE AT GYM (15s GPS)",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    color = LaserGreen
                                )
                            }

                            if (showManualGymInput) {
                                OutlinedTextField(
                                    value = manualGymCoordInput,
                                    onValueChange = { manualGymCoordInput = it },
                                    label = { Text("Paste lat, lng (e.g. 16.6913, 74.2448)", fontSize = 10.sp) },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = LaserGreen,
                                        unfocusedBorderColor = SubtleBorder
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Button(
                                    onClick = {
                                        val parts = manualGymCoordInput.split(",")
                                        val pLat = parts.getOrNull(0)?.trim()?.toDoubleOrNull()
                                        val pLng = parts.getOrNull(1)?.trim()?.toDoubleOrNull()
                                        if (pLat != null && pLng != null && pLat in -90.0..90.0 && pLng in -180.0..180.0) {
                                            gymLat = pLat
                                            gymLng = pLng
                                            showManualGymInput = false
                                            Toast.makeText(context, "GYM COORDINATES SAVED ✓", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "INVALID FORMAT (Use: lat, lng)", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = LaserGreen),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("APPLY GYM COORDINATES", color = PureBlack, fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }

                            HorizontalDivider(color = SubtleBorder, thickness = 1.dp)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("GYM ZONE RADIUS", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = TextMuted)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    SmallStepButton("-") { if (gymRadiusMeters > 25) gymRadiusMeters -= 5 }
                                    Text(
                                        text = "${gymRadiusMeters}m",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = LaserGreen,
                                        modifier = Modifier.padding(horizontal = 12.dp)
                                    )
                                    SmallStepButton("+") { if (gymRadiusMeters < 250) gymRadiusMeters += 5 }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("GPS ACCURACY GATE", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = TextMuted)
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    listOf(25, 35, 50).forEach { gate ->
                                        Box(
                                            modifier = Modifier
                                                .background(if (gymAccuracyGateMeters == gate) LaserGreen else PureBlack, RoundedCornerShape(4.dp))
                                                .border(1.dp, SubtleBorder, RoundedCornerShape(4.dp))
                                                .clickable { gymAccuracyGateMeters = gate }
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text(
                                                text = "≤${gate}m",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (gymAccuracyGateMeters == gate) PureBlack else TextSecondary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        val isHomeSet = homeLat != 0.0 || homeLng != 0.0
                        val isGymSet = gymLat != 0.0 || gymLng != 0.0

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(ElevatedSurface, RoundedCornerShape(8.dp))
                                .border(1.dp, if (hasHomeShield) WarningAmber else SubtleBorder, RoundedCornerShape(8.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "HOME EXCLUSION SHIELD",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        color = if (hasHomeShield) WarningAmber else TextPrimary
                                    )
                                    Text(
                                        text = "Essential for close gyms (~120m) so GPS drift at home never counts.",
                                        fontSize = 10.sp,
                                        color = TextMuted
                                    )
                                }
                                Switch(
                                    checked = hasHomeShield,
                                    onCheckedChange = { hasHomeShield = it },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = WarningAmber,
                                        checkedTrackColor = PureBlack
                                    )
                                )
                            }

                            if (hasHomeShield) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = if (isHomeSet) "HOME LOCKED ✓" else "CALIBRATE HOME REQUIRED",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isHomeSet) LaserGreen else ThreatCrimson
                                    )
                                    Text(
                                        text = if (showManualHomeInput) "HIDE MANUAL" else "PASTE COORDS",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = TextSecondary,
                                        modifier = Modifier.clickable { showManualHomeInput = !showManualHomeInput }
                                    )
                                }

                                if (isHomeSet) {
                                    Text(
                                        text = String.format(Locale.US, "LAT: %.6f  |  LNG: %.6f", homeLat, homeLng),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = TextPrimary
                                    )
                                }

                                Button(
                                    onClick = { showHomeCalibrator = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = PureBlack),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.fillMaxWidth().border(1.dp, WarningAmber, RoundedCornerShape(6.dp))
                                ) {
                                    Icon(Icons.Default.Home, contentDescription = null, tint = WarningAmber, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isHomeSet) "RE-CALIBRATE HOME (15s GPS)" else "SET HOME LOCATION (15s GPS)",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        color = WarningAmber
                                    )
                                }

                                if (showManualHomeInput) {
                                    OutlinedTextField(
                                        value = manualHomeCoordInput,
                                        onValueChange = { manualHomeCoordInput = it },
                                        label = { Text("Paste home lat, lng", fontSize = 10.sp) },
                                        singleLine = true,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = WarningAmber,
                                            unfocusedBorderColor = SubtleBorder
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Button(
                                        onClick = {
                                            val parts = manualHomeCoordInput.split(",")
                                            val pLat = parts.getOrNull(0)?.trim()?.toDoubleOrNull()
                                            val pLng = parts.getOrNull(1)?.trim()?.toDoubleOrNull()
                                            if (pLat != null && pLng != null && pLat in -90.0..90.0 && pLng in -180.0..180.0) {
                                                homeLat = pLat
                                                homeLng = pLng
                                                showManualHomeInput = false
                                                Toast.makeText(context, "HOME COORDINATES SAVED ✓", Toast.LENGTH_SHORT).show()
                                            } else {
                                                Toast.makeText(context, "INVALID FORMAT (Use: lat, lng)", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = WarningAmber),
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("APPLY HOME COORDINATES", color = PureBlack, fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("HOME SHIELD RADIUS", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = TextMuted)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        SmallStepButton("-") { if (homeExclusionMeters > 15) homeExclusionMeters -= 5 }
                                        Text(
                                            text = "${homeExclusionMeters}m",
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            color = WarningAmber,
                                            modifier = Modifier.padding(horizontal = 12.dp)
                                        )
                                        SmallStepButton("+") { if (homeExclusionMeters < 100) homeExclusionMeters += 5 }
                                    }
                                }

                                if (isHomeSet && isGymSet) {
                                    val separation = computeMetersBetween(homeLat, homeLng, gymLat, gymLng)
                                    val safeMargin = separation > (gymRadiusMeters + homeExclusionMeters)
                                    Text(
                                        text = if (safeMargin) {
                                            "HOME ↔ GYM SEPARATION: ${separation.toInt()}m ✓ ZERO OVERLAP"
                                        } else {
                                            "HOME ↔ GYM: ${separation.toInt()}m (VORONOI MIDPOINT ACTIVE)"
                                        },
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (safeMargin) LaserGreen else WarningAmber
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // =========================================================
                    // MORNING WAKE-UP CONFIGURATION BLOCK
                    // =========================================================
                    item {
                        Text(
                            text = "PHYSICAL DESK QR ANCHOR",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (qrPayload.isNotBlank()) LaserGreen else TextMuted
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        if (qrPayload.isBlank()) {
                            Button(
                                onClick = { showQrRegistrationScanner = true },
                                colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth().border(1.dp, SubtleBorder, RoundedCornerShape(8.dp))
                            ) {
                                Icon(Icons.Default.QrCodeScanner, contentDescription = null, tint = LaserGreen)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("SCAN & REGISTER DESK QR", color = LaserGreen, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(ElevatedSurface, RoundedCornerShape(8.dp))
                                    .border(1.dp, LaserGreen, RoundedCornerShape(8.dp))
                                    .padding(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "TARGET ANCHOR LINKED ✓",
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp,
                                            color = LaserGreen
                                        )
                                        Text(
                                            text = if (qrPayload.length > 25) qrPayload.take(22) + "..." else qrPayload,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            color = TextSecondary
                                        )
                                    }
                                    Row {
                                        TextButton(onClick = { showQrRegistrationScanner = true }) {
                                            Text("RE-SCAN", color = LaserGreen, fontSize = 11.sp)
                                        }
                                        IconButton(onClick = { qrPayload = "" }) {
                                            Icon(Icons.Default.Close, contentDescription = "Clear QR", tint = ThreatCrimson)
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))
                                Text("MANDATORY QR SCAN CHECKS", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = TextMuted)
                                Spacer(modifier = Modifier.height(6.dp))

                                val qrOptions = listOf(
                                    0 to "0 (Alarm Only)",
                                    1 to "1 Check",
                                    2 to "2 Checks",
                                    3 to "3 Checks (Rec)",
                                    4 to "4 Checks",
                                    5 to "5 Checks",
                                    6 to "6 Checks"
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    qrOptions.forEach { (count, label) ->
                                        FilterChip(
                                            selected = qrChecksCount == count,
                                            onClick = { qrChecksCount = count },
                                            label = { Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = LaserGreen,
                                                selectedLabelColor = PureBlack
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text("NORMAL MATH ROUNDS", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextMuted)
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { if (rounds > 1) rounds-- },
                                    colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.size(48.dp).border(1.dp, SubtleBorder, RoundedCornerShape(6.dp)),
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Text("-", fontSize = 22.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                                }

                                Text(
                                    text = String.format(Locale.US, "%02d", rounds),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = LaserGreen,
                                    modifier = Modifier.padding(horizontal = 28.dp)
                                )

                                Button(
                                    onClick = { if (rounds < 50) rounds++ },
                                    colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.size(48.dp).border(1.dp, SubtleBorder, RoundedCornerShape(6.dp)),
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Text("+", fontSize = 22.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    item {
                        Text("MISSION DIFFICULTY (6-CHAIN)", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextMuted)
                        Spacer(modifier = Modifier.height(4.dp))
                        MissionDifficulty.entries.forEach { diff ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { difficulty = diff }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = difficulty == diff,
                                    onClick = { difficulty = diff },
                                    colors = RadioButtonDefaults.colors(selectedColor = LaserGreen)
                                )
                                Text(diff.displayName, fontSize = 13.sp, color = TextPrimary)
                            }
                        }
                    }

                    item {
                        Text(
                            text = "PHASE 1: TAPER CHECK INTERVAL",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (taperIntervalSec > 0) LaserGreen else TextMuted
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        val taperIntervals = listOf(
                            0 to "OFF",
                            30 to "30s (Test)",
                            60 to "1m (Test)",
                            120 to "2m (Test)",
                            300 to "5m (Prod)",
                            600 to "10m"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            taperIntervals.forEach { (sec, label) ->
                                FilterChip(
                                    selected = taperIntervalSec == sec,
                                    onClick = { taperIntervalSec = sec },
                                    label = { Text(label, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = LaserGreen,
                                        selectedLabelColor = PureBlack
                                    )
                                )
                            }
                        }
                    }

                    if (taperIntervalSec > 0) {
                        item {
                            Text("PHASE 1: TAPER DURATION", fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = LaserGreen)
                            Spacer(modifier = Modifier.height(6.dp))
                            val taperDurations = listOf(
                                60 to "1m (Test)",
                                120 to "2m (Test)",
                                300 to "5m (Test)",
                                900 to "15m",
                                1800 to "30m (Prod)"
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                taperDurations.forEach { (sec, label) ->
                                    FilterChip(
                                        selected = taperDurationSec == sec,
                                        onClick = { taperDurationSec = sec },
                                        label = { Text(label, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = LaserGreen,
                                            selectedLabelColor = PureBlack
                                        )
                                    )
                                }
                            }
                        }
                    }

                    item {
                        Text("REGULAR CHECK INTERVAL", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextMuted)
                        Spacer(modifier = Modifier.height(6.dp))
                        val intervals = listOf(
                            30 to "30s (Test)",
                            60 to "1m (Test)",
                            120 to "2m (Test)",
                            300 to "5m",
                            600 to "10m",
                            900 to "15m",
                            1200 to "20m"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            intervals.forEach { (sec, label) ->
                                FilterChip(
                                    selected = wakeIntervalSec == sec,
                                    onClick = { wakeIntervalSec = sec },
                                    label = { Text(label, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = LaserGreen,
                                        selectedLabelColor = PureBlack
                                    )
                                )
                            }
                        }
                    }

                    item {
                        Text("TOTAL SURVEILLANCE DURATION", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextMuted)
                        Spacer(modifier = Modifier.height(6.dp))
                        val durations = listOf(
                            60 to "1m (Test)",
                            120 to "2m (Test)",
                            300 to "5m (Test)",
                            3600 to "1 Hour",
                            7200 to "2 Hours",
                            10800 to "3 Hours",
                            14400 to "4 Hours",
                            18000 to "5 Hours"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            durations.forEach { (sec, label) ->
                                FilterChip(
                                    selected = wakeDurationSec == sec,
                                    onClick = { wakeDurationSec = sec },
                                    label = { Text(label, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = LaserGreen,
                                        selectedLabelColor = PureBlack
                                    )
                                )
                            }
                        }
                    }
                }

                // COMMON: CUSTOM SIREN / BEEP AUDIO PICKER
                item {
                    Text(
                        text = if (isGymMode) "GYM ALARM BEEP / AUDIO SOURCE" else "ALARM SIREN AUDIO SOURCE",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TextMuted
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    if (customAudioPath.isBlank()) {
                        Button(
                            onClick = { audioFilePickerLauncher.launch("audio/*") },
                            colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().border(1.dp, SubtleBorder, RoundedCornerShape(8.dp))
                        ) {
                            Icon(Icons.Default.Audiotrack, contentDescription = null, tint = LaserGreen)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("PICK CUSTOM AUDIO (MP3/WAV)", color = LaserGreen, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(ElevatedSurface, RoundedCornerShape(8.dp))
                                .border(1.dp, LaserGreen, RoundedCornerShape(8.dp))
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("CUSTOM AUDIO CLONED ✓", color = LaserGreen, fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text(File(customAudioPath).name, color = TextSecondary, fontSize = 10.sp)
                            }
                            Row {
                                TextButton(onClick = { audioFilePickerLauncher.launch("audio/*") }) {
                                    Text("CHANGE", color = LaserGreen, fontSize = 11.sp)
                                }
                                IconButton(onClick = { customAudioPath = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = null, tint = ThreatCrimson)
                                }
                            }
                        }
                    }
                }

                // COMMON: BRUTAL PENALTY GAUNTLET SETTINGS
                item {
                    Text(
                        text = if (isGymMode) "WINDOW EXPIRY / REBOOT PENALTY CONFIG" else "ANTI-REBOOT PENALTY CONFIG",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = ThreatCrimson
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    Text("PENALTY MATH ROUNDS (5-DIGIT 6-CHAIN)", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = TextMuted)
                    val roundOptions = listOf(
                        10 to "10 (Test)",
                        50 to "50",
                        100 to "100 (Rec)",
                        120 to "120"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        roundOptions.forEach { (r, label) ->
                            FilterChip(
                                selected = penaltyRounds == r,
                                onClick = { penaltyRounds = r },
                                label = { Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ThreatCrimson,
                                    selectedLabelColor = TextPrimary
                                )
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text("MASTER TOTP COOLDOWN PERIOD", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = TextMuted)
                    val cooldownOptions = listOf(
                        300L to "5m (Test)",
                        21600L to "6 Hours",
                        43200L to "12 Hours (Rec)",
                        86400L to "24 Hours (1 Day)",
                        172800L to "48 Hours (2 Days)"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        cooldownOptions.forEach { (sec, label) ->
                            FilterChip(
                                selected = penaltyCooldownSec == sec,
                                onClick = { penaltyCooldownSec = sec },
                                label = { Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = WarningAmber,
                                    selectedLabelColor = PureBlack
                                )
                            )
                        }
                    }
                }

                // GLOBAL SECURITY NOTICE (STATIC PIN REMOVED)
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PureBlack, RoundedCornerShape(8.dp))
                            .border(1.dp, SubtleBorder, RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            text = "PROTECTED BY GLOBAL SENTINEL KEY (TOTP + BLE PROXIMITY). No per-alarm static PIN required.",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TextSecondary
                        )
                    }

                    if (errorMessage.isNotEmpty()) {
                        Text(
                            text = errorMessage,
                            color = ThreatCrimson,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val stayTotalSec = (gymStayHours * 3600) + (gymStayMinutes * 60)
                    val windowTotalSec = (gymWindowHours * 3600) + (gymWindowMinutes * 60)

                    when {
                        selectedDays.isEmpty() -> {
                            errorMessage = "Please select at least 1 repeat day"
                        }
                        isGymMode && (gymLat == 0.0 && gymLng == 0.0) -> {
                            errorMessage = "Please calibrate or paste your Gym Location"
                        }
                        isGymMode && hasHomeShield && (homeLat == 0.0 && homeLng == 0.0) -> {
                            errorMessage = "Home Shield ON: Please calibrate your Home Location"
                        }
                        isGymMode && stayTotalSec < 60 -> {
                            errorMessage = "Gym Stay Timer must be at least 1 minute"
                        }
                        isGymMode && windowTotalSec <= stayTotalSec -> {
                            errorMessage = "Penalty Window must be longer than Gym Stay Timer"
                        }
                        else -> {
                            val updatedAlarm = AlarmEntity(
                                id = alarmToEdit?.id ?: 0L,
                                hour = hour24,
                                minute = minute,
                                label = if (isGymMode) "GYM LOCATION PROTOCOL" else "ALARM PROTOCOL",
                                daysOfWeek = selectedDays.distinct(),
                                isEnabled = alarmToEdit?.isEnabled ?: true,
                                ringtoneUri = customAudioPath,
                                missionDifficulty = difficulty,
                                roundsCount = rounds,
                                timeoutSeconds = difficulty.defaultTimeoutSec,
                                taperIntervalSeconds = taperIntervalSec,
                                taperDurationSeconds = taperDurationSec,
                                wakeUpIntervalSeconds = wakeIntervalSec,
                                wakeUpTotalDurationSeconds = wakeDurationSec,
                                masterPinHash = alarmToEdit?.masterPinHash ?: "",
                                qrPayload = qrPayload,
                                qrChecksCount = qrChecksCount,
                                penaltyRoundsCount = penaltyRounds,
                                penaltyCooldownSeconds = penaltyCooldownSec,
                                skipNextOnce = alarmToEdit?.skipNextOnce ?: false,
                                pauseUntilTimestamp = alarmToEdit?.pauseUntilTimestamp ?: 0L,
                                isGymMode = isGymMode,
                                gymLat = gymLat,
                                gymLng = gymLng,
                                gymRadiusMeters = gymRadiusMeters,
                                homeLat = homeLat,
                                homeLng = homeLng,
                                hasHomeShield = hasHomeShield,
                                homeExclusionMeters = homeExclusionMeters,
                                gymAccuracyGateMeters = gymAccuracyGateMeters,
                                gymStayTargetSeconds = stayTotalSec,
                                gymWindowDurationSeconds = windowTotalSec
                            )
                            onSave(updatedAlarm)
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = LaserGreen)
            ) {
                Text(
                    if (alarmToEdit != null) "UPDATE PROTOCOL" else "ARM PROTOCOL",
                    color = PureBlack,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", color = TextSecondary)
            }
        }
    )

    if (showQrRegistrationScanner) {
        DeskQrRegistrationDialog(
            onDismiss = { showQrRegistrationScanner = false },
            onScanned = { payload ->
                qrPayload = payload
                showQrRegistrationScanner = false
            }
        )
    }

    if (showGymCalibrator) {
        GpsCalibrationDialog(
            title = "CALIBRATING GYM ANCHOR",
            subtitle = "Stand inside your gym. Collecting 15s weighted GPS centroid for S-Tier precision.",
            accentColor = LaserGreen,
            referenceLat = if (hasHomeShield && (homeLat != 0.0 || homeLng != 0.0)) homeLat else null,
            referenceLng = if (hasHomeShield && (homeLat != 0.0 || homeLng != 0.0)) homeLng else null,
            referenceLabel = "DIST FROM HOME",
            onDismiss = { showGymCalibrator = false },
            onCalibrated = { lat, lng ->
                gymLat = lat
                gymLng = lng
                showGymCalibrator = false
                Toast.makeText(context, "GYM ANCHOR CALIBRATED ✓", Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (showHomeCalibrator) {
        GpsCalibrationDialog(
            title = "CALIBRATING HOME SHIELD",
            subtitle = "Stand inside your room at home. Prevents 120m close-gym GPS drift from counting at home.",
            accentColor = WarningAmber,
            referenceLat = if (gymLat != 0.0 || gymLng != 0.0) gymLat else null,
            referenceLng = if (gymLat != 0.0 || gymLng != 0.0) gymLng else null,
            referenceLabel = "DIST FROM GYM",
            onDismiss = { showHomeCalibrator = false },
            onCalibrated = { lat, lng ->
                homeLat = lat
                homeLng = lng
                showHomeCalibrator = false
                Toast.makeText(context, "HOME SHIELD CALIBRATED ✓", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun SmallStepButton(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .background(PureBlack, RoundedCornerShape(4.dp))
            .border(1.dp, SubtleBorder, RoundedCornerShape(4.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = TextPrimary
        )
    }
}

@Composable
private fun ExactHoursMinutesPicker(
    title: String,
    hours: Int,
    minutes: Int,
    maxHours: Int,
    accentColor: androidx.compose.ui.graphics.Color,
    quickPresets: List<Triple<Int, Int, String>>,
    onHoursChange: (Int) -> Unit,
    onMinutesChange: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ElevatedSurface, RoundedCornerShape(8.dp))
            .border(1.dp, SubtleBorder, RoundedCornerShape(8.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = accentColor
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("HOURS", fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = TextMuted)
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SmallStepButton("-") { if (hours > 0) onHoursChange(hours - 1) }
                    Text(
                        text = String.format(Locale.US, "%02dh", hours),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = TextPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp)
                    )
                    SmallStepButton("+") { if (hours < maxHours) onHoursChange(hours + 1) }
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("MINUTES", fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = TextMuted)
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SmallStepButton("-") {
                        if (minutes > 0) onMinutesChange(minutes - 1) else onMinutesChange(59)
                    }
                    Text(
                        text = String.format(Locale.US, "%02dm", minutes),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 10.dp)
                    )
                    SmallStepButton("+") {
                        if (minutes < 59) onMinutesChange(minutes + 1) else onMinutesChange(0)
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            quickPresets.forEach { (presetH, presetM, label) ->
                val selected = hours == presetH && minutes == presetM
                FilterChip(
                    selected = selected,
                    onClick = {
                        onHoursChange(presetH)
                        onMinutesChange(presetM)
                    },
                    label = { Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = accentColor,
                        selectedLabelColor = PureBlack
                    )
                )
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
fun GpsCalibrationDialog(
    title: String,
    subtitle: String,
    accentColor: androidx.compose.ui.graphics.Color,
    referenceLat: Double? = null,
    referenceLng: Double? = null,
    referenceLabel: String = "",
    onDismiss: () -> Unit,
    onCalibrated: (Double, Double) -> Unit
) {
    val context = LocalContext.current
    var hasFinePermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasFinePermission = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
    }

    val collectedFixes = remember { mutableStateListOf<Location>() }
    var elapsedSec by remember { mutableIntStateOf(0) }
    var liveLat by remember { mutableDoubleStateOf(0.0) }
    var liveLng by remember { mutableDoubleStateOf(0.0) }
    var liveAccuracy by remember { mutableFloatStateOf(-1f) }
    var gpsStatus by remember { mutableStateOf("SEARCHING SATELLITES...") }
    var hasGpsFix by remember { mutableStateOf(false) }
    val hasDeliveredResult = remember { AtomicBoolean(false) }

    fun computeWeightedCentroid(): Pair<Double, Double>? {
        if (collectedFixes.isEmpty()) return null
        var sumWeight = 0.0
        var sumLat = 0.0
        var sumLng = 0.0
        for (loc in collectedFixes) {
            val acc = max(loc.accuracy.toDouble(), 1.0)
            val weight = 1.0 / (acc * acc)
            sumWeight += weight
            sumLat += loc.latitude * weight
            sumLng += loc.longitude * weight
        }
        return if (sumWeight > 0.0) Pair(sumLat / sumWeight, sumLng / sumWeight) else null
    }

    fun deliverCalibratedResult(lat: Double, lng: Double) {
        if (hasDeliveredResult.compareAndSet(false, true)) {
            onCalibrated(lat, lng)
        }
    }

    LaunchedEffect(hasFinePermission) {
        if (!hasFinePermission) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        } else {
            while (elapsedSec < 15) {
                delay(1000L)
                elapsedSec++
            }
            val centroid = computeWeightedCentroid()
            if (centroid != null) {
                deliverCalibratedResult(centroid.first, centroid.second)
            } else {
                gpsStatus = "STILL WAITING FOR GPS LOCK... STEP NEAR GATE/WINDOW"
            }
        }
    }

    DisposableEffect(hasFinePermission) {
        if (!hasFinePermission) {
            onDispose { }
        } else {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

            val gpsListener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    hasGpsFix = true
                    liveLat = location.latitude
                    liveLng = location.longitude
                    liveAccuracy = location.accuracy
                    if (location.accuracy <= 45f) {
                        collectedFixes.add(location)
                        gpsStatus = "GPS LOCKED (±${location.accuracy.toInt()}m) // SAMPLING"
                    } else {
                        gpsStatus = "WEAK GPS (±${location.accuracy.toInt()}m) // REFINING..."
                    }
                }

                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {
                    gpsStatus = "GPS IS OFF // ENABLE LOCATION"
                }

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }

            val netListener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (!hasGpsFix && elapsedSec >= 8 && location.accuracy <= 40f) {
                        liveLat = location.latitude
                        liveLng = location.longitude
                        liveAccuracy = location.accuracy
                        collectedFixes.add(location)
                        gpsStatus = "HYBRID LOCK (±${location.accuracy.toInt()}m)"
                    }
                }

                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }

            try {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, gpsListener, Looper.getMainLooper())
                } else {
                    gpsStatus = "GPS IS OFF // TURN ON DEVICE LOCATION"
                }
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 0f, netListener, Looper.getMainLooper())
                }
            } catch (e: Exception) {
                e.printStackTrace()
                gpsStatus = "LOCATION ERROR"
            }

            onDispose {
                try {
                    lm.removeUpdates(gpsListener)
                    lm.removeUpdates(netListener)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, accentColor, RoundedCornerShape(12.dp)),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = title,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = accentColor
                )
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )

                LinearProgressIndicator(
                    progress = { (elapsedSec / 15f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(5.dp),
                    color = accentColor,
                    trackColor = SubtleBorder
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PureBlack, RoundedCornerShape(8.dp))
                        .border(1.dp, SubtleBorder, RoundedCornerShape(8.dp))
                        .padding(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = gpsStatus,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = if (collectedFixes.isNotEmpty()) LaserGreen else WarningAmber
                        )
                        Text(
                            text = "TIME: ${elapsedSec}s / 15s  |  SAMPLES: ${collectedFixes.size}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TextPrimary
                        )
                        Text(
                            text = if (liveAccuracy >= 0f) "LIVE ACCURACY: ±${String.format(Locale.US, "%.1f", liveAccuracy)}m" else "LIVE ACCURACY: --",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = when {
                                liveAccuracy in 0f..20f -> LaserGreen
                                liveAccuracy in 20f..35f -> WarningAmber
                                else -> TextMuted
                            }
                        )
                        if (liveLat != 0.0 || liveLng != 0.0) {
                            Text(
                                text = String.format(Locale.US, "COORDS: %.6f, %.6f", liveLat, liveLng),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TextSecondary
                            )
                            if (referenceLat != null && referenceLng != null) {
                                val dist = computeMetersBetween(liveLat, liveLng, referenceLat, referenceLng)
                                Text(
                                    text = "$referenceLabel: ${dist.toInt()}m",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    color = accentColor
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("CANCEL", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextSecondary)
                    }

                    Button(
                        onClick = {
                            val centroid = computeWeightedCentroid()
                            if (centroid != null) {
                                deliverCalibratedResult(centroid.first, centroid.second)
                            }
                        },
                        enabled = collectedFixes.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "LOCK NOW ✓",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = PureBlack
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DeskQrRegistrationDialog(
    onDismiss: () -> Unit,
    onScanned: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnScanned by rememberUpdatedState(onScanned)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val hasScannedOnce = remember { AtomicBoolean(false) }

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

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier.fillMaxWidth().height(420.dp),
            colors = CardDefaults.cardColors(containerColor = PureBlack),
            shape = RoundedCornerShape(12.dp)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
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
                                    processRegistrationImageProxy(scanner, imageProxy) { raw ->
                                        if (hasScannedOnce.compareAndSet(false, true)) {
                                            mainHandler.post {
                                                latestOnScanned(raw)
                                            }
                                        }
                                    }
                                }

                                try {
                                    cameraProvider.unbindAll()
                                    cameraProvider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        analysis
                                    )
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                }
                            }, ContextCompat.getMainExecutor(ctx))
                            previewView
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier.size(200.dp).border(2.dp, LaserGreen, RoundedCornerShape(12.dp))
                        )
                    }

                    Column(
                        modifier = Modifier.fillMaxSize().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "POINT CAMERA AT DESK QR",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = LaserGreen
                        )
                        Button(
                            onClick = onDismiss,
                            colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface)
                        ) {
                            Text("CANCEL", color = TextPrimary, fontSize = 11.sp)
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(20.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("CAMERA ACCESS REQUIRED", color = ThreatCrimson, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                            colors = ButtonDefaults.buttonColors(containerColor = LaserGreen)
                        ) {
                            Text("GRANT PERMISSION", color = PureBlack)
                        }
                    }
                }
            }
        }
    }
}

private fun processRegistrationImageProxy(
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
