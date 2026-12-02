package com.anekar.wakelock.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.anekar.wakelock.data.model.AlarmEntity
import com.anekar.wakelock.ui.MainActivity
import java.util.Calendar

object AlarmScheduler {

    fun scheduleAlarm(
        context: Context,
        alarm: AlarmEntity,
        minDelayMillis: Long = 1_000L
    ) {
        if (!alarm.isEnabled) {
            cancelAlarm(context, alarm.id)
            return
        }

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        // Android 12+ (API 31+) Exact Alarm Check
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!alarmManager.canScheduleExactAlarms()) {
                return
            }
        }

        val triggerTime = calculateNextTriggerTime(alarm, minDelayMillis)

        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra("ALARM_ID", alarm.id)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            alarm.id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Show Intent for Alarm Clock Info (Required by setAlarmClock)
        val showIntent = Intent(context, MainActivity::class.java)
        val showPendingIntent = PendingIntent.getActivity(
            context,
            alarm.id.toInt(),
            showIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // setAlarmClock BYPASSES Samsung Low-Battery & Doze restrictions completely
        val alarmClockInfo = AlarmManager.AlarmClockInfo(triggerTime, showPendingIntent)
        alarmManager.setAlarmClock(alarmClockInfo, pendingIntent)
    }

    fun cancelAlarm(context: Context, alarmId: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, AlarmReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            alarmId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)
    }

    private fun calculateNextTriggerTime(alarm: AlarmEntity, minDelayMillis: Long): Long {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, alarm.hour)
            set(Calendar.MINUTE, alarm.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        val earliestAllowed = System.currentTimeMillis() + minDelayMillis.coerceAtLeast(1_000L)
        val validDays = alarm.daysOfWeek.filter { it in Calendar.SUNDAY..Calendar.SATURDAY }

        if (validDays.isEmpty()) {
            // Everyday alarm
            while (calendar.timeInMillis <= earliestAllowed) {
                calendar.add(Calendar.DAY_OF_YEAR, 1)
            }
            return calendar.timeInMillis
        }

        // Repeating on specific Android Calendar.DAY_OF_WEEK (1 = Sunday, 2 = Monday ... 7 = Saturday)
        var guard = 0
        while ((calendar.timeInMillis <= earliestAllowed || !validDays.contains(calendar.get(Calendar.DAY_OF_WEEK))) && guard < 14) {
            calendar.add(Calendar.DAY_OF_YEAR, 1)
            guard++
        }

        return calendar.timeInMillis
    }
}
