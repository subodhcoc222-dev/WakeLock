package com.anekar.wakelock.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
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
import kotlin.math.roundToInt

class WakelockWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == WakelockWidgetRenderer.ACTION_MANUAL_REFRESH) {
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    updateAllWidgetsSuspend(context.applicationContext)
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
        private const val REQ_TAP_4X2 = 9410
        private const val REQ_REFRESH_4X2 = 9411

        /**
         * Global sync entry point called by GymLocationService, AlarmTriggerActivity, and MainActivity.
         * Updates all 4 Monochrome Smoked-Glass widgets in a single DB read.
         */
        fun requestUpdate(context: Context) {
            val appCtx = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    updateAllWidgetsSuspend(appCtx)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        suspend fun updateAllWidgetsSuspend(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val commandIds = manager.getAppWidgetIds(ComponentName(context, WakelockWidgetProvider::class.java))
            val gymRingIds = manager.getAppWidgetIds(ComponentName(context, GymRingWidgetProvider::class.java))
            val wakeRingIds = manager.getAppWidgetIds(ComponentName(context, WakeUpRingWidgetProvider::class.java))
            val dockIds = manager.getAppWidgetIds(ComponentName(context, WakelockDockWidgetProvider::class.java))

            if (commandIds.isEmpty() && gymRingIds.isEmpty() && wakeRingIds.isEmpty() && dockIds.isEmpty()) {
                return
            }

            val snapshot = WakelockWidgetRenderer.loadSnapshot(context)

            if (commandIds.isNotEmpty()) {
                updateInstances(context, manager, commandIds, snapshot)
            }
            if (gymRingIds.isNotEmpty()) {
                GymRingWidgetProvider.updateInstances(context, manager, gymRingIds, snapshot)
            }
            if (wakeRingIds.isNotEmpty()) {
                WakeUpRingWidgetProvider.updateInstances(context, manager, wakeRingIds, snapshot)
            }
            if (dockIds.isNotEmpty()) {
                WakelockDockWidgetProvider.updateInstances(context, manager, dockIds, snapshot)
            }
        }

        fun updateInstances(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray,
            snapshot: WakelockWidgetRenderer.WidgetStateSnapshot
        ) {
            for (widgetId in appWidgetIds) {
                val (_, minH) = WakelockWidgetRenderer.getMinSizeDp(
                    manager = manager,
                    appWidgetId = widgetId,
                    defaultWidthDp = 250,
                    defaultHeightDp = 120
                )
                val views = buildCommandCardViews(context, snapshot, minH)
                manager.updateAppWidget(widgetId, views)
            }
        }

        private fun buildCommandCardViews(
            context: Context,
            s: WakelockWidgetRenderer.WidgetStateSnapshot,
            minHeightDp: Int
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_wakelock)

            // Adaptive 4x2 Resizing: Hide bottom footer row cleanly when minH <= 104dp
            views.setViewVisibility(
                R.id.widget_footer_row,
                if (minHeightDp <= 104) View.GONE else View.VISIBLE
            )

            // 1-Tap Refresh Button
            views.setOnClickPendingIntent(
                R.id.widget_refresh_btn,
                WakelockWidgetRenderer.buildRefreshPendingIntent(
                    context,
                    WakelockWidgetProvider::class.java,
                    REQ_REFRESH_4X2
                )
            )

            when {
                s.isPunishmentActive -> bindPenalty(context, views, s)
                s.isGymActive -> bindGymActive(context, views, s)
                s.isSurveillanceActive -> bindSurveillance(context, views, s)
                else -> bindStandby(context, views, s)
            }

            return views
        }

