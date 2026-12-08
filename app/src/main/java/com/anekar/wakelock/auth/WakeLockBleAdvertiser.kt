package com.anekar.wakelock.auth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class WakeLockBleAdvertiser(private val context: Context) {

    sealed class BeaconState {
        object Idle : BeaconState()
        data class Broadcasting(val remainingSeconds: Int, val currentStep: Long) : BeaconState()
        object BluetoothOff : BeaconState()
        object PermissionMissing : BeaconState()
        object Unsupported : BeaconState()
        object Expired : BeaconState()
        data class Error(val message: String) : BeaconState()
    }

    companion object {
        val SERVICE_UUID: ParcelUuid = ParcelUuid.fromString("0000A5E1-0000-1000-8000-00805F9B34FB")
        const val DEFAULT_UNLOCK_DURATION_SEC = 120
        const val DEFAULT_REPAIR_DURATION_SEC = 180

        fun hasAdvertisePermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        fun hasConnectPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        fun getBluetoothAdapter(context: Context): BluetoothAdapter? {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            return bm?.adapter
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<BeaconState>(BeaconState.Idle)
    val state: StateFlow<BeaconState> = _state.asStateFlow()

    private var activeAdvertiser: BluetoothLeAdvertiser? = null
    private var activeCallback: AdvertiseCallback? = null
    private var loopJob: Job? = null
    private var activeStep: Long = -1L

    /**
     * Starts on-demand, non-connectable BLE advertising (19-byte legacy packet) with automatic
     * 30-second step rollover refresh and automatic timeout stop.
     */
    fun start(raw20ByteSecret: ByteArray, durationSeconds: Int = DEFAULT_UNLOCK_DURATION_SEC) {
        stop(resetToIdle = false)

        if (raw20ByteSecret.size != 20) {
            _state.value = BeaconState.Error("INVALID KEY LENGTH")
            return
        }

        if (!hasAdvertisePermission(context)) {
            _state.value = BeaconState.PermissionMissing
            return
        }

        val adapter = getBluetoothAdapter(context)
        if (adapter == null) {
            _state.value = BeaconState.Unsupported
            return
        }

        if (!adapter.isEnabled) {
            _state.value = BeaconState.BluetoothOff
            return
        }

        val advertiser = adapter.bluetoothLeAdvertiser
        if (advertiser == null) {
            _state.value = BeaconState.Unsupported
            return
        }

        activeAdvertiser = advertiser
        val initialStep = TotpVerifier.currentTimeStep()
        if (!pushAdvertisementForStep(advertiser, raw20ByteSecret, initialStep)) {
            return
        }

        activeStep = initialStep
        var remaining = durationSeconds.coerceAtLeast(10)
        _state.value = BeaconState.Broadcasting(remainingSeconds = remaining, currentStep = initialStep)

        loopJob = scope.launch {
            while (isActive && remaining > 0) {
                delay(1000L)
                remaining--

                val currentAdapter = getBluetoothAdapter(context)
                if (currentAdapter == null || !currentAdapter.isEnabled) {
                    stopInternalOnly()
                    _state.value = BeaconState.BluetoothOff
                    return@launch
                }

                if (remaining <= 0) {
                    stopInternalOnly()
                    _state.value = BeaconState.Expired
                    return@launch
                }

                val nowStep = TotpVerifier.currentTimeStep()
                if (nowStep != activeStep) {
                    stopInternalOnly()
                    val freshAdv = currentAdapter.bluetoothLeAdvertiser
                    if (freshAdv == null) {
                        _state.value = BeaconState.Unsupported
                        return@launch
                    }
                    activeAdvertiser = freshAdv
                    if (!pushAdvertisementForStep(freshAdv, raw20ByteSecret, nowStep)) {
                        return@launch
                    }
                    activeStep = nowStep
                }

                if (_state.value !is BeaconState.Error) {
                    _state.value = BeaconState.Broadcasting(remainingSeconds = remaining, currentStep = activeStep)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun pushAdvertisementForStep(
        advertiser: BluetoothLeAdvertiser,
        raw20ByteSecret: ByteArray,
        stepForPayload: Long
    ): Boolean {
        if (!hasAdvertisePermission(context)) {
            _state.value = BeaconState.PermissionMissing
            return false
        }

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(0)
            .build()

        // Use exact epoch for stepForPayload to guarantee zero mismatch at rollover boundary
        val payload = TotpVerifier.buildWakeLockBlePayload(
            raw20ByteSecret = raw20ByteSecret,
            epochMillis = stepForPayload * 30_000L
        )

        // Strictly <= 31 bytes legacy packet (19 bytes total: flags + 16-bit Service Data + 12B payload)
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceData(SERVICE_UUID, payload)
            .build()

        val callback = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) {
                val reason = when (errorCode) {
                    ADVERTISE_FAILED_DATA_TOO_LARGE -> "PACKET TOO LARGE"
                    ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "TOO MANY BLE ADVERTISERS"
                    ADVERTISE_FAILED_ALREADY_STARTED -> "BLE ALREADY ACTIVE"
                    ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "BLE UNSUPPORTED"
                    else -> "BLE START FAILED ($errorCode)"
                }
                _state.value = if (errorCode == ADVERTISE_FAILED_FEATURE_UNSUPPORTED) {
                    BeaconState.Unsupported
                } else {
                    BeaconState.Error(reason)
                }
            }
        }

        return try {
            activeCallback = callback
            advertiser.startAdvertising(settings, data, callback)
            true
        } catch (se: SecurityException) {
            _state.value = BeaconState.PermissionMissing
            false
        } catch (e: Exception) {
            e.printStackTrace()
            _state.value = BeaconState.Error("BLE INIT ERROR")
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopInternalOnly() {
        val cb = activeCallback
        val adv = activeAdvertiser
        activeCallback = null
        if (cb != null && adv != null) {
            try {
                if (hasAdvertisePermission(context)) {
                    adv.stopAdvertising(cb)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun stop(resetToIdle: Boolean = true) {
        loopJob?.cancel()
        loopJob = null
        activeStep = -1L
        stopInternalOnly()
        activeAdvertiser = null
        if (resetToIdle) {
            _state.value = BeaconState.Idle
        }
    }
}
