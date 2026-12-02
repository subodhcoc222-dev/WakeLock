package com.anekar.wakelock.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.anekar.wakelock.data.database.WakelockDatabase
import com.anekar.wakelock.service.PunishmentGauntletService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val receivedAction = intent?.action ?: return

        val isTrueRebootAction = receivedAction == Intent.ACTION_BOOT_COMPLETED ||
                receivedAction == "android.intent.action.QUICKBOOT_POWERON" ||
                receivedAction == "com.htc.intent.action.QUICKBOOT_POWERON" ||
                receivedAction == Intent.ACTION_REBOOT

        val isRescheduleOnlyAction = receivedAction == Intent.ACTION_MY_PACKAGE_REPLACED ||
                receivedAction == Intent.ACTION_TIME_CHANGED ||
                receivedAction == Intent.ACTION_TIMEZONE_CHANGED ||
                receivedAction == "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"

        if (!isTrueRebootAction && !isRescheduleOnlyAction) return

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "WAKELOCK::BootReceiverWakeLock"
        ).apply {
            setReferenceCounted(false)
            acquire(30 * 1000L)
        }

        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = WakelockDatabase.getDatabase(context)
                val allAlarms = db.alarmDao().getAllAlarms()

                // 365-DAY PERSISTENCE: ALWAYS re-schedule all enabled protocols on boot, app update, or clock sync
                allAlarms.filter { it.isEnabled }.forEach { alarm ->
                    AlarmScheduler.scheduleAlarm(context, alarm)
                }

                // Only trigger anti-tamper punishment on actual device reboot/power-off
                if (!isTrueRebootAction) {
                    return@launch
                }

                val prefs = context.getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)
                val isAlarmActive = prefs.getBoolean("is_alarm_active", false)
                val isSurveillanceActive = prefs.getBoolean("is_surveillance_active", false)
                val isGymActive = prefs.getBoolean("is_gym_active", false)
                val isPunishmentActive = prefs.getBoolean("is_punishment_active", false)
                val activeAlarmId = prefs.getLong("active_alarm_id", -1L)
                val gymAlarmId = prefs.getLong("gym_alarm_id", -1L)

                val dbSurveillance = db.alarmDao().getActiveSurveillanceAlarm()
                val dbPunishment = db.alarmDao().getActivePunishmentAlarm()

                val isTamperDetected = isAlarmActive || isSurveillanceActive || isGymActive ||
                        isPunishmentActive || dbSurveillance != null || dbPunishment != null

                if (isTamperDetected) {
                    val targetId = when {
                        isGymActive && gymAlarmId != -1L -> gymAlarmId
                        activeAlarmId != -1L -> activeAlarmId
                        dbSurveillance != null -> dbSurveillance.id
                        dbPunishment != null -> dbPunishment.id
                        else -> allAlarms.firstOrNull()?.id ?: -1L
                    }

                    if (isGymActive) {
                        prefs.edit()
                            .putBoolean("is_gym_active", false)
                            .putBoolean("is_gym_alarm_ringing", false)
                            .putBoolean("is_currently_inside_gym", false)
                            .putBoolean("is_punishment_active", true)
                            .putLong("active_alarm_id", targetId)
                            .commit()
                    }

                    val punishmentIntent = Intent(context, PunishmentGauntletService::class.java).apply {
                        setAction(PunishmentGauntletService.ACTION_START_PUNISHMENT)
                        putExtra(PunishmentGauntletService.EXTRA_ALARM_ID, targetId)
                    }
                    ContextCompat.startForegroundService(context, punishmentIntent)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                if (wakeLock.isHeld) {
                    wakeLock.release()
                }
                pendingResult.finish()
            }
        }
    }
}