        private fun bindGymActive(
            context: Context,
            views: RemoteViews,
            s: WakelockWidgetRenderer.WidgetStateSnapshot
        ) {
            val pct = (s.gymStayProgress * 100f).roundToInt().coerceIn(0, 100)
            val remainingStay = s.gymRemainingStaySec

            views.setViewVisibility(R.id.widget_active_container, View.VISIBLE)
            views.setViewVisibility(R.id.widget_standby_container, View.GONE)

            val dotState = when {
                s.isGpsOff || s.isGymRinging -> WakelockWidgetRenderer.DotState.ALERT
                s.isInsideGym -> WakelockWidgetRenderer.DotState.LIVE
                else -> WakelockWidgetRenderer.DotState.STANDBY
            }
            views.setImageViewBitmap(R.id.widget_status_dot, WakelockWidgetRenderer.renderStatusDot(dotState))

            val tagText = when {
                s.isGpsOff -> "GPS OFF"
                s.isInsideGym -> "INSIDE GYM"
                s.isGymRinging && s.gymAccumulatedSec == 0 -> "GO TO GYM"
                s.isGymRinging -> "ALARM ON"
                else -> "PAUSED"
            }
            views.setTextViewText(R.id.widget_tag, tagText)

            val topMeta = when {
                s.isInsideGym && s.isRoofHold -> "ROOF HOLD"
                s.gymLastDistanceM >= 0f -> WakelockWidgetRenderer.formatDistanceCompact(s.gymLastDistanceM)
                else -> "GYM GPS"
            }
            views.setTextViewText(R.id.widget_top_meta, topMeta)
            views.setTextColor(
                R.id.widget_top_meta,
                if (s.isInsideGym) WakelockWidgetRenderer.COLOR_PURE_WHITE else WakelockWidgetRenderer.COLOR_SILVER
            )

            // Left Chronograph Ring
            val ringProgress = if (s.isGpsOff) 0.10f else s.gymStayProgress
            views.setImageViewBitmap(
                R.id.widget_ring_image,
                WakelockWidgetRenderer.renderChronographRing(ringProgress, isDimmed = !s.isInsideGym && !s.isGymRinging)
            )
            views.setTextViewText(
                R.id.widget_ring_value,
                when {
                    s.isGpsOff -> "OFF"
                    s.isGymRinging && s.gymAccumulatedSec == 0 && s.gymLastDistanceM >= 0f ->
                        WakelockWidgetRenderer.formatDistanceCompact(s.gymLastDistanceM)
                    else -> "$pct%"
                }
            )
            views.setTextViewText(
                R.id.widget_ring_label,
                if (s.isGpsOff) "GPS" else if (s.isInsideGym) "QUOTA" else "GYM"
            )

            // Right Live Countdown Chronometer (0% CPU) vs Static Readout
            if (s.isInsideGym && remainingStay > 0) {
                val baseMillis = SystemClock.elapsedRealtime() + (remainingStay * 1000L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    views.setChronometerCountDown(R.id.widget_chronometer, true)
                }
                views.setChronometer(R.id.widget_chronometer, baseMillis, null, true)
                views.setViewVisibility(R.id.widget_chronometer, View.VISIBLE)
                views.setViewVisibility(R.id.widget_primary_value, View.GONE)
                views.setTextViewText(R.id.widget_primary_unit, "LEFT")
                views.setTextColor(R.id.widget_primary_unit, WakelockWidgetRenderer.COLOR_PURE_WHITE)
            } else {
                views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)
                views.setViewVisibility(R.id.widget_chronometer, View.GONE)
                views.setViewVisibility(R.id.widget_primary_value, View.VISIBLE)
                views.setTextViewText(R.id.widget_primary_value, WakelockWidgetRenderer.formatTimerCompact(remainingStay))
                views.setTextColor(
                    R.id.widget_primary_value,
                    if (s.isGymRinging || s.isGpsOff) WakelockWidgetRenderer.COLOR_PURE_WHITE else WakelockWidgetRenderer.COLOR_SOFT_WHITE
                )
                views.setTextViewText(R.id.widget_primary_unit, if (remainingStay == 0) "DONE" else "LEFT")
                views.setTextColor(R.id.widget_primary_unit, WakelockWidgetRenderer.COLOR_SILVER)
            }

            val subtitle = when {
                s.isGpsOff -> "Turn ON Location from top panel"
                s.isInsideGym && s.isRoofHold -> "Timer active • Roof signal hold"
                s.isInsideGym -> "Workout timer running live"
                s.isGymRinging && s.gymAccumulatedSec > 0 -> "Return to gym to silence alarm"
                s.isGymRinging -> "Reach gym zone to silence alarm"
                else -> "Outside gym • Timer paused"
            }
            views.setTextViewText(R.id.widget_subtitle, subtitle)

