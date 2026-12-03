package com.anekar.wakelock.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.anekar.wakelock.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class GymRingWidgetProvider : AppWidgetProvider() {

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
        private const val REQ_TAP_GYM_2X2 = 9420
        private const val REQ_REFRESH_GYM_2X2 = 9421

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
                val views = buildGymRingViews(context, snapshot, minW, minH)
                manager.updateAppWidget(widgetId, views)
            }
        }

        private fun buildGymRingViews(
            context: Context,
            s: WakelockWidgetRenderer.WidgetStateSnapshot,
            minWidthDp: Int,
            minHeightDp: Int
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_gym_ring)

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

            // 1-Tap Manual Sync
            views.setOnClickPendingIntent(
                R.id.widget_refresh_btn,
                WakelockWidgetRenderer.buildRefreshPendingIntent(
                    context,
                    GymRingWidgetProvider::class.java,
                    REQ_REFRESH_GYM_2X2
                )
            )

            val valueTextSizeSp: Float
            val labelTextSizeSp: Float

            if (s.isGymActive) {
                val remainingStay = s.gymRemainingStaySec
                val pct = (s.gymStayProgress * 100f).roundToInt().coerceIn(0, 100)
                val formattedRemaining = WakelockWidgetRenderer.formatTimerCompact(remainingStay)
                val isLongTimer = remainingStay >= 3600

                valueTextSizeSp = when {
                    isUltraTiny -> 13f
                    isCompact -> 15f
                    isLongTimer -> 16.5f
                    else -> 19f
                }
                labelTextSizeSp = when {
                    isUltraTiny -> 6.5f
                    isCompact -> 7.5f
                    else -> 8f
                }

                val tagText = when {
                    s.isGpsOff -> "GPS OFF"
                    s.isInsideGym && s.isRoofHold -> "ROOF HOLD"
                    s.isInsideGym -> "INSIDE GYM"
                    s.isGymRinging && s.gymAccumulatedSec == 0 -> "GO TO GYM"
                    s.isGymRinging -> "ALARM ON"
                    else -> "PAUSED"
                }
                views.setTextViewText(R.id.widget_tag, tagText)

                // Chronograph Ring (Active Glow vs Dimmed)
                val ringProgress = when {
                    s.isGpsOff -> 0.10f
                    s.isGymRinging && s.gymAccumulatedSec == 0 -> s.gymWindowFraction
                    else -> s.gymStayProgress.coerceAtLeast(0.03f)
                }
                val isRingDimmed = !s.isInsideGym && !s.isGymRinging && !s.isGpsOff
                views.setImageViewBitmap(
                    R.id.widget_ring_image,
                    WakelockWidgetRenderer.renderChronographRing(ringProgress, isDimmed = isRingDimmed)
                )

                // Live 0% CPU Countdown Chronometer inside Gym, Static Readout when Paused/Ringing
                if (s.isInsideGym && remainingStay > 0) {
                    val baseMillis = SystemClock.elapsedRealtime() + (remainingStay * 1000L)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        views.setChronometerCountDown(R.id.widget_chronometer, true)
                    }
                    views.setChronometer(R.id.widget_chronometer, baseMillis, null, true)
                    views.setViewVisibility(R.id.widget_chronometer, View.VISIBLE)
                    views.setViewVisibility(R.id.widget_center_value, View.GONE)
                    views.setTextViewText(R.id.widget_center_label, "GYM LEFT")
                    views.setTextColor(R.id.widget_center_label, WakelockWidgetRenderer.COLOR_SILVER)
                } else {
                    views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)
                    views.setViewVisibility(R.id.widget_chronometer, View.GONE)
                    views.setViewVisibility(R.id.widget_center_value, View.VISIBLE)
                    views.setTextViewText(R.id.widget_center_value, formattedRemaining)
                    views.setTextColor(
                        R.id.widget_center_value,
                        if (s.isGymRinging || s.isGpsOff) WakelockWidgetRenderer.COLOR_PURE_WHITE else WakelockWidgetRenderer.COLOR_SOFT_WHITE
                    )
                    val subLabel = when {
                        s.isGpsOff -> "GPS OFF"
                        s.gymLastDistanceM >= 0f -> "${WakelockWidgetRenderer.formatDistanceCompact(s.gymLastDistanceM)} AWAY"
                        s.isGymRinging -> "RINGING"
                        else -> "PAUSED"
                    }
                    views.setTextViewText(R.id.widget_center_label, subLabel)
                    views.setTextColor(R.id.widget_center_label, WakelockWidgetRenderer.COLOR_SILVER)
                }

                // Bottom Action Pill (Inverted Pure White for Active / Alert)
                val (pillText, pillBg, pillColor) = when {
                    s.isGpsOff -> Triple("ENABLE GPS", R.drawable.widget_pill_inverted, WakelockWidgetRenderer.COLOR_JET_BLACK)
                    s.isInsideGym -> Triple("LIVE • $pct%", R.drawable.widget_pill_inverted, WakelockWidgetRenderer.COLOR_JET_BLACK)
                    s.isGymRinging -> Triple("OPEN GYM HUD", R.drawable.widget_pill_inverted, WakelockWidgetRenderer.COLOR_JET_BLACK)
                    else -> Triple("PAUSED • $pct%", R.drawable.widget_pill_primary, WakelockWidgetRenderer.COLOR_SOFT_WHITE)
                }
                views.setTextViewText(R.id.widget_action_pill, pillText)
                views.setInt(R.id.widget_action_pill, "setBackgroundResource", pillBg)
                views.setTextColor(R.id.widget_action_pill, pillColor)

                views.setOnClickPendingIntent(
                    R.id.widget_root,
                    WakelockWidgetRenderer.buildOpenGymHudPendingIntent(context, s.gymAlarmId, REQ_TAP_GYM_2X2)
                )
            } else {
                // Standby Mode: Show Next Scheduled Gym Protocol
                valueTextSizeSp = when {
                    isUltraTiny -> 13f
                    isCompact -> 15f
                    else -> 19f
                }
                labelTextSizeSp = when {
                    isUltraTiny -> 6.5f
                    isCompact -> 7.5f
                    else -> 8f
                }

                views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)
                views.setViewVisibility(R.id.widget_chronometer, View.GONE)
                views.setViewVisibility(R.id.widget_center_value, View.VISIBLE)
                views.setTextViewText(R.id.widget_tag, "GYM GPS")

                val nextGym = s.nextGymAlarm
                if (nextGym != null) {
                    val isPaused = nextGym.pauseUntilTimestamp > System.currentTimeMillis()
                    val ringProgress = WakelockWidgetRenderer.computeTimeUntilProgress(nextGym)
                    views.setImageViewBitmap(
                        R.id.widget_ring_image,
                        WakelockWidgetRenderer.renderChronographRing(
                            progress = ringProgress,
                            isDimmed = isPaused || !s.isAllPermissionsGranted
                        )
                    )
                    views.setTextViewText(
                        R.id.widget_center_value,
                        if (isPaused) "PAUSED" else WakelockWidgetRenderer.formatAlarmClockDigits(nextGym)
                    )
                    views.setTextColor(R.id.widget_center_value, WakelockWidgetRenderer.COLOR_PURE_WHITE)
                    views.setTextViewText(
                        R.id.widget_center_label,
                        if (isPaused) "GYM HOLD" else "${WakelockWidgetRenderer.formatAlarmAmPmTag(nextGym)} GYM"
                    )
                    views.setTextColor(R.id.widget_center_label, WakelockWidgetRenderer.COLOR_SILVER)

                    val (pillText, pillBg, pillColor) = when {
                        !s.isAllPermissionsGranted -> Triple("FIX PERMS", R.drawable.widget_pill_inverted, WakelockWidgetRenderer.COLOR_JET_BLACK)
                        isPaused -> Triple("PAUSED", R.drawable.widget_pill_neutral, WakelockWidgetRenderer.COLOR_SOFT_WHITE)
                        else -> Triple("ARMED • GPS", R.drawable.widget_pill_primary, WakelockWidgetRenderer.COLOR_SOFT_WHITE)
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

                    views.setTextViewText(R.id.widget_action_pill, "SET GYM")
                    views.setInt(R.id.widget_action_pill, "setBackgroundResource", R.drawable.widget_pill_disabled)
                    views.setTextColor(R.id.widget_action_pill, WakelockWidgetRenderer.COLOR_DIM_GRAY)
                }

                views.setOnClickPendingIntent(
                    R.id.widget_root,
                    WakelockWidgetRenderer.buildOpenDashboardPendingIntent(context, REQ_TAP_GYM_2X2)
                )
            }

            views.setTextViewTextSize(R.id.widget_chronometer, TypedValue.COMPLEX_UNIT_SP, valueTextSizeSp)
            views.setTextViewTextSize(R.id.widget_center_value, TypedValue.COMPLEX_UNIT_SP, valueTextSizeSp)
            views.setTextViewTextSize(R.id.widget_center_label, TypedValue.COMPLEX_UNIT_SP, labelTextSizeSp)

            return views
        }
    }
}
