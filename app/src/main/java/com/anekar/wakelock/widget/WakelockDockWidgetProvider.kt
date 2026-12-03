package com.anekar.wakelock.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.anekar.wakelock.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class WakelockDockWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == WakelockWidgetRenderer.ACTION_MANUAL_REFRESH) {
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    WakelockWidgetProvider.updateAllWidgetsSuspend(context.applicationContext)
                } catch (e: Exception) {
                    e.printStackTrace()
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val snapshot = WakelockWidgetRenderer.loadSnapshot(context.applicationContext)
                updateInstances(context.applicationContext, appWidgetManager, appWidgetIds, snapshot)
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val snapshot = WakelockWidgetRenderer.loadSnapshot(context.applicationContext)
                updateInstances(context.applicationContext, appWidgetManager, intArrayOf(appWidgetId), snapshot)
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val REQ_TAP_DOCK_4X1 = 9440
        private const val REQ_REFRESH_DOCK_4X1 = 9441

        fun updateInstances(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray,
            snapshot: WakelockWidgetRenderer.WidgetStateSnapshot
        ) {
            for (widgetId in appWidgetIds) {
                val (minW, _) = WakelockWidgetRenderer.getMinSizeDp(
                    manager = manager,
                    appWidgetId = widgetId,
                    defaultWidthDp = 240,
                    defaultHeightDp = 50
                )
                val views = buildDockViews(context, snapshot, minW)
                manager.updateAppWidget(widgetId, views)
            }
        }

        private fun buildDockViews(
            context: Context,
            s: WakelockWidgetRenderer.WidgetStateSnapshot,
            minWidthDp: Int
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_dock)

            // Adaptive 4x1 Resizing: Hide secondary middle telemetry cleanly when minW <= 185dp
            val hideSecondary = (minWidthDp <= 185)
            views.setViewVisibility(
                R.id.widget_dock_secondary,
                if (hideSecondary) View.GONE else View.VISIBLE
            )
            views.setViewVisibility(
                R.id.widget_dock_spacer,
                if (hideSecondary) View.VISIBLE else View.GONE
            )

            // 1-Tap Manual Sync
            views.setOnClickPendingIntent(
                R.id.widget_refresh_btn,
                WakelockWidgetRenderer.buildRefreshPendingIntent(
                    context,
                    WakelockDockWidgetProvider::class.java,
                    REQ_REFRESH_DOCK_4X1
                )
            )

            when {
                s.isPunishmentActive -> {
                    views.setImageViewBitmap(
                        R.id.widget_status_dot,
                        WakelockWidgetRenderer.renderStatusDot(WakelockWidgetRenderer.DotState.ALERT)
                    )
                    views.setTextViewText(R.id.widget_dock_primary, "PENALTY")
                    val cooldownRem = (s.punishmentCooldownEnd - System.currentTimeMillis()).coerceAtLeast(0L)
                    views.setTextViewText(
                        R.id.widget_dock_secondary,
                        if (cooldownRem > 0L) "PIN ${WakelockWidgetRenderer.formatDurationShortMillis(cooldownRem)}" else "GAUNTLET"
                    )

                    views.setChronometer(R.id.widget_dock_chronometer, SystemClock.elapsedRealtime(), null, false)
                    views.setViewVisibility(R.id.widget_dock_chronometer, View.GONE)
                    views.setViewVisibility(R.id.widget_dock_value, View.VISIBLE)
                    views.setTextViewText(
                        R.id.widget_dock_value,
                        "${s.punishmentCurrentRound}/${s.punishmentTotalRounds}"
                    )

                    views.setTextViewText(R.id.widget_dock_pill, "LOCK")
                    views.setInt(R.id.widget_dock_pill, "setBackgroundResource", R.drawable.widget_pill_inverted)
                    views.setTextColor(R.id.widget_dock_pill, WakelockWidgetRenderer.COLOR_JET_BLACK)

                    views.setOnClickPendingIntent(
                        R.id.widget_root,
                        WakelockWidgetRenderer.buildOpenPenaltyPendingIntent(context, s.activeAlarmId, REQ_TAP_DOCK_4X1)
                    )
                }

                s.isGymActive -> {
                    val remainingStay = s.gymRemainingStaySec
                    val dotState = when {
                        s.isGpsOff || s.isGymRinging -> WakelockWidgetRenderer.DotState.ALERT
                        s.isInsideGym -> WakelockWidgetRenderer.DotState.LIVE
                        else -> WakelockWidgetRenderer.DotState.STANDBY
                    }
                    views.setImageViewBitmap(R.id.widget_status_dot, WakelockWidgetRenderer.renderStatusDot(dotState))

                    val primaryText = when {
                        s.isGpsOff -> "GPS OFF"
                        s.isInsideGym -> "AT GYM"
                        s.isGymRinging -> "GO TO GYM"
                        else -> "GYM PAUSED"
                    }
                    views.setTextViewText(R.id.widget_dock_primary, primaryText)

                    val secondaryText = when {
                        s.isGpsOff -> "Enable Location"
                        s.isInsideGym && s.isRoofHold -> "Roof Hold"
                        s.gymLastDistanceM >= 0f -> "${WakelockWidgetRenderer.formatDistanceCompact(s.gymLastDistanceM)} • End ${WakelockWidgetRenderer.formatClockFromMillis(s.gymWindowEndTime)}"
                        else -> "End ${WakelockWidgetRenderer.formatClockFromMillis(s.gymWindowEndTime)}"
                    }
                    views.setTextViewText(R.id.widget_dock_secondary, secondaryText)

                    if (s.isInsideGym && remainingStay > 0) {
                        val baseMillis = SystemClock.elapsedRealtime() + (remainingStay * 1000L)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            views.setChronometerCountDown(R.id.widget_dock_chronometer, true)
                        }
                        views.setChronometer(R.id.widget_dock_chronometer, baseMillis, null, true)
                        views.setViewVisibility(R.id.widget_dock_chronometer, View.VISIBLE)
                        views.setViewVisibility(R.id.widget_dock_value, View.GONE)
                    } else {
                        views.setChronometer(R.id.widget_dock_chronometer, SystemClock.elapsedRealtime(), null, false)
                        views.setViewVisibility(R.id.widget_dock_chronometer, View.GONE)
                        views.setViewVisibility(R.id.widget_dock_value, View.VISIBLE)
                        views.setTextViewText(R.id.widget_dock_value, WakelockWidgetRenderer.formatTimerCompact(remainingStay))
                    }

                    val (pillText, invert) = when {
                        s.isGpsOff -> Pair("GPS", true)
                        s.isInsideGym -> Pair("LIVE", true)
                        s.isGymRinging -> Pair("RING", true)
                        else -> Pair("HUD", false)
                    }
                    views.setTextViewText(R.id.widget_dock_pill, pillText)
                    views.setInt(
                        R.id.widget_dock_pill,
                        "setBackgroundResource",
                        if (invert) R.drawable.widget_pill_inverted else R.drawable.widget_pill_neutral
                    )
                    views.setTextColor(
                        R.id.widget_dock_pill,
                        if (invert) WakelockWidgetRenderer.COLOR_JET_BLACK else WakelockWidgetRenderer.COLOR_SOFT_WHITE
                    )

                    views.setOnClickPendingIntent(
                        R.id.widget_root,
                        WakelockWidgetRenderer.buildOpenGymHudPendingIntent(context, s.gymAlarmId, REQ_TAP_DOCK_4X1)
                    )
                }

                s.isSurveillanceActive -> {
                    views.setImageViewBitmap(
                        R.id.widget_status_dot,
                        WakelockWidgetRenderer.renderStatusDot(WakelockWidgetRenderer.DotState.LIVE)
                    )
                    views.setTextViewText(R.id.widget_dock_primary, "AWAKE LOCK")
                    views.setTextViewText(R.id.widget_dock_secondary, "Desk Checks")

                    views.setChronometer(R.id.widget_dock_chronometer, SystemClock.elapsedRealtime(), null, false)
                    views.setViewVisibility(R.id.widget_dock_chronometer, View.GONE)
                    views.setViewVisibility(R.id.widget_dock_value, View.VISIBLE)
                    views.setTextViewText(R.id.widget_dock_value, "${s.currentCheck}/${s.totalChecks}")

                    views.setTextViewText(R.id.widget_dock_pill, "LOCK")
                    views.setInt(R.id.widget_dock_pill, "setBackgroundResource", R.drawable.widget_pill_inverted)
                    views.setTextColor(R.id.widget_dock_pill, WakelockWidgetRenderer.COLOR_JET_BLACK)

                    views.setOnClickPendingIntent(
                        R.id.widget_root,
                        WakelockWidgetRenderer.buildOpenDashboardPendingIntent(context, REQ_TAP_DOCK_4X1)
                    )
                }

                else -> {
                    val isArmed = s.isAllPermissionsGranted && s.enabledAlarmsCount > 0
                    val dotState = when {
                        !s.isAllPermissionsGranted -> WakelockWidgetRenderer.DotState.ALERT
                        isArmed -> WakelockWidgetRenderer.DotState.LIVE
                        else -> WakelockWidgetRenderer.DotState.STANDBY
                    }
                    views.setImageViewBitmap(R.id.widget_status_dot, WakelockWidgetRenderer.renderStatusDot(dotState))

                    views.setTextViewText(
                        R.id.widget_dock_primary,
                        when {
                            !s.isAllPermissionsGranted -> "CHECK PERMS"
                            isArmed -> "ARMED"
                            else -> "STANDBY"
                        }
                    )

                    val morningStr = WakelockWidgetRenderer.formatAlarmUltraShort(s.nextMorningAlarm)
                    val gymStr = WakelockWidgetRenderer.formatAlarmUltraShort(s.nextGymAlarm)
                    views.setTextViewText(R.id.widget_dock_secondary, "$morningStr • $gymStr")

                    views.setChronometer(R.id.widget_dock_chronometer, SystemClock.elapsedRealtime(), null, false)
                    views.setViewVisibility(R.id.widget_dock_chronometer, View.GONE)
                    views.setViewVisibility(R.id.widget_dock_value, View.VISIBLE)
                    views.setTextViewText(
                        R.id.widget_dock_value,
                        when {
                            !s.isAllPermissionsGranted -> "FIX"
                            isArmed -> "24/7"
                            else -> "IDLE"
                        }
                    )

                    val (pillText, pillBg, pillColor) = when {
                        !s.isAllPermissionsGranted -> Triple("FIX", R.drawable.widget_pill_inverted, WakelockWidgetRenderer.COLOR_JET_BLACK)
                        isArmed -> Triple("HUD", R.drawable.widget_pill_neutral, WakelockWidgetRenderer.COLOR_SOFT_WHITE)
                        else -> Triple("OFF", R.drawable.widget_pill_disabled, WakelockWidgetRenderer.COLOR_DIM_GRAY)
                    }
                    views.setTextViewText(R.id.widget_dock_pill, pillText)
                    views.setInt(R.id.widget_dock_pill, "setBackgroundResource", pillBg)
                    views.setTextColor(R.id.widget_dock_pill, pillColor)

                    views.setOnClickPendingIntent(
                        R.id.widget_root,
                        WakelockWidgetRenderer.buildOpenDashboardPendingIntent(context, REQ_TAP_DOCK_4X1)
                    )
                }
            }

            return views
        }
    }
}