            // Monochrome Capsule Bar (Deadline Battery Drain)
            views.setImageViewBitmap(
                R.id.widget_capsule_bar,
                WakelockWidgetRenderer.renderCapsuleBar(
                    progress = if (s.isGpsOff) 0.12f else s.gymWindowFraction,
                    isDimmed = false
                )
            )

            // Footer Row (Inverted Pure White pill for Live / Alert state)
            val doneMin = s.gymAccumulatedSec / 60
            val targetMin = (s.gymTargetSec / 60).coerceAtLeast(1)
            views.setTextViewText(
                R.id.widget_footer_left,
                "DONE ${doneMin}m/${targetMin}m • END ${WakelockWidgetRenderer.formatClockFromMillis(s.gymWindowEndTime)}"
            )

            val pillLabel = when {
                s.isGpsOff -> "GPS OFF"
                s.isInsideGym -> "LIVE"
                s.isGymRinging -> "RINGING"
                else -> "PAUSED"
            }
            val invertPill = s.isInsideGym || s.isGymRinging || s.isGpsOff
            views.setTextViewText(R.id.widget_footer_pill, pillLabel)
            views.setInt(
                R.id.widget_footer_pill,
                "setBackgroundResource",
                if (invertPill) R.drawable.widget_pill_inverted else R.drawable.widget_bg_tag
            )
            views.setTextColor(
                R.id.widget_footer_pill,
                if (invertPill) WakelockWidgetRenderer.COLOR_JET_BLACK else WakelockWidgetRenderer.COLOR_SOFT_WHITE
            )

