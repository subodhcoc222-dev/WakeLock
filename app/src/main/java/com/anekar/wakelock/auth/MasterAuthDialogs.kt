package com.anekar.wakelock.auth

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.anekar.wakelock.ui.theme.*
import kotlinx.coroutines.delay
import java.util.Locale

private fun formatMmSs(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val m = safe / 60
    val s = safe % 60
    return String.format(Locale.US, "%02d:%02d", m, s)
}

private fun formatLockoutHms(millis: Long): String {
    if (millis <= 0L) return "00h 00m 00s"
    val totalSec = millis / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return String.format(Locale.US, "%02dh %02dm %02ds", h, m, s)
}

private fun formatBase32Grouped(base32: String): String {
    return base32.chunked(4).joinToString(" ")
}

// =========================================================================
// 1. MASTER TOTP VERIFICATION DIALOG (REPLACES STATIC MASTER PIN EVERYWHERE)
// =========================================================================
@Composable
fun MasterTotpVerificationDialog(
    title: String = "MASTER TOTP UNLOCK",
    subtitle: String = "Partner's SENTINEL KEY phone must be within 3–5m to receive BLE beacon.",
    isCooldownActive: Boolean = false,
    cooldownRemainingMillis: Long = 0L,
    onDismiss: () -> Unit,
    onSuccess: () -> Unit,
    onRequireSetup: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val isPenaltyLocked = isCooldownActive && cooldownRemainingMillis > 0L
    val lockedSecret = remember { WakeLockKeyStore.getLockedSecret(context) }
    val isTotpReady = lockedSecret != null && WakeLockKeyStore.isTotpLocked(context)

    val advertiser = remember { WakeLockBleAdvertiser(context.applicationContext) }
    val beaconState by advertiser.state.collectAsState()

    var enteredCode by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isAutoTimeOn by remember { mutableStateOf(TotpVerifier.isAutomaticNetworkTimeEnabled(context)) }
    var rateLimitRemainingMs by remember { mutableLongStateOf(WakeLockKeyStore.getLockoutRemainingMillis(context)) }
    var pendingEnableBluetoothAfterPerm by remember { mutableStateOf(false) }

    val enableBluetoothLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        if (lockedSecret != null && !isPenaltyLocked) {
            advertiser.start(lockedSecret, WakeLockBleAdvertiser.DEFAULT_UNLOCK_DURATION_SEC)
        }
    }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (pendingEnableBluetoothAfterPerm) {
            pendingEnableBluetoothAfterPerm = false
            if (WakeLockBleAdvertiser.hasConnectPermission(context)) {
                try {
                    enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        } else if (lockedSecret != null && !isPenaltyLocked) {
            advertiser.start(lockedSecret, WakeLockBleAdvertiser.DEFAULT_UNLOCK_DURATION_SEC)
        }
    }

    fun requestBluetoothTurnOn() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !WakeLockBleAdvertiser.hasConnectPermission(context)) {
            pendingEnableBluetoothAfterPerm = true
            blePermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            )
        } else {
            try {
                enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (e: Exception) {
                Toast.makeText(context, "Turn ON Bluetooth from Quick Panel", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun requestBlePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            pendingEnableBluetoothAfterPerm = false
            blePermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            )
        }
    }

    // Live 1s watchdog for Automatic Network Time & 60s Brute-Force Rate Limit
    LaunchedEffect(isTotpReady, isPenaltyLocked) {
        while (true) {
            isAutoTimeOn = TotpVerifier.isAutomaticNetworkTimeEnabled(context)
            rateLimitRemainingMs = WakeLockKeyStore.getLockoutRemainingMillis(context)
            delay(1000L)
        }
    }

    // Auto-start BLE beacon when dialog opens (ONLY if paired and NOT in penalty cooldown)
    LaunchedEffect(isTotpReady, isPenaltyLocked) {
        if (isTotpReady && !isPenaltyLocked && lockedSecret != null) {
            advertiser.start(lockedSecret, WakeLockBleAdvertiser.DEFAULT_UNLOCK_DURATION_SEC)
        } else {
            advertiser.stop()
        }
    }

    // Strict Zero-Battery-Drain Lifecycle: Stop immediately on Pause/Stop/Dispose
    DisposableEffect(lifecycleOwner, isTotpReady, isPenaltyLocked) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    advertiser.stop()
                }
                Lifecycle.Event.ON_RESUME -> {
                    isAutoTimeOn = TotpVerifier.isAutomaticNetworkTimeEnabled(context)
                    if (isTotpReady && !isPenaltyLocked && lockedSecret != null) {
                        val st = advertiser.state.value
                        if (st is WakeLockBleAdvertiser.BeaconState.Idle ||
                            st is WakeLockBleAdvertiser.BeaconState.BluetoothOff ||
                            st is WakeLockBleAdvertiser.BeaconState.PermissionMissing
                        ) {
                            advertiser.start(lockedSecret, WakeLockBleAdvertiser.DEFAULT_UNLOCK_DURATION_SEC)
                        }
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            advertiser.stop()
        }
    }

    Dialog(
        onDismissRequest = {
            advertiser.stop()
            onDismiss()
        },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, if (isPenaltyLocked) ThreatCrimson else SubtleBorder, RoundedCornerShape(12.dp)),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = if (isPenaltyLocked) ThreatCrimson else LaserGreen,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (isPenaltyLocked) "OVERRIDE LOCKED" else title,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = if (isPenaltyLocked) ThreatCrimson else TextPrimary
                    )
                }

                when {
                    isPenaltyLocked -> {
                        Text(
                            text = "PENALTY COOLDOWN ACTIVE // TOTP & BLE DISABLED",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = ThreatCrimson
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(ElevatedSurface, RoundedCornerShape(8.dp))
                                .border(1.dp, WarningAmber, RoundedCornerShape(8.dp))
                                .padding(14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "TIME REMAINING",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TextMuted
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = formatLockoutHms(cooldownRemainingMillis),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = WarningAmber
                                )
                            }
                        }
                        Text(
                            text = "Master TOTP override is completely locked until the penalty cooldown hits zero. Powering off resets the timer.",
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                    }

                    !isTotpReady -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(ElevatedSurface, RoundedCornerShape(8.dp))
                                .border(1.dp, WarningAmber, RoundedCornerShape(8.dp))
                                .padding(12.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "SENTINEL KEY NOT PAIRED",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = WarningAmber
                                )
                                Text(
                                    text = "Static Master PIN is permanently disabled. Pair your partner's SENTINEL KEY phone once to enable Master Unlock.",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }
                        }

                        if (onRequireSetup != null) {
                            Button(
                                onClick = {
                                    advertiser.stop()
                                    onDismiss()
                                    onRequireSetup()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = LaserGreen),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "OPEN 1-TIME SETUP",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = PureBlack
                                )
                            }
                        }
                    }

                    else -> {
                        Text(
                            text = subtitle,
                            fontSize = 11.sp,
                            color = TextSecondary
                        )

                        // Anti-Time-Travel Guard Banner
                        if (!isAutoTimeOn) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(PureBlack, RoundedCornerShape(8.dp))
                                    .border(1.dp, ThreatCrimson, RoundedCornerShape(8.dp))
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = "⚠ ENABLE AUTOMATIC NETWORK TIME\nManual device time detected. TOTP verification is blocked until Automatic Date & Time is enabled.",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    color = ThreatCrimson
                                )
                            }
                        }

                        // Live BLE Proximity Beacon Card
                        BleBeaconStatusCard(
                            state = beaconState,
                            onStartOrRestart = {
                                lockedSecret?.let {
                                    advertiser.start(it, WakeLockBleAdvertiser.DEFAULT_UNLOCK_DURATION_SEC)
                                }
                            },
                            onTurnOnBluetooth = { requestBluetoothTurnOn() },
                            onGrantBlePermission = { requestBlePermissions() }
                        )

                        // Anti-Brute-Force 60s Lockout Banner
                        val isRateLimited = rateLimitRemainingMs > 0L
                        if (isRateLimited) {
                            val secLeft = ((rateLimitRemainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(PureBlack, RoundedCornerShape(8.dp))
                                    .border(1.dp, ThreatCrimson, RoundedCornerShape(8.dp))
                                    .padding(10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "TOO MANY WRONG CODES // LOCKED FOR ${secLeft}s",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    color = ThreatCrimson
                                )
                            }
                        }

                        // 6-Digit TOTP Numeric Input
                        OutlinedTextField(
                            value = enteredCode,
                            onValueChange = { raw ->
                                val filtered = raw.filter { it.isDigit() }.take(6)
                                enteredCode = filtered
                                errorText = null
                            },
                            label = {
                                Text(
                                    text = "6-DIGIT SENTINEL KEY CODE",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp
                                )
                            },
                            singleLine = true,
                            enabled = isAutoTimeOn && !isRateLimited,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = LocalTextStyle.current.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 22.sp,
                                letterSpacing = 6.sp,
                                textAlign = TextAlign.Center,
                                color = TextPrimary
                            ),
                            isError = errorText != null,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = LaserGreen,
                                unfocusedBorderColor = SubtleBorder,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (errorText != null) {
                            Text(
                                text = errorText!!,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                color = ThreatCrimson,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        // Action Buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    advertiser.stop()
                                    onDismiss()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .border(1.dp, SubtleBorder, RoundedCornerShape(8.dp))
                            ) {
                                Text(
                                    text = "CANCEL",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }

                            Button(
                                onClick = {
                                    val secret = lockedSecret ?: return@Button
                                    when (
                                        val res = TotpVerifier.verifyCode(
                                            context = context,
                                            raw20ByteSecret = secret,
                                            enteredCode = enteredCode,
                                            enforceReplayProtection = true,
                                            applyRateLimit = true
                                        )
                                    ) {
                                        is TotpVerifier.VerifyResult.Success -> {
                                            advertiser.stop()
                                            onSuccess()
                                        }
                                        is TotpVerifier.VerifyResult.AutoTimeDisabled -> {
                                            isAutoTimeOn = false
                                            errorText = "ENABLE AUTOMATIC NETWORK TIME"
                                        }
                                        is TotpVerifier.VerifyResult.RateLimited -> {
                                            rateLimitRemainingMs = res.remainingMillis
                                            enteredCode = ""
                                            errorText = "5 WRONG ATTEMPTS // 60s LOCKOUT ACTIVE"
                                        }
                                        is TotpVerifier.VerifyResult.ReplayRejected -> {
                                            enteredCode = ""
                                            errorText = "CODE ALREADY USED // WAIT FOR NEXT 30s CODE"
                                        }
                                        is TotpVerifier.VerifyResult.InvalidCode -> {
                                            enteredCode = ""
                                            errorText = "INVALID CODE // ${res.attemptsLeft} ATTEMPTS LEFT"
                                        }
                                    }
                                },
                                enabled = isAutoTimeOn && !isRateLimited && enteredCode.length == 6,
                                colors = ButtonDefaults.buttonColors(containerColor = LaserGreen),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = "VERIFY",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = PureBlack
                                )
                            }
                        }
                    }
                }

                if (isPenaltyLocked || !isTotpReady) {
                    TextButton(
                        onClick = {
                            advertiser.stop()
                            onDismiss()
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("CLOSE", fontFamily = FontFamily.Monospace, color = TextSecondary)
                    }
                }
            }
        }
    }
}

