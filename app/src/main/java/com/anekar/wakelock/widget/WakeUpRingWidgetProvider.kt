package com.anekar.wakelock.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.anekar.wakelock.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class WakeUpRingWidgetProvider : AppWidgetProvider() {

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
        private const val REQ_TAP_WAKE_2X2 = 9430
        private const val REQ_REFRESH_WAKE_2X2 = 9431

        fun updateInstances(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray,
            snapshot: WakelockWidgetRenderer.WidgetStateSnapshot
        ) {
            for (widgetId in appWidgetIds) {
                val (minW, minH) = WakelockWidgetRenderer.getMinSizeDp(
                    manager = manager,
                    appWidgetId = widgetId,
                    defaultWidthDp = 140,
                    defaultHeightDp = 140
                )
                val views = buildWakeUpRingViews(context, snapshot, minW, minH)
                manager.updateAppWidget(widgetId, views)
            }
        }

        private fun buildWakeUpRingViews(
            context: Context,
            s: WakelockWidgetRenderer.WidgetStateSnapshot,
            minWidthDp: Int,
            minHeightDp: Int
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_wakeup_ring)

            // Per-Instance Adaptive Compact Resizing (2x2 -> 2x1 -> 1x1)
            val isUltraTiny = (minHeightDp <= 89 || minWidthDp <= 89)
            val isCompact = (minHeightDp <= 126)

            views.setViewVisibility(
                R.id.widget_top_bar,
                if (isUltraTiny) View.GONE else View.VISIBLE
            )
            views.setViewVisibility(
                R.id.widget_action_pill,
                if (isCompact || isUltraTiny) View.GONE else View.VISIBLE
            )

            views.setOnClickPendingIntent(
                R.id.widget_refresh_btn,
                WakelockWidgetRenderer.buildRefreshPendingIntent(
                    context,
                    WakeUpRingWidgetProvider::class.java,
                    REQ_REFRESH_WAKE_2X2
                )
            )

            val valueTextSizeSp: Float
            val labelTextSizeSp = when {
                isUltraTiny -> 6.5f
                isCompact -> 7.5f
                else -> 8f
            }

            when {
                s.isPunishmentActive -> {
                    val solved = (s.punishmentCurrentRound - 1).coerceAtLeast(0)
                    val progress = (solved.toFloat() / s.punishmentTotalRounds.toFloat()).coerceIn(0f, 1f)
                    val ratioText = "${s.punishmentCurrentRound}/${s.punishmentTotalRounds}"

                    valueTextSizeSp = when {
                        isUltraTiny -> 13f
                        isCompact -> 15f
                        ratioText.length > 5 -> 16f
                        else -> 19f
                    }

                    views.setTextViewText(R.id.widget_tag, "PENALTY")
                    views.setImageViewBitmap(
                        R.id.widget_ring_image,
                        WakelockWidgetRenderer.renderChronographRing(progress.coerceAtLeast(0.04f), isDimmed = false)
                    )
                    views.setTextViewText(R.id.widget_center_value, ratioText)
                    views.setTextColor(R.id.widget_center_value, WakelockWidgetRenderer.COLOR_PURE_WHITE)
                    views.setTextViewText(R.id.widget_center_label, "ROUNDS")
                    views.setTextColor(R.id.widget_center_label, WakelockWidgetRenderer.COLOR_SILVER)

                    val cooldownRem = (s.punishmentCooldownEnd - System.currentTimeMillis()).coerceAtLeast(0L)
                    views.setTextViewText(
                        R.id.widget_action_pill,
                        if (cooldownRem > 0L) "LOCK ${WakelockWidgetRenderer.formatDurationShortMillis(cooldownRem)}" else "GAUNTLET"
                    )
                    views.setInt(R.id.widget_action_pill, "setBackgroundResource", R.drawable.widget_pill_inverted)
                    views.setTextColor(R.id.widget_action_pill, WakelockWidgetRenderer.COLOR_JET_BLACK)

                    views.setOnClickPendingIntent(
                        R.id.widget_root,
                        WakelockWidgetRenderer.buildOpenPenaltyPendingIntent(context, s.activeAlarmId, REQ_TAP_WAKE_2X2)
                    )
                }

                s.isSurveillanceActive -> {
                    val done = (s.currentCheck - 1).coerceAtLeast(0)
                    val progress = (done.toFloat() / s.totalChecks.toFloat()).coerceIn(0f, 1f)
                    val checkText = "${s.currentCheck}/${s.totalChecks}"

                    valueTextSizeSp = when {
                        isUltraTiny -> 13f
                        isCompact -> 15f
                        else -> 19f
                    }

                    views.setTextViewText(R.id.widget_tag, "AWAKE")
                    views.setImageViewBitmap(
                        R.id.widget_ring_image,
                        WakelockWidgetRenderer.renderChronographRing(progress.coerceAtLeast(0.05f), isDimmed = false)
                    )
                    views.setTextViewText(R.id.widget_center_value, checkText)
                    views.setTextColor(R.id.widget_center_value, WakelockWidgetRenderer.COLOR_PURE_WHITE)
                    views.setTextViewText(R.id.widget_center_label, "CHECKS")
                    views.setTextColor(R.id.widget_center_label, WakelockWidgetRenderer.COLOR_SILVER)

                    views.setTextViewText(R.id.widget_action_pill, "LOCKED")
                    views.setInt(R.id.widget_action_pill, "setBackgroundResource", R.drawable.widget_pill_inverted)
                    views.setTextColor(R.id.widget_action_pill, WakelockWidgetRenderer.COLOR_JET_BLACK)

                    views.setOnClickPendingIntent(
                        R.id.widget_root,
                        WakelockWidgetRenderer.buildOpenDashboardPendingIntent(context, REQ_TAP_WAKE_2X2)
                    )
                }

                else -> {
                    valueTextSizeSp = when {
                        isUltraTiny -> 13f
                        isCompact -> 15f
                        else -> 19f
                    }

                    views.setTextViewText(R.id.widget_tag, "WAKE-UP")
                    val nextMorning = s.nextMorningAlarm
                    if (nextMorning != null) {
                        val isPaused = nextMorning.pauseUntilTimestamp > System.currentTimeMillis()
                        val ringProgress = WakelockWidgetRenderer.computeTimeUntilProgress(nextMorning)
                        views.setImageViewBitmap(
                            R.id.widget_ring_image,
                            WakelockWidgetRenderer.renderChronographRing(
                                progress = ringProgress,
                                isDimmed = isPaused || !s.isAllPermissionsGranted
                            )
                        )
                        views.setTextViewText(
                            R.id.widget_center_value,
                            if (isPaused) "PAUSED" else WakelockWidgetRenderer.formatAlarmClockDigits(nextMorning)
                        )
                        views.setTextColor(R.id.widget_center_value, WakelockWidgetRenderer.COLOR_PURE_WHITE)
                        views.setTextViewText(
                            R.id.widget_center_label,
                            if (isPaused) "ON HOLD" else "${WakelockWidgetRenderer.formatAlarmAmPmTag(nextMorning)} WAKE"
                        )
                        views.setTextColor(R.id.widget_center_label, WakelockWidgetRenderer.COLOR_SILVER)

                        val (pillText, pillBg, pillColor) = when {
                            !s.isAllPermissionsGranted -> Triple("FIX PERMS", R.drawable.widget_pill_inverted, WakelockWidgetRenderer.COLOR_JET_BLACK)
                            isPaused -> Triple("PAUSED", R.drawable.widget_pill_neutral, WakelockWidgetRenderer.COLOR_SOFT_WHITE)
                            else -> Triple("ARMED • QR", R.drawable.widget_pill_primary, WakelockWidgetRenderer.COLOR_SOFT_WHITE)
                        }
                        views.setTextViewText(R.id.widget_action_pill, pillText)
                        views.setInt(R.id.widget_action_pill, "setBackgroundResource", pillBg)
                        views.setTextColor(R.id.widget_action_pill, pillColor)
                    } else {
                        views.setImageViewBitmap(
                            R.id.widget_ring_image,
                            WakelockWidgetRenderer.renderChronographRing(0f, isDimmed = true)
                        )
                        views.setTextViewText(R.id.widget_center_value, "--:--")
                        views.setTextColor(R.id.widget_center_value, WakelockWidgetRenderer.COLOR_SILVER)
                        views.setTextViewText(R.id.widget_center_label, "DISARMED")
                        views.setTextColor(R.id.widget_center_label, WakelockWidgetRenderer.COLOR_DIM_GRAY)

                        views.setTextViewText(R.id.widget_action_pill, "SET ALARM")
                        views.setInt(R.id.widget_action_pill, "setBackgroundResource", R.drawable.widget_pill_disabled)
                        views.setTextColor(R.id.widget_action_pill, WakelockWidgetRenderer.COLOR_DIM_GRAY)
                    }

                    views.setOnClickPendingIntent(
                        R.id.widget_root,
                        WakelockWidgetRenderer.buildOpenDashboardPendingIntent(context, REQ_TAP_WAKE_2X2)
                    )
                }
            }

            views.setTextViewTextSize(R.id.widget_center_value, TypedValue.COMPLEX_UNIT_SP, valueTextSizeSp)
            views.setTextViewTextSize(R.id.widget_center_label, TypedValue.COMPLEX_UNIT_SP, labelTextSizeSp)

            return views
        }
    }
}
