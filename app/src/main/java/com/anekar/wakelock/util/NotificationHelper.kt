package com.anekar.wakelock.util

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.anekar.wakelock.R
import com.anekar.wakelock.ui.AlarmTriggerActivity

object NotificationHelper {
    const val CHANNEL_ALARM_ID = "wakelock_alarm_channel"
    const val CHANNEL_SURVEILLANCE_ID = "wakelock_surveillance_channel"
    const val CHANNEL_PUNISHMENT_ID = "wakelock_punishment_channel"
    const val CHANNEL_GYM_TRACKING_ID = "wakelock_gym_tracking_channel"
    const val CHANNEL_GYM_ALERT_ID = "wakelock_gym_alert_channel"

    const val NOTIFICATION_ALARM_ID = 1001
    const val NOTIFICATION_SURVEILLANCE_ID = 1002
    const val NOTIFICATION_PUNISHMENT_ID = 1003
    const val NOTIFICATION_GYM_ID = 1004
    const val NOTIFICATION_GYM_COMPLETE_ID = 1005

    fun createNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val alarmChannel = NotificationChannel(
                CHANNEL_ALARM_ID,
                context.getString(R.string.channel_alarm_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_alarm_desc)
                setSound(null, null)
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            val surveillanceChannel = NotificationChannel(
                CHANNEL_SURVEILLANCE_ID,
                context.getString(R.string.channel_surveillance_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_surveillance_desc)
                setSound(null, null)
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            val punishmentChannel = NotificationChannel(
                CHANNEL_PUNISHMENT_ID,
                context.getString(R.string.channel_punishment_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_punishment_desc)
                setSound(null, null)
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            val gymTrackingChannel = NotificationChannel(
                CHANNEL_GYM_TRACKING_ID,
                "Gym Location Live Tracking",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Silent ongoing progress updates during active gym sessions"
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            val gymAlertChannel = NotificationChannel(
                CHANNEL_GYM_ALERT_ID,
                "Gym Protocol Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "High-priority alerts for gym arrival and session completion"
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            notificationManager.createNotificationChannel(alarmChannel)
            notificationManager.createNotificationChannel(surveillanceChannel)
            notificationManager.createNotificationChannel(punishmentChannel)
            notificationManager.createNotificationChannel(gymTrackingChannel)
            notificationManager.createNotificationChannel(gymAlertChannel)
        }
    }

    fun buildAlarmNotification(context: Context, alarmId: Long, label: String): Notification {
        val fullScreenIntent = Intent(context, AlarmTriggerActivity::class.java).apply {
            putExtra("ALARM_ID", alarmId)
            putExtra("IS_WAKEUP_CHECK", false)
            putExtra("IS_PUNISHMENT", false)
            putExtra("IS_GYM_MODE", false)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            context,
            alarmId.toInt(),
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, CHANNEL_ALARM_ID)
            .setSmallIcon(R.drawable.ic_lock_alarm)
            .setContentTitle("WAKELOCK // $label")
            .setContentText("ACTIVE PROTOCOL TARGET REACHED")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setContentIntent(fullScreenPendingIntent)
            .setSound(null)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()
    }
}