// =========================================================================
// 2. ONE-TIME SETUP & SAFE RE-PAIRING DIALOG (PERMANENT QR BURN ON VERIFY)
// =========================================================================
@Composable
fun SentinelKeySetupDialog(
    isRePairingMode: Boolean = false,
    onDismiss: () -> Unit,
    onPairedAndLocked: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // First-time setup persists pending key until burned; Re-Pairing keeps temp key STRICTLY IN RAM (safe rollback)
    val pendingSecret = remember(isRePairingMode) {
        if (isRePairingMode) {
            WakeLockKeyStore.generateRandomSecret20Bytes()
        } else {
            WakeLockKeyStore.getOrCreatePendingSetupSecret(context)
        }
    }
    val base32Secret = remember(pendingSecret) { TotpVerifier.encodeBase32(pendingSecret) }
    val qrUri = remember(pendingSecret) { TotpVerifier.buildProvisioningUri(pendingSecret) }
    val qrBitmap = remember(qrUri) { QrBitmapGenerator.generateQrBitmap(qrUri, 560) }

    val advertiser = remember { WakeLockBleAdvertiser(context.applicationContext) }
    val beaconState by advertiser.state.collectAsState()

    var enteredCode by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isAutoTimeOn by remember { mutableStateOf(TotpVerifier.isAutomaticNetworkTimeEnabled(context)) }
    var rePairRemainingSec by remember { mutableIntStateOf(WakeLockBleAdvertiser.DEFAULT_REPAIR_DURATION_SEC) }
    var pendingEnableBluetoothAfterPerm by remember { mutableStateOf(false) }

    val isRePairExpired = isRePairingMode && rePairRemainingSec <= 0
    val beaconDuration = if (isRePairingMode) {
        WakeLockBleAdvertiser.DEFAULT_REPAIR_DURATION_SEC
    } else {
        WakeLockBleAdvertiser.DEFAULT_UNLOCK_DURATION_SEC
    }

    val enableBluetoothLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        if (!isRePairExpired) {
            advertiser.start(pendingSecret, beaconDuration)
        }
    }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (pendingEnableBluetoothAfterPerm) {
            pendingEnableBluetoothAfterPerm = false
            if (WakeLockBleAdvertiser.hasConnectPermission(context)) {
                try {
                    enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        } else if (!isRePairExpired) {
            advertiser.start(pendingSecret, beaconDuration)
        }
    }

    fun requestBluetoothTurnOn() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !WakeLockBleAdvertiser.hasConnectPermission(context)) {
            pendingEnableBluetoothAfterPerm = true
            blePermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            )
        } else {
            try {
                enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (e: Exception) {
                Toast.makeText(context, "Turn ON Bluetooth from Quick Panel", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun requestBlePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            pendingEnableBluetoothAfterPerm = false
            blePermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            )
        }
    }

    // 3-minute safe rollback countdown in Re-Pair mode + Auto-Time check
    LaunchedEffect(isRePairingMode) {
        while (true) {
            isAutoTimeOn = TotpVerifier.isAutomaticNetworkTimeEnabled(context)
            delay(1000L)
            if (isRePairingMode && rePairRemainingSec > 0) {
                rePairRemainingSec--
                if (rePairRemainingSec == 0) {
                    advertiser.stop()
                }
            }
        }
    }

    // CRITICAL: Auto-start BLE beacon with pendingSecret so partner scanning QR sees live proximity immediately
    LaunchedEffect(pendingSecret) {
        advertiser.start(pendingSecret, beaconDuration)
    }

    DisposableEffect(lifecycleOwner, pendingSecret) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    advertiser.stop()
                }
                Lifecycle.Event.ON_RESUME -> {
                    isAutoTimeOn = TotpVerifier.isAutomaticNetworkTimeEnabled(context)
                    if (!isRePairExpired) {
                        val st = advertiser.state.value
                        if (st is WakeLockBleAdvertiser.BeaconState.Idle ||
                            st is WakeLockBleAdvertiser.BeaconState.BluetoothOff ||
                            st is WakeLockBleAdvertiser.BeaconState.PermissionMissing
                        ) {
                            advertiser.start(pendingSecret, beaconDuration)
                        }
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            advertiser.stop()
        }
    }

    Dialog(
        onDismissRequest = {
            advertiser.stop()
            onDismiss()
        },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, LaserGreen, RoundedCornerShape(12.dp)),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (isRePairingMode) "PAIR NEW AUTHENTICATOR PHONE" else "SENTINEL KEY // 1-TIME SETUP",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = LaserGreen,
                    textAlign = TextAlign.Center
                )

                Text(
                    text = if (isRePairingMode) {
                        "Safe Rollback Active (${formatMmSs(rePairRemainingSec)} left). Old phone stays active until new 6-digit code is verified."
                    } else {
                        "1. Partner opens SENTINEL KEY (Card 2) & scans this QR.\n2. Enter the 6-digit code below to lock & permanently burn this QR."
                    },
                    fontSize = 11.sp,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )

                if (isRePairExpired) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PureBlack, RoundedCornerShape(8.dp))
                            .border(1.dp, WarningAmber, RoundedCornerShape(8.dp))
                            .padding(14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "3-MINUTE RE-PAIR SESSION EXPIRED\nOld authenticator phone remains active and untouched.",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = WarningAmber,
                            textAlign = TextAlign.Center
                        )
                    }
                    Button(
                        onClick = {
                            advertiser.stop()
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("CLOSE", fontFamily = FontFamily.Monospace, color = TextPrimary)
                    }
                } else {
                    if (!isAutoTimeOn) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(PureBlack, RoundedCornerShape(8.dp))
                                .border(1.dp, ThreatCrimson, RoundedCornerShape(8.dp))
                                .padding(10.dp)
                        ) {
                            Text(
                                text = "⚠ ENABLE AUTOMATIC NETWORK TIME before verifying setup.",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                color = ThreatCrimson
                            )
                        }
                    }

                    // Live BLE Proximity Beacon Card (runs automatically using pendingSecret)
                    BleBeaconStatusCard(
                        state = beaconState,
                        onStartOrRestart = { advertiser.start(pendingSecret, beaconDuration) },
                        onTurnOnBluetooth = { requestBluetoothTurnOn() },
                        onGrantBlePermission = { requestBlePermissions() }
                    )

                    // High-Contrast Offline QR Code
                    Box(
                        modifier = Modifier
                            .size(210.dp)
                            .background(Color.White, RoundedCornerShape(10.dp))
                            .padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "SENTINEL KEY Provisioning QR",
                            filterQuality = FilterQuality.None,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    // Copyable Manual Base32 Key
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PureBlack, RoundedCornerShape(8.dp))
                            .border(1.dp, SubtleBorder, RoundedCornerShape(8.dp))
                            .clickable {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("WakeLock Master Base32", base32Secret))
                                Toast.makeText(context, "MANUAL KEY COPIED ✓", Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "MANUAL BASE32 KEY (TAP TO COPY)",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                color = TextMuted
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = formatBase32Grouped(base32Secret),
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                color = TextPrimary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy Key",
                            tint = LaserGreen,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    // Verification 6-Digit Input
                    OutlinedTextField(
                        value = enteredCode,
                        onValueChange = { raw ->
                            enteredCode = raw.filter { it.isDigit() }.take(6)
                            errorText = null
                        },
                        label = {
                            Text(
                                text = "ENTER 6-DIGIT VERIFICATION CODE",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp
                            )
                        },
                        singleLine = true,
                        enabled = isAutoTimeOn,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = LocalTextStyle.current.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            letterSpacing = 6.sp,
                            textAlign = TextAlign.Center,
                            color = TextPrimary
                        ),
                        isError = errorText != null,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = LaserGreen,
                            unfocusedBorderColor = SubtleBorder,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (errorText != null) {
                        Text(
                            text = errorText!!,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = ThreatCrimson,
                            textAlign = TextAlign.Center
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                advertiser.stop()
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .border(1.dp, SubtleBorder, RoundedCornerShape(8.dp))
                        ) {
                            Text("CANCEL", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextSecondary)
                        }

                        Button(
                            onClick = {
                                when (
                                    val res = TotpVerifier.verifyCode(
                                        context = context,
                                        raw20ByteSecret = pendingSecret,
                                        enteredCode = enteredCode,
                                        enforceReplayProtection = false,
                                        applyRateLimit = false
                                    )
                                ) {
                                    is TotpVerifier.VerifyResult.Success -> {
                                        WakeLockKeyStore.finalizeAndLockSecret(
                                            context = context,
                                            raw20ByteSecret = pendingSecret,
                                            verifiedStep = res.matchedStep
                                        )
                                        advertiser.stop()
                                        Toast.makeText(
                                            context,
                                            if (isRePairingMode) "NEW PHONE LINKED & LOCKED ✓" else "SENTINEL KEY LOCKED // QR BURNED ✓",
                                            Toast.LENGTH_LONG
                                        ).show()
                                        onPairedAndLocked()
                                    }
                                    is TotpVerifier.VerifyResult.AutoTimeDisabled -> {
                                        isAutoTimeOn = false
                                        errorText = "ENABLE AUTOMATIC NETWORK TIME"
                                    }
                                    else -> {
                                        enteredCode = ""
                                        errorText = "CODE MISMATCH // CHECK PHONE CLOCK & RETRY"
                                    }
                                }
                            },
                            enabled = isAutoTimeOn && enteredCode.length == 6,
                            colors = ButtonDefaults.buttonColors(containerColor = LaserGreen),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1.3f)
                        ) {
                            Text(
                                text = if (isRePairingMode) "SWITCH & LOCK ✓" else "LOCK & BURN QR",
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
}

// =========================================================================
// 3. MASTER SETTINGS DIALOG (ACCESSIBLE ONLY AFTER LIVE TOTP UNLOCK)
// =========================================================================
@Composable
fun MasterSettingsDialog(
    onDismiss: () -> Unit,
    onStartRePair: () -> Unit
) {
    val context = LocalContext.current
    val autoTimeOk = remember { TotpVerifier.isAutomaticNetworkTimeEnabled(context) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, LaserGreen, RoundedCornerShape(12.dp)),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = LaserGreen,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "MASTER SETTINGS // UNLOCKED",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = LaserGreen
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PureBlack, RoundedCornerShape(8.dp))
                        .border(1.dp, SubtleBorder, RoundedCornerShape(8.dp))
                        .padding(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "• GLOBAL TOTP KEY: ENCRYPTED & LOCKED ✓",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = LaserGreen
                        )
                        Text(
                            text = "• SETUP QR CODE: PERMANENTLY BURNED ✓",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TextSecondary
                        )
                        Text(
                            text = "• STATIC MASTER PIN: PERMANENTLY DISABLED ✓",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TextSecondary
                        )
                        Text(
                            text = "• BLE PROXIMITY BEACON: ON-DEMAND ONLY (0% BG DRAIN)",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TextSecondary
                        )
                        Text(
                            text = if (autoTimeOk) "• AUTO NETWORK TIME: VERIFIED ✓" else "• AUTO NETWORK TIME: OFF ⚠",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = if (autoTimeOk) LaserGreen else ThreatCrimson
                        )
                    }
                }

                Button(
                    onClick = {
                        onDismiss()
                        onStartRePair()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, WarningAmber, RoundedCornerShape(8.dp))
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "PAIR NEW AUTHENTICATOR PHONE",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = WarningAmber
                        )
                        Text(
                            text = "3-min safe rollback: keeps old phone if cancelled",
                            fontSize = 10.sp,
                            color = TextMuted
                        )
                    }
                }

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("DONE", fontFamily = FontFamily.Monospace, color = TextPrimary)
                }
            }
        }
    }
}