            views.setOnClickPendingIntent(
                R.id.widget_root,
                WakelockWidgetRenderer.buildOpenGymHudPendingIntent(context, s.gymAlarmId, REQ_TAP_4X2)
            )
        }

        private fun bindPenalty(
            context: Context,
            views: RemoteViews,
            s: WakelockWidgetRenderer.WidgetStateSnapshot
        ) {
            val solved = (s.punishmentCurrentRound - 1).coerceAtLeast(0)
            val progress = (solved.toFloat() / s.punishmentTotalRounds.toFloat()).coerceIn(0f, 1f)
            val pct = (progress * 100f).roundToInt().coerceIn(0, 100)

            views.setViewVisibility(R.id.widget_active_container, View.VISIBLE)
            views.setViewVisibility(R.id.widget_standby_container, View.GONE)
            views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)
            views.setViewVisibility(R.id.widget_chronometer, View.GONE)
            views.setViewVisibility(R.id.widget_primary_value, View.VISIBLE)

            views.setImageViewBitmap(
                R.id.widget_status_dot,
                WakelockWidgetRenderer.renderStatusDot(WakelockWidgetRenderer.DotState.ALERT)
            )
            views.setTextViewText(R.id.widget_tag, "PENALTY")
            views.setTextViewText(R.id.widget_top_meta, "GAUNTLET")
            views.setTextColor(R.id.widget_top_meta, WakelockWidgetRenderer.COLOR_PURE_WHITE)

            views.setImageViewBitmap(
                R.id.widget_ring_image,
                WakelockWidgetRenderer.renderChronographRing(progress.coerceAtLeast(0.04f), isDimmed = false)
            )
            views.setTextViewText(R.id.widget_ring_value, "$pct%")
            views.setTextViewText(R.id.widget_ring_label, "LOCK")

            views.setTextViewText(R.id.widget_primary_value, "${s.punishmentCurrentRound}/${s.punishmentTotalRounds}")
            views.setTextColor(R.id.widget_primary_value, WakelockWidgetRenderer.COLOR_PURE_WHITE)
            views.setTextViewText(R.id.widget_primary_unit, "ROUNDS")
            views.setTextColor(R.id.widget_primary_unit, WakelockWidgetRenderer.COLOR_SILVER)
            views.setTextViewText(R.id.widget_subtitle, "Complete 5-digit gauntlet to unlock")

            views.setImageViewBitmap(
                R.id.widget_capsule_bar,
                WakelockWidgetRenderer.renderCapsuleBar(progress = (1f - progress).coerceAtLeast(0.06f), isDimmed = false)
            )

            val cooldownRem = (s.punishmentCooldownEnd - System.currentTimeMillis()).coerceAtLeast(0L)
            views.setTextViewText(
                R.id.widget_footer_left,
                if (cooldownRem > 0L) "PIN LOCK ${WakelockWidgetRenderer.formatDurationShortMillis(cooldownRem)}" else "MASTER PIN UNLOCKED"
            )
            views.setTextViewText(R.id.widget_footer_pill, "LOCKED")
            views.setInt(R.id.widget_footer_pill, "setBackgroundResource", R.drawable.widget_pill_inverted)
            views.setTextColor(R.id.widget_footer_pill, WakelockWidgetRenderer.COLOR_JET_BLACK)

            views.setOnClickPendingIntent(
                R.id.widget_root,
                WakelockWidgetRenderer.buildOpenPenaltyPendingIntent(context, s.activeAlarmId, REQ_TAP_4X2)
            )
        }

        private fun bindSurveillance(
            context: Context,
            views: RemoteViews,
            s: WakelockWidgetRenderer.WidgetStateSnapshot
        ) {
            val doneChecks = (s.currentCheck - 1).coerceAtLeast(0)
            val progress = (doneChecks.toFloat() / s.totalChecks.toFloat()).coerceIn(0f, 1f)
            val pct = (progress * 100f).roundToInt().coerceIn(0, 100)

            views.setViewVisibility(R.id.widget_active_container, View.VISIBLE)
            views.setViewVisibility(R.id.widget_standby_container, View.GONE)
            views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)
            views.setViewVisibility(R.id.widget_chronometer, View.GONE)
            views.setViewVisibility(R.id.widget_primary_value, View.VISIBLE)

            views.setImageViewBitmap(
                R.id.widget_status_dot,
                WakelockWidgetRenderer.renderStatusDot(WakelockWidgetRenderer.DotState.LIVE)
            )
            views.setTextViewText(R.id.widget_tag, "AWAKE LOCK")
            views.setTextViewText(R.id.widget_top_meta, "SURVEIL")
            views.setTextColor(R.id.widget_top_meta, WakelockWidgetRenderer.COLOR_PURE_WHITE)

            views.setImageViewBitmap(
                R.id.widget_ring_image,
                WakelockWidgetRenderer.renderChronographRing(progress.coerceAtLeast(0.05f), isDimmed = false)
            )
            views.setTextViewText(R.id.widget_ring_value, "$pct%")
            views.setTextViewText(R.id.widget_ring_label, "AWAKE")

            views.setTextViewText(R.id.widget_primary_value, "${s.currentCheck}/${s.totalChecks}")
            views.setTextColor(R.id.widget_primary_value, WakelockWidgetRenderer.COLOR_PURE_WHITE)
            views.setTextViewText(R.id.widget_primary_unit, "CHECKS")
            views.setTextColor(R.id.widget_primary_unit, WakelockWidgetRenderer.COLOR_SILVER)
            views.setTextViewText(R.id.widget_subtitle, "Desk surveillance cycle in progress")

            views.setImageViewBitmap(
                R.id.widget_capsule_bar,
                WakelockWidgetRenderer.renderCapsuleBar(progress = progress.coerceAtLeast(0.05f), isDimmed = false)
            )

            val remaining = (s.totalChecks - doneChecks).coerceAtLeast(0)
            views.setTextViewText(R.id.widget_footer_left, "$remaining CHECKS REMAINING")
            views.setTextViewText(R.id.widget_footer_pill, "ACTIVE")
            views.setInt(R.id.widget_footer_pill, "setBackgroundResource", R.drawable.widget_pill_inverted)
            views.setTextColor(R.id.widget_footer_pill, WakelockWidgetRenderer.COLOR_JET_BLACK)

            views.setOnClickPendingIntent(
                R.id.widget_root,
                WakelockWidgetRenderer.buildOpenDashboardPendingIntent(context, REQ_TAP_4X2)
            )
        }

        private fun bindStandby(
            context: Context,
            views: RemoteViews,
            s: WakelockWidgetRenderer.WidgetStateSnapshot
        ) {
            views.setViewVisibility(R.id.widget_active_container, View.GONE)
            views.setViewVisibility(R.id.widget_standby_container, View.VISIBLE)
            views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)

            val isArmed = s.isAllPermissionsGranted && s.enabledAlarmsCount > 0
            val dotState = when {
                !s.isAllPermissionsGranted -> WakelockWidgetRenderer.DotState.ALERT
                isArmed -> WakelockWidgetRenderer.DotState.LIVE
                else -> WakelockWidgetRenderer.DotState.STANDBY
            }
            views.setImageViewBitmap(R.id.widget_status_dot, WakelockWidgetRenderer.renderStatusDot(dotState))

            views.setTextViewText(
                R.id.widget_tag,
                when {
                    !s.isAllPermissionsGranted -> "CHECK PERMS"
                    isArmed -> "ARMED"
                    else -> "STANDBY"
                }
            )
            views.setTextViewText(R.id.widget_top_meta, "WAKELOCK")
            views.setTextColor(R.id.widget_top_meta, WakelockWidgetRenderer.COLOR_SILVER)

            val ringProgress = when {
                !s.isAllPermissionsGranted -> 0.25f
                isArmed -> 1.0f
                else -> 0.20f
            }
            views.setImageViewBitmap(
                R.id.widget_ring_image,
                WakelockWidgetRenderer.renderChronographRing(ringProgress, isDimmed = !isArmed)
            )
            views.setTextViewText(
                R.id.widget_ring_value,
                when {
                    !s.isAllPermissionsGranted -> "FIX"
                    isArmed -> "24/7"
                    else -> "IDLE"
                }
            )
            views.setTextViewText(
                R.id.widget_ring_label,
                if (isArmed) "ARMED" else "OFF"
            )

            views.setTextViewText(R.id.widget_morning_time, WakelockWidgetRenderer.formatAlarmTimeFull(s.nextMorningAlarm))
            views.setTextColor(
                R.id.widget_morning_time,
                if (s.nextMorningAlarm != null) WakelockWidgetRenderer.COLOR_PURE_WHITE else WakelockWidgetRenderer.COLOR_DIM_GRAY
            )

            views.setTextViewText(R.id.widget_gym_time, WakelockWidgetRenderer.formatAlarmTimeFull(s.nextGymAlarm))
            views.setTextColor(
                R.id.widget_gym_time,
                if (s.nextGymAlarm != null) WakelockWidgetRenderer.COLOR_PURE_WHITE else WakelockWidgetRenderer.COLOR_DIM_GRAY
            )

            views.setTextViewText(
                R.id.widget_footer_left,
                if (!s.isAllPermissionsGranted) "PERMISSIONS REQUIRE ATTENTION" else "PROTOCOLS ARMED: ${s.enabledAlarmsCount}"
            )

            val invertFooter = !s.isAllPermissionsGranted
            views.setTextViewText(
                R.id.widget_footer_pill,
                when {
                    !s.isAllPermissionsGranted -> "FIX PERMS"
                    isArmed -> "READY"
                    else -> "IDLE"
                }
            )
            views.setInt(
                R.id.widget_footer_pill,
                "setBackgroundResource",
                if (invertFooter) R.drawable.widget_pill_inverted else R.drawable.widget_bg_tag
            )
            views.setTextColor(
                R.id.widget_footer_pill,
                if (invertFooter) WakelockWidgetRenderer.COLOR_JET_BLACK else WakelockWidgetRenderer.COLOR_SOFT_WHITE
            )

            views.setOnClickPendingIntent(
                R.id.widget_root,
                WakelockWidgetRenderer.buildOpenDashboardPendingIntent(context, REQ_TAP_4X2)
            )
        }
    }
}
