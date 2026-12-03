package com.anekar.wakelock.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.anekar.wakelock.R
import com.anekar.wakelock.data.database.WakelockDatabase
import com.anekar.wakelock.data.model.AlarmEntity
import com.anekar.wakelock.ui.AlarmTriggerActivity
import com.anekar.wakelock.ui.MainActivity
import com.anekar.wakelock.ui.components.checkPermissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class WakelockWidgetProvider : AppWidgetProvider() {

    private enum class RingIconType {
        SHIELD_OK,
        SHIELD_ALERT,
        DUMBBELL,
        LOCATION_PIN,
        PAUSE_BARS,
        SURVEILLANCE_EYE,
        PENALTY_LOCK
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
                pushWidgetUpdateInternal(context.applicationContext, appWidgetManager, appWidgetIds)
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        // Apple iOS / One UI Precision Palette
        private val COLOR_APPLE_GREEN = Color.parseColor("#30D158")
        private val COLOR_APPLE_GREEN_BRIGHT = Color.parseColor("#63E686")
        private val COLOR_APPLE_AMBER = Color.parseColor("#FF9F0A")
        private val COLOR_APPLE_AMBER_BRIGHT = Color.parseColor("#FFD60A")
        private val COLOR_APPLE_RED = Color.parseColor("#FF453A")
        private val COLOR_APPLE_RED_BRIGHT = Color.parseColor("#FF6961")
        private val COLOR_APPLE_BLUE = Color.parseColor("#0A84FF")
        private val COLOR_APPLE_CYAN = Color.parseColor("#64D2FF")
        private val COLOR_TEXT_PRIMARY = Color.parseColor("#FFFFFF")
        private val COLOR_TEXT_SECONDARY = Color.parseColor("#AEAEB2")
        private val COLOR_TEXT_MUTED = Color.parseColor("#8E8E93")

        private const val REQUEST_CODE_WIDGET_TAP = 9401

        /**
         * Call from any Service or Activity whenever protocol state changes.
         * Zero overhead if user has not placed the widget on the Home Screen.
         */
        fun requestUpdate(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, WakelockWidgetProvider::class.java))
            if (ids.isEmpty()) return

            CoroutineScope(Dispatchers.IO).launch {
                try {
                    pushWidgetUpdateInternal(appCtx, manager, ids)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        private suspend fun pushWidgetUpdateInternal(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray
        ) {
            val prefs = context.getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)
            val db = WakelockDatabase.getDatabase(context)
            val allAlarms = try {
                db.alarmDao().getAllAlarms()
            } catch (e: Exception) {
                emptyList()
            }

            val isPunishment = prefs.getBoolean("is_punishment_active", false)
            val isGymActive = prefs.getBoolean("is_gym_active", false)
            val isSurveillance = prefs.getBoolean("is_surveillance_active", false) ||
                    allAlarms.any { it.isSurveillanceActive }

            val views = RemoteViews(context.packageName, R.layout.widget_wakelock)

            when {
                isPunishment -> bindPenaltyMode(context, views, prefs)
                isGymActive -> bindGymActiveMode(context, views, prefs, allAlarms)
                isSurveillance -> bindSurveillanceMode(context, views, prefs)
                else -> bindStandbyMode(context, views, allAlarms)
            }

            appWidgetIds.forEach { widgetId ->
                appWidgetManager.updateAppWidget(widgetId, views)
            }
        }

        // =========================================================================
        // MODE 1: ACTIVE GYM GPS PROTOCOL (APPLE BATTERY + 0% CPU LIVE COUNTDOWN)
        // =========================================================================
        private fun bindGymActiveMode(
            context: Context,
            views: RemoteViews,
            prefs: android.content.SharedPreferences,
            allAlarms: List<AlarmEntity>
        ) {
            val gymAlarmId = prefs.getLong("gym_alarm_id", -1L)
            val isRinging = prefs.getBoolean("is_gym_alarm_ringing", false)
            val isInsideGym = prefs.getBoolean("is_currently_inside_gym", false)
            val accumulatedSec = prefs.getInt("gym_accumulated_seconds", 0).coerceAtLeast(0)
            val targetSec = prefs.getInt("gym_target_seconds", 3600).coerceAtLeast(1)
            val windowEndTime = prefs.getLong("gym_window_end_time", 0L)
            val distanceM = prefs.getFloat("gym_last_distance_m", -1f)
            val statusMsg = prefs.getString("gym_status_message", "") ?: ""

            val remainingStaySec = (targetSec - accumulatedSec).coerceAtLeast(0)
            val stayProgress = (accumulatedSec.toFloat() / targetSec.toFloat()).coerceIn(0f, 1f)
            val stayPercent = (stayProgress * 100f).roundToInt().coerceIn(0, 100)

            // Deadline Battery Drain Calculation (100% -> 0% as deadline approaches)
            val matchedAlarm = allAlarms.firstOrNull { it.id == gymAlarmId }
            val totalWindowSec = (matchedAlarm?.gymWindowDurationSeconds ?: (targetSec * 3)).coerceAtLeast(targetSec + 60)
            val remainingWindowMillis = if (windowEndTime > 0L) {
                (windowEndTime - System.currentTimeMillis()).coerceAtLeast(0L)
            } else {
                totalWindowSec * 1000L
            }
            val deadlineBatteryFraction = (remainingWindowMillis.toFloat() / (totalWindowSec * 1000f)).coerceIn(0f, 1f)

            val isGpsOff = statusMsg.contains("GPS OFF", ignoreCase = true)

            val (statusLabel, accentColor, accentBright, ringIcon, ringCenterText) = when {
                isGpsOff -> QuadPlus(
                    "GPS OFF",
                    COLOR_APPLE_RED,
                    COLOR_APPLE_RED_BRIGHT,
                    RingIconType.SHIELD_ALERT,
                    "OFF"
                )
                isInsideGym -> QuadPlus(
                    "INSIDE GYM",
                    COLOR_APPLE_GREEN,
                    COLOR_APPLE_GREEN_BRIGHT,
                    RingIconType.DUMBBELL,
                    "$stayPercent%"
                )
                isRinging && accumulatedSec == 0 -> QuadPlus(
                    "GO TO GYM",
                    COLOR_APPLE_RED,
                    COLOR_APPLE_RED_BRIGHT,
                    RingIconType.LOCATION_PIN,
                    if (distanceM >= 0f) formatDistanceCompact(distanceM) else "GO"
                )
                isRinging -> QuadPlus(
                    "ALARM RINGING",
                    COLOR_APPLE_RED,
                    COLOR_APPLE_RED_BRIGHT,
                    RingIconType.PAUSE_BARS,
                    "$stayPercent%"
                )
                else -> QuadPlus(
                    "PAUSED",
                    COLOR_APPLE_AMBER,
                    COLOR_APPLE_AMBER_BRIGHT,
                    RingIconType.PAUSE_BARS,
                    "$stayPercent%"
                )
            }

            // Show Active Container, Hide Standby Tiles
            views.setViewVisibility(R.id.widget_active_container, View.VISIBLE)
            views.setViewVisibility(R.id.widget_standby_container, View.GONE)

            // Top Status Pill & Distance Tag
            views.setTextColor(R.id.widget_status_dot, accentColor)
            views.setTextViewText(R.id.widget_status_label, statusLabel)
            views.setTextViewText(
                R.id.widget_top_meta,
                when {
                    isInsideGym && statusMsg.contains("ROOF HOLD", ignoreCase = true) -> "ROOF HOLD"
                    distanceM >= 0f -> formatDistanceCompact(distanceM)
                    else -> "GYM GPS"
                }
            )
            views.setTextColor(R.id.widget_top_meta, if (isInsideGym) COLOR_APPLE_GREEN else COLOR_TEXT_MUTED)

            // Live 0% CPU Chronometer Countdown when Inside Gym, Static Precision Readout when Paused/Ringing
            if (isInsideGym && remainingStaySec > 0) {
                val baseMillis = SystemClock.elapsedRealtime() + (remainingStaySec * 1000L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    views.setChronometerCountDown(R.id.widget_chronometer, true)
                }
                views.setChronometer(R.id.widget_chronometer, baseMillis, null, true)
                views.setTextColor(R.id.widget_chronometer, COLOR_TEXT_PRIMARY)
                views.setViewVisibility(R.id.widget_chronometer, View.VISIBLE)
                views.setViewVisibility(R.id.widget_primary_value, View.GONE)
                views.setTextViewText(R.id.widget_primary_unit, "LEFT")
                views.setTextColor(R.id.widget_primary_unit, COLOR_APPLE_GREEN)
            } else {
                views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)
                views.setViewVisibility(R.id.widget_chronometer, View.GONE)
                views.setViewVisibility(R.id.widget_primary_value, View.VISIBLE)
                views.setTextViewText(R.id.widget_primary_value, formatTimerCompact(remainingStaySec))
                views.setTextColor(
                    R.id.widget_primary_value,
                    if (isRinging || isGpsOff) COLOR_APPLE_RED_BRIGHT else COLOR_APPLE_AMBER
                )
                views.setTextViewText(
                    R.id.widget_primary_unit,
                    if (remainingStaySec == 0) "DONE" else "LEFT"
                )
                views.setTextColor(R.id.widget_primary_unit, COLOR_TEXT_MUTED)
            }

            // Clean Apple Subtitle
            val subtitleText = when {
                isGpsOff -> "Turn ON Location from top panel!"
                isInsideGym && statusMsg.contains("ROOF HOLD", ignoreCase = true) -> "Workout active • Roof signal hold"
                isInsideGym -> "Workout timer running live"
                isRinging && accumulatedSec > 0 -> "Return to gym to silence alarm"
                isRinging -> "Reach gym zone to silence alarm"
                else -> "Outside gym • Timer paused"
            }
            views.setTextViewText(R.id.widget_subtitle, subtitleText)
            views.setTextColor(R.id.widget_subtitle, if (isGpsOff || isRinging) COLOR_APPLE_RED_BRIGHT else COLOR_TEXT_SECONDARY)

            // Footer Left & Right
            val doneMin = accumulatedSec / 60
            val targetMin = (targetSec / 60).coerceAtLeast(1)
            views.setTextViewText(R.id.widget_footer_left, "Done ${doneMin}m / ${targetMin}m")
            views.setTextColor(R.id.widget_footer_left, COLOR_TEXT_MUTED)

            val deadlineLabel = if (windowEndTime > 0L) {
                "Ends ${SimpleDateFormat("hh:mm a", Locale.US).format(Date(windowEndTime))}"
            } else {
                "ACTIVE"
            }
            views.setTextViewText(R.id.widget_footer_right, deadlineLabel)
            views.setTextColor(R.id.widget_footer_right, resolveBatteryColor(deadlineBatteryFraction).first)

            // Left Circular Ring (Shows Workout Completion or Urgency)
            val ringProgress = when {
                isGpsOff -> 0.12f
                isRinging && accumulatedSec == 0 -> deadlineBatteryFraction.coerceAtLeast(0.08f)
                else -> stayProgress.coerceAtLeast(0.04f)
            }
            val ringBitmap = drawAppleRingBitmap(
                progress = ringProgress,
                startColor = accentColor,
                endColor = accentBright,
                iconType = ringIcon,
                centerLabel = ringCenterText
            )
            views.setImageViewBitmap(R.id.widget_ring_image, ringBitmap)

            // Bottom Apple Battery-Drain Bar (Shifts Green -> Amber -> Red as deadline shrinks)
            val barBitmap = drawAppleBatteryBarBitmap(
                fraction = if (isGpsOff) 0.10f else deadlineBatteryFraction,
                forceDangerRed = isGpsOff
            )
            views.setImageViewBitmap(R.id.widget_battery_bar, barBitmap)

            // Tap opens Gym Live HUD directly
            val tapIntent = Intent(context, AlarmTriggerActivity::class.java).apply {
                putExtra("ALARM_ID", gymAlarmId)
                putExtra("IS_GYM_MODE", true)
                putExtra("IS_WAKEUP_CHECK", false)
                putExtra("IS_PUNISHMENT", false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            views.setOnClickPendingIntent(R.id.widget_root, buildTapPendingIntent(context, tapIntent))
        }

        // =========================================================================
        // MODE 2: BRUTAL PENALTY GAUNTLET (HIGH-URGENCY CRIMSON CARD)
        // =========================================================================
        private fun bindPenaltyMode(
            context: Context,
            views: RemoteViews,
            prefs: android.content.SharedPreferences
        ) {
            val activeAlarmId = prefs.getLong("active_alarm_id", -1L)
            val currentRound = prefs.getInt("punishment_current_round", 1).coerceAtLeast(1)
            val totalRounds = prefs.getInt("punishment_total_rounds", 100).coerceAtLeast(1)
            val cooldownEnd = prefs.getLong("punishment_cooldown_end_time", 0L)

            val solved = (currentRound - 1).coerceAtLeast(0)
            val progress = (solved.toFloat() / totalRounds.toFloat()).coerceIn(0f, 1f)
            val remainingRatio = (1f - progress).coerceIn(0f, 1f)
            val pct = (progress * 100f).roundToInt().coerceIn(0, 100)

            views.setViewVisibility(R.id.widget_active_container, View.VISIBLE)
            views.setViewVisibility(R.id.widget_standby_container, View.GONE)
            views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)
            views.setViewVisibility(R.id.widget_chronometer, View.GONE)
            views.setViewVisibility(R.id.widget_primary_value, View.VISIBLE)

            views.setTextColor(R.id.widget_status_dot, COLOR_APPLE_RED)
            views.setTextViewText(R.id.widget_status_label, "PENALTY LOCK")
            views.setTextViewText(R.id.widget_top_meta, "GAUNTLET")
            views.setTextColor(R.id.widget_top_meta, COLOR_APPLE_RED_BRIGHT)

            views.setTextViewText(R.id.widget_primary_value, "$currentRound/$totalRounds")
            views.setTextColor(R.id.widget_primary_value, COLOR_APPLE_RED_BRIGHT)
            views.setTextViewText(R.id.widget_primary_unit, "ROUNDS")
            views.setTextColor(R.id.widget_primary_unit, COLOR_TEXT_MUTED)

            views.setTextViewText(R.id.widget_subtitle, "Complete math rounds to unlock")
            views.setTextColor(R.id.widget_subtitle, COLOR_TEXT_SECONDARY)

            val cooldownRem = (cooldownEnd - System.currentTimeMillis()).coerceAtLeast(0L)
            views.setTextViewText(R.id.widget_footer_left, "Solved $solved of $totalRounds")
            views.setTextColor(R.id.widget_footer_left, COLOR_TEXT_MUTED)
            views.setTextViewText(
                R.id.widget_footer_right,
                if (cooldownRem > 0L) "PIN ${formatShortMillis(cooldownRem)}" else "PIN READY"
            )
            views.setTextColor(R.id.widget_footer_right, COLOR_APPLE_AMBER)

            views.setImageViewBitmap(
                R.id.widget_ring_image,
                drawAppleRingBitmap(
                    progress = progress.coerceAtLeast(0.05f),
                    startColor = COLOR_APPLE_RED,
                    endColor = COLOR_APPLE_RED_BRIGHT,
                    iconType = RingIconType.PENALTY_LOCK,
                    centerLabel = "$pct%"
                )
            )
            views.setImageViewBitmap(
                R.id.widget_battery_bar,
                drawAppleBatteryBarBitmap(fraction = remainingRatio.coerceAtLeast(0.08f), forceDangerRed = true)
            )

            val tapIntent = Intent(context, AlarmTriggerActivity::class.java).apply {
                putExtra("ALARM_ID", activeAlarmId)
                putExtra("IS_PUNISHMENT", true)
                putExtra("IS_GYM_MODE", false)
                putExtra("IS_WAKEUP_CHECK", false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            views.setOnClickPendingIntent(R.id.widget_root, buildTapPendingIntent(context, tapIntent))
        }

        // =========================================================================
        // MODE 3: MORNING WAKE-UP SURVEILLANCE CYCLE
        // =========================================================================
        private fun bindSurveillanceMode(
            context: Context,
            views: RemoteViews,
            prefs: android.content.SharedPreferences
        ) {
            val curCheck = prefs.getInt("cached_current_check", 1).coerceAtLeast(1)
            val totChecks = prefs.getInt("cached_total_checks", 1).coerceAtLeast(1)
            val doneChecks = (curCheck - 1).coerceAtLeast(0)
            val progress = (doneChecks.toFloat() / totChecks.toFloat()).coerceIn(0f, 1f)
            val pct = (progress * 100f).roundToInt().coerceIn(0, 100)

            views.setViewVisibility(R.id.widget_active_container, View.VISIBLE)
            views.setViewVisibility(R.id.widget_standby_container, View.GONE)
            views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)
            views.setViewVisibility(R.id.widget_chronometer, View.GONE)
            views.setViewVisibility(R.id.widget_primary_value, View.VISIBLE)

            views.setTextColor(R.id.widget_status_dot, COLOR_APPLE_BLUE)
            views.setTextViewText(R.id.widget_status_label, "SURVEILLANCE")
            views.setTextViewText(R.id.widget_top_meta, "AWAKE LOCK")
            views.setTextColor(R.id.widget_top_meta, COLOR_APPLE_CYAN)

            views.setTextViewText(R.id.widget_primary_value, "$curCheck/$totChecks")
            views.setTextColor(R.id.widget_primary_value, COLOR_TEXT_PRIMARY)
            views.setTextViewText(R.id.widget_primary_unit, "CHECKS")
            views.setTextColor(R.id.widget_primary_unit, COLOR_APPLE_CYAN)

            views.setTextViewText(R.id.widget_subtitle, "Stay at desk for awake checks")
            views.setTextColor(R.id.widget_subtitle, COLOR_TEXT_SECONDARY)

            val remaining = (totChecks - doneChecks).coerceAtLeast(0)
            views.setTextViewText(R.id.widget_footer_left, "$remaining checks remaining")
            views.setTextColor(R.id.widget_footer_left, COLOR_TEXT_MUTED)
            views.setTextViewText(R.id.widget_footer_right, "LOCKED")
            views.setTextColor(R.id.widget_footer_right, COLOR_APPLE_BLUE)

            views.setImageViewBitmap(
                R.id.widget_ring_image,
                drawAppleRingBitmap(
                    progress = progress.coerceAtLeast(0.06f),
                    startColor = COLOR_APPLE_BLUE,
                    endColor = COLOR_APPLE_CYAN,
                    iconType = RingIconType.SURVEILLANCE_EYE,
                    centerLabel = "$pct%"
                )
            )
            views.setImageViewBitmap(
                R.id.widget_battery_bar,
                drawAppleBatteryBarBitmap(
                    fraction = (1f - progress).coerceAtLeast(0.08f),
                    overrideColors = Pair(COLOR_APPLE_BLUE, COLOR_APPLE_CYAN)
                )
            )

            val tapIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            views.setOnClickPendingIntent(R.id.widget_root, buildTapPendingIntent(context, tapIntent))
        }

        // =========================================================================
        // MODE 4: STANDBY DASHBOARD (FROSTED GLASS TILES + SYSTEM ARM SHIELD)
        // =========================================================================
        private fun bindStandbyMode(
            context: Context,
            views: RemoteViews,
            allAlarms: List<AlarmEntity>
        ) {
            val perms = try {
                checkPermissions(context)
            } catch (e: Exception) {
                null
            }
            val isAllGranted = perms?.isAllGranted ?: true

            val nextMorning = findNextScheduledAlarm(allAlarms.filter { !it.isGymMode && it.isEnabled })
            val nextGym = findNextScheduledAlarm(allAlarms.filter { it.isGymMode && it.isEnabled })
            val enabledCount = allAlarms.count { it.isEnabled }

            views.setViewVisibility(R.id.widget_active_container, View.GONE)
            views.setViewVisibility(R.id.widget_standby_container, View.VISIBLE)
            views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)

            val (statusLabel, dotColor, ringStart, ringEnd, ringIcon, ringText) = when {
                !isAllGranted -> Sextuple(
                    "CHECK PERMS",
                    COLOR_APPLE_RED,
                    COLOR_APPLE_RED,
                    COLOR_APPLE_RED_BRIGHT,
                    RingIconType.SHIELD_ALERT,
                    "FIX"
                )
                enabledCount == 0 -> Sextuple(
                    "STANDBY",
                    COLOR_APPLE_AMBER,
                    COLOR_APPLE_AMBER,
                    COLOR_APPLE_AMBER_BRIGHT,
                    RingIconType.SHIELD_OK,
                    "IDLE"
                )
                else -> Sextuple(
                    "ARMED",
                    COLOR_APPLE_GREEN,
                    COLOR_APPLE_GREEN,
                    COLOR_APPLE_GREEN_BRIGHT,
                    RingIconType.SHIELD_OK,
                    "24/7"
                )
            }

            views.setTextColor(R.id.widget_status_dot, dotColor)
            views.setTextViewText(R.id.widget_status_label, statusLabel)
            views.setTextViewText(R.id.widget_top_meta, "WAKELOCK")
            views.setTextColor(R.id.widget_top_meta, COLOR_TEXT_MUTED)

            views.setTextViewText(
                R.id.widget_morning_time,
                formatAlarmTileTime(nextMorning)
            )
            views.setTextColor(
                R.id.widget_morning_time,
                if (nextMorning != null) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED
            )

            views.setTextViewText(
                R.id.widget_gym_time,
                formatAlarmTileTime(nextGym)
            )
            views.setTextColor(
                R.id.widget_gym_time,
                if (nextGym != null) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED
            )

            views.setImageViewBitmap(
                R.id.widget_ring_image,
                drawAppleRingBitmap(
                    progress = if (isAllGranted && enabledCount > 0) 1.0f else if (isAllGranted) 0.35f else 0.25f,
                    startColor = ringStart,
                    endColor = ringEnd,
                    iconType = ringIcon,
                    centerLabel = ringText
                )
            )

            val tapIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            views.setOnClickPendingIntent(R.id.widget_root, buildTapPendingIntent(context, tapIntent))
        }

        // =========================================================================
        // RETINA CANVAS ENGINE 1: APPLE-STYLE CIRCULAR BATTERY RING
        // =========================================================================
        private fun drawAppleRingBitmap(
            progress: Float,
            startColor: Int,
            endColor: Int,
            iconType: RingIconType,
            centerLabel: String
        ): Bitmap {
            val size = 280
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val cx = size / 2f
            val cy = size / 2f
            val strokeWidth = 22f
            val radius = (size / 2f) - strokeWidth - 6f
            val arcBounds = RectF(cx - radius, cy - radius, cx + radius, cy + radius)

            // 1. Subtle Matte Inner Dial + Hairline Rim
            val innerDiskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.parseColor("#14161D")
            }
            canvas.drawCircle(cx, cy, radius - (strokeWidth * 0.45f), innerDiskPaint)

            val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = 2f
                color = Color.parseColor("#252936")
            }
            canvas.drawCircle(cx, cy, radius - (strokeWidth * 0.55f), innerRimPaint)

            // 2. Recessed Apple Ring Track
            val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth
                color = Color.parseColor("#232733")
            }
            canvas.drawCircle(cx, cy, radius, trackPaint)

            val clampedProgress = progress.coerceIn(0.01f, 1.0f)
            val sweepAngle = clampedProgress * 360f

            // 3. Soft Layered Ambient OLED Halo (100% Hardware/Launcher Safe)
            val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth + 14f
                strokeCap = Paint.Cap.ROUND
                color = applyAlpha(startColor, 34)
            }
            canvas.drawArc(arcBounds, -90f, sweepAngle, false, outerGlowPaint)

            val innerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth + 6f
                strokeCap = Paint.Cap.ROUND
                color = applyAlpha(endColor, 58)
            }
            canvas.drawArc(arcBounds, -90f, sweepAngle, false, innerGlowPaint)

            // 4. Main Apple Ring Arc (Diagonal LinearGradient eliminates round-cap seam artifacts)
            val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth
                strokeCap = Paint.Cap.ROUND
                shader = LinearGradient(
                    arcBounds.left,
                    arcBounds.top,
                    arcBounds.right,
                    arcBounds.bottom,
                    startColor,
                    endColor,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawArc(arcBounds, -90f, sweepAngle, false, arcPaint)

            // 5. Specular Top-Highlight Hairline Inside Arc
            val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = 3f
                strokeCap = Paint.Cap.ROUND
                color = Color.parseColor("#38FFFFFF")
            }
            canvas.drawArc(arcBounds, -90f, sweepAngle, false, highlightPaint)

            // 6. Minimalist Vector Glyph Centered Slightly Above Midline
            drawCenterGlyph(canvas, cx, cy - 22f, iconType, endColor)

            // 7. Crisp Center Label Below Glyph (SF-Style Medium Typography)
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_TEXT_PRIMARY
                textSize = if (centerLabel.length > 4) 30f else 36f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            }
            canvas.drawText(centerLabel, cx, cy + 44f, labelPaint)

            return bitmap
        }

        private fun drawCenterGlyph(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            iconType: RingIconType,
            tintColor: Int
        ) {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = tintColor
            }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 6f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = tintColor
            }

            when (iconType) {
                RingIconType.DUMBBELL -> {
                    // Clean Apple Fitness-Style Minimalist Dumbbell
                    canvas.drawRoundRect(RectF(cx - 24f, cy - 3.5f, cx + 24f, cy + 3.5f), 3.5f, 3.5f, fillPaint)
                    canvas.drawRoundRect(RectF(cx - 28f, cy - 16f, cx - 17f, cy + 16f), 4f, 4f, fillPaint)
                    canvas.drawRoundRect(RectF(cx - 36f, cy - 11f, cx - 30f, cy + 11f), 3f, 3f, fillPaint)
                    canvas.drawRoundRect(RectF(cx + 17f, cy - 16f, cx + 28f, cy + 16f), 4f, 4f, fillPaint)
                    canvas.drawRoundRect(RectF(cx + 30f, cy - 11f, cx + 36f, cy + 11f), 3f, 3f, fillPaint)
                }

                RingIconType.LOCATION_PIN -> {
                    val path = Path().apply {
                        moveTo(cx, cy + 24f)
                        cubicTo(cx - 20f, cy + 5f, cx - 22f, cy - 16f, cx, cy - 22f)
                        cubicTo(cx + 22f, cy - 16f, cx + 20f, cy + 5f, cx, cy + 24f)
                        close()
                    }
                    canvas.drawPath(path, fillPaint)
                    val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        color = Color.parseColor("#14161D")
                    }
                    canvas.drawCircle(cx, cy - 4f, 7f, holePaint)
                }

                RingIconType.PAUSE_BARS -> {
                    canvas.drawRoundRect(RectF(cx - 15f, cy - 17f, cx - 4f, cy + 17f), 5f, 5f, fillPaint)
                    canvas.drawRoundRect(RectF(cx + 4f, cy - 17f, cx + 15f, cy + 17f), 5f, 5f, fillPaint)
                }

                RingIconType.SHIELD_OK -> {
                    val shield = Path().apply {
                        moveTo(cx, cy - 23f)
                        lineTo(cx + 20f, cy - 15f)
                        lineTo(cx + 20f, cy + 1f)
                        cubicTo(cx + 20f, cy + 14f, cx + 9f, cy + 21f, cx, cy + 25f)
                        cubicTo(cx - 9f, cy + 21f, cx - 20f, cy + 14f, cx - 20f, cy + 1f)
                        lineTo(cx - 20f, cy - 15f)
                        close()
                    }
                    canvas.drawPath(shield, strokePaint)
                    val check = Path().apply {
                        moveTo(cx - 9f, cy + 1f)
                        lineTo(cx - 2f, cy + 8f)
                        lineTo(cx + 10f, cy - 6f)
                    }
                    canvas.drawPath(check, strokePaint)
                }

                RingIconType.SHIELD_ALERT -> {
                    val tri = Path().apply {
                        moveTo(cx, cy - 22f)
                        lineTo(cx + 23f, cy + 18f)
                        lineTo(cx - 23f, cy + 18f)
                        close()
                    }
                    canvas.drawPath(tri, strokePaint)
                    canvas.drawLine(cx, cy - 6f, cx, cy + 5f, strokePaint)
                    canvas.drawCircle(cx, cy + 12.5f, 3f, fillPaint)
                }

                RingIconType.SURVEILLANCE_EYE -> {
                    val eye = Path().apply {
                        moveTo(cx - 26f, cy)
                        quadTo(cx, cy - 22f, cx + 26f, cy)
                        quadTo(cx, cy + 22f, cx - 26f, cy)
                        close()
                    }
                    canvas.drawPath(eye, strokePaint)
                    canvas.drawCircle(cx, cy, 8f, fillPaint)
                }

                RingIconType.PENALTY_LOCK -> {
                    val shackle = RectF(cx - 11f, cy - 22f, cx + 11f, cy + 2f)
                    canvas.drawArc(shackle, 180f, 180f, false, strokePaint)
                    canvas.drawRoundRect(RectF(cx - 18f, cy - 4f, cx + 18f, cy + 21f), 6f, 6f, fillPaint)
                    val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        color = Color.parseColor("#14161D")
                    }
                    canvas.drawCircle(cx, cy + 8f, 4.5f, keyPaint)
                }
            }
        }

        // =========================================================================
        // RETINA CANVAS ENGINE 2: APPLE BATTERY-DRAIN BAR (GREEN -> AMBER -> RED)
        // =========================================================================
        private fun drawAppleBatteryBarBitmap(
            fraction: Float,
            forceDangerRed: Boolean = false,
            overrideColors: Pair<Int, Int>? = null
        ): Bitmap {
            val width = 480
            val height = 28
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)

            val nubWidth = 10f
            val bodyRight = width - nubWidth - 6f
            val bodyRect = RectF(2f, 2f, bodyRight, height - 2f)
            val cornerRadius = (height - 4f) / 2f

            // 1. Dark Glass Capsule Track
            val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.parseColor("#232732")
            }
            canvas.drawRoundRect(bodyRect, cornerRadius, cornerRadius, trackPaint)

            // 2. Subtle Battery Terminal Cap (Apple Battery Signature Detail)
            val nubRect = RectF(bodyRight + 4f, height * 0.28f, width - 2f, height * 0.72f)
            val nubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.parseColor("#3B4050")
            }
            canvas.drawRoundRect(nubRect, 4f, 4f, nubPaint)

            // 3. Dynamic Color Fill (Shifts Smoothly Green -> Amber -> Crimson Red)
            val safeFraction = fraction.coerceIn(0.05f, 1.0f)
            val (fillStart, fillEnd) = when {
                overrideColors != null -> overrideColors
                forceDangerRed -> Pair(COLOR_APPLE_RED, COLOR_APPLE_RED_BRIGHT)
                else -> resolveBatteryColor(safeFraction)
            }

            val innerPad = 4f
            val maxFillW = (bodyRect.width() - (innerPad * 2f)).coerceAtLeast(10f)
            val fillW = (maxFillW * safeFraction).coerceAtLeast(height - (innerPad * 2f))
            val fillRect = RectF(
                bodyRect.left + innerPad,
                bodyRect.top + innerPad,
                bodyRect.left + innerPad + fillW,
                bodyRect.bottom - innerPad
            )
            val fillRadius = fillRect.height() / 2f

            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    fillRect.left,
                    fillRect.top,
                    fillRect.right,
                    fillRect.bottom,
                    fillStart,
                    fillEnd,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRoundRect(fillRect, fillRadius, fillRadius, fillPaint)

            // 4. Glossy Apple Top Specular Reflection
            val glossRect = RectF(
                fillRect.left + 4f,
                fillRect.top + 1.5f,
                fillRect.right - 4f,
                fillRect.top + (fillRect.height() * 0.42f)
            )
            if (glossRect.width() > 6f) {
                val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = Color.parseColor("#38FFFFFF")
                }
                canvas.drawRoundRect(glossRect, glossRect.height() / 2f, glossRect.height() / 2f, glossPaint)
            }

            // 5. Crisp Capsule Hairline Border
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = Color.parseColor("#383D4C")
            }
            canvas.drawRoundRect(bodyRect, cornerRadius, cornerRadius, borderPaint)

            return bitmap
        }

        private fun resolveBatteryColor(fraction: Float): Pair<Int, Int> {
            return when {
                fraction > 0.45f -> Pair(COLOR_APPLE_GREEN, COLOR_APPLE_GREEN_BRIGHT)
                fraction > 0.20f -> Pair(COLOR_APPLE_AMBER, COLOR_APPLE_AMBER_BRIGHT)
                else -> Pair(COLOR_APPLE_RED, COLOR_APPLE_RED_BRIGHT)
            }
        }

        private fun applyAlpha(color: Int, alpha: Int): Int {
            return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
        }

        private fun buildTapPendingIntent(context: Context, intent: Intent): PendingIntent {
            return PendingIntent.getActivity(
                context,
                REQUEST_CODE_WIDGET_TAP,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun findNextScheduledAlarm(alarms: List<AlarmEntity>): AlarmEntity? {
            if (alarms.isEmpty()) return null
            val now = System.currentTimeMillis()
            return alarms.minByOrNull { computeNextOccurrenceMillis(it, now) }
        }

        private fun computeNextOccurrenceMillis(alarm: AlarmEntity, now: Long): Long {
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, alarm.hour)
                set(Calendar.MINUTE, alarm.minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val validDays = alarm.daysOfWeek.filter { it in Calendar.SUNDAY..Calendar.SATURDAY }
            if (validDays.isEmpty()) {
                while (cal.timeInMillis <= now) {
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                }
                return cal.timeInMillis
            }
            var guard = 0
            while ((cal.timeInMillis <= now || !validDays.contains(cal.get(Calendar.DAY_OF_WEEK))) && guard < 14) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
                guard++
            }
            return cal.timeInMillis
        }

        private fun formatAlarmTileTime(alarm: AlarmEntity?): String {
            if (alarm == null) return "OFF"
            val amPm = if (alarm.hour >= 12) "PM" else "AM"
            val h12 = when {
                alarm.hour == 0 -> 12
                alarm.hour > 12 -> alarm.hour - 12
                else -> alarm.hour
            }
            val base = String.format(Locale.US, "%02d:%02d %s", h12, alarm.minute, amPm)
            return when {
                alarm.pauseUntilTimestamp > System.currentTimeMillis() -> "PAUSED"
                alarm.skipNextOnce -> "$base (1x)"
                else -> base
            }
        }

        private fun formatTimerCompact(totalSeconds: Int): String {
            val safe = totalSeconds.coerceAtLeast(0)
            val h = safe / 3600
            val m = (safe % 3600) / 60
            val s = safe % 60
            return if (h > 0) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.US, "%02d:%02d", m, s)
            }
        }

        private fun formatDistanceCompact(meters: Float): String {
            return if (meters < 1000f) "${meters.toInt()}m" else String.format(Locale.US, "%.1fkm", meters / 1000f)
        }

        private fun formatShortMillis(millis: Long): String {
            val totalMin = (millis / 60_000L).coerceAtLeast(1L)
            val h = totalMin / 60
            val m = totalMin % 60
            return if (h > 0) "${h}h ${m}m" else "${m}m"
        }

        private data class QuadPlus(
            val label: String,
            val startColor: Int,
            val endColor: Int,
            val icon: RingIconType,
            val centerText: String
        )

        private data class Sextuple(
            val label: String,
            val dotColor: Int,
            val startColor: Int,
            val endColor: Int,
            val icon: RingIconType,
            val centerText: String
        )
    }
}