// =========================================================================
// SHARED BLE PROXIMITY BEACON STATUS CARD
// =========================================================================
@Composable
private fun BleBeaconStatusCard(
    state: WakeLockBleAdvertiser.BeaconState,
    onStartOrRestart: () -> Unit,
    onTurnOnBluetooth: () -> Unit,
    onGrantBlePermission: () -> Unit
) {
    val borderColor = when (state) {
        is WakeLockBleAdvertiser.BeaconState.Broadcasting -> LaserGreen
        is WakeLockBleAdvertiser.BeaconState.BluetoothOff,
        is WakeLockBleAdvertiser.BeaconState.PermissionMissing,
        is WakeLockBleAdvertiser.BeaconState.Error -> ThreatCrimson
        else -> WarningAmber
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ElevatedSurface, RoundedCornerShape(8.dp))
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (state) {
            is WakeLockBleAdvertiser.BeaconState.Broadcasting -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(LaserGreen, CircleShape)
                        )
                        Icon(
                            imageVector = Icons.Default.Bluetooth,
                            contentDescription = null,
                            tint = LaserGreen,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "BLE BEACON LIVE",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = LaserGreen
                        )
                    }

                    Text(
                        text = formatMmSs(state.remainingSeconds),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = TextPrimary
                    )
                }
                Text(
                    text = "Broadcasting encrypted proximity handshake (auto-refreshes every 30s). No OS pairing needed.",
                    fontSize = 10.sp,
                    color = TextSecondary
                )
            }

            is WakeLockBleAdvertiser.BeaconState.BluetoothOff -> {
                Text(
                    text = "BLUETOOTH IS OFF",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = ThreatCrimson
                )
                Text(
                    text = "SENTINEL KEY requires direct BLE proximity signal to reveal the 6-digit code.",
                    fontSize = 10.sp,
                    color = TextSecondary
                )
                Button(
                    onClick = onTurnOnBluetooth,
                    colors = ButtonDefaults.buttonColors(containerColor = LaserGreen),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Bluetooth, contentDescription = null, tint = PureBlack, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "TURN ON BLUETOOTH",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = PureBlack
                    )
                }
            }

            is WakeLockBleAdvertiser.BeaconState.PermissionMissing -> {
                Text(
                    text = "NEARBY DEVICES PERMISSION MISSING",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = ThreatCrimson
                )
                Button(
                    onClick = onGrantBlePermission,
                    colors = ButtonDefaults.buttonColors(containerColor = LaserGreen),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "ALLOW NEARBY DEVICES",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = PureBlack
                    )
                }
            }

            is WakeLockBleAdvertiser.BeaconState.Unsupported -> {
                Text(
                    text = "BLE ADVERTISING UNSUPPORTED",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = WarningAmber
                )
                Text(
                    text = "BLE Advertising unsupported on this device — use SENTINEL KEY 24h Break-Glass if needed.",
                    fontSize = 10.sp,
                    color = TextSecondary
                )
            }

            is WakeLockBleAdvertiser.BeaconState.Expired,
            is WakeLockBleAdvertiser.BeaconState.Idle -> {
                Text(
                    text = if (state is WakeLockBleAdvertiser.BeaconState.Expired) {
                        "PROXIMITY BEACON WINDOW EXPIRED"
                    } else {
                        "PROXIMITY BEACON STANDBY"
                    },
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = WarningAmber
                )
                Button(
                    onClick = onStartOrRestart,
                    colors = ButtonDefaults.buttonColors(containerColor = PureBlack),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, LaserGreen, RoundedCornerShape(6.dp))
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, tint = LaserGreen, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "START PROXIMITY BEACON (2 MIN)",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = LaserGreen
                    )
                }
            }

            is WakeLockBleAdvertiser.BeaconState.Error -> {
                Text(
                    text = "BLE ERROR: ${state.message}",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = ThreatCrimson
                )
                Button(
                    onClick = onStartOrRestart,
                    colors = ButtonDefaults.buttonColors(containerColor = PureBlack),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, WarningAmber, RoundedCornerShape(6.dp))
                ) {
                    Text(
                        text = "RETRY BLE BEACON",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = WarningAmber
                    )
                }
            }
        }
    }
}
