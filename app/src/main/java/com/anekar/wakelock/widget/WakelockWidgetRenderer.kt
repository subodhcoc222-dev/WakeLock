package com.anekar.wakelock.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.anekar.wakelock.data.database.WakelockDatabase
import com.anekar.wakelock.data.model.AlarmEntity
import com.anekar.wakelock.ui.AlarmTriggerActivity
import com.anekar.wakelock.ui.MainActivity
import com.anekar.wakelock.ui.components.checkPermissions
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object WakelockWidgetRenderer {

    // Strict Dual-Tone Monochrome Palette (Zero extra colors)
    const val COLOR_PURE_WHITE: Int = 0xFFFFFFFF.toInt()
    const val COLOR_SOFT_WHITE: Int = 0xFFE4E4E7.toInt()
    const val COLOR_SILVER: Int = 0xFFA1A1AA.toInt()
    const val COLOR_MUTED_GRAY: Int = 0xFF71717A.toInt()
    const val COLOR_DIM_GRAY: Int = 0xFF52525B.toInt()
    const val COLOR_JET_BLACK: Int = 0xFF09090B.toInt()

    const val ACTION_MANUAL_REFRESH = "com.anekar.wakelock.widget.ACTION_MANUAL_REFRESH"

    enum class DotState {
        LIVE,
        ALERT,
        STANDBY
    }

    data class WidgetStateSnapshot(
        val isAllPermissionsGranted: Boolean,
        val isPunishmentActive: Boolean,
        val isGymActive: Boolean,
        val isSurveillanceActive: Boolean,
        val activeAlarmId: Long,
        val gymAlarmId: Long,
        val isGymRinging: Boolean,
        val isInsideGym: Boolean,
        val isGpsOff: Boolean,
        val isRoofHold: Boolean,
        val gymAccumulatedSec: Int,
        val gymTargetSec: Int,
        val gymWindowTotalSec: Int,
        val gymWindowEndTime: Long,
        val gymLastDistanceM: Float,
        val gymStatusMessage: String,
        val currentCheck: Int,
        val totalChecks: Int,
        val punishmentCurrentRound: Int,
        val punishmentTotalRounds: Int,
        val punishmentCooldownEnd: Long,
        val nextMorningAlarm: AlarmEntity?,
        val nextGymAlarm: AlarmEntity?,
        val enabledAlarmsCount: Int
    ) {
        val gymRemainingStaySec: Int
            get() = (gymTargetSec - gymAccumulatedSec).coerceAtLeast(0)

        val gymStayProgress: Float
            get() = (gymAccumulatedSec.toFloat() / gymTargetSec.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

        val gymRemainingWindowMillis: Long
            get() = if (gymWindowEndTime > 0L) {
                (gymWindowEndTime - System.currentTimeMillis()).coerceAtLeast(0L)
            } else {
                gymWindowTotalSec * 1000L
            }

        val gymWindowFraction: Float
            get() = (gymRemainingWindowMillis.toFloat() / (gymWindowTotalSec.coerceAtLeast(1) * 1000f)).coerceIn(0f, 1f)
    }

    /**
     * Reads preferences, Room alarms, and permission status once so all 4 widgets render in lockstep.
     */
    suspend fun loadSnapshot(context: Context): WidgetStateSnapshot {
        val prefs = context.getSharedPreferences("wakelock_prefs", Context.MODE_PRIVATE)
        val allAlarms = try {
            WakelockDatabase.getDatabase(context).alarmDao().getAllAlarms()
        } catch (e: Exception) {
            emptyList()
        }

        val isAllPerms = try {
            checkPermissions(context).isAllGranted
        } catch (e: Exception) {
            true
        }

        val isPunishment = prefs.getBoolean("is_punishment_active", false)
        val isGymActive = prefs.getBoolean("is_gym_active", false)
        val isSurveillance = prefs.getBoolean("is_surveillance_active", false) ||
                allAlarms.any { it.isSurveillanceActive }

        val gymAlarmId = prefs.getLong("gym_alarm_id", -1L)
        val gymTargetSec = prefs.getInt("gym_target_seconds", 3600).coerceAtLeast(1)
        val matchedGymAlarm = allAlarms.firstOrNull { it.id == gymAlarmId }
        val gymWindowTotalSec = (matchedGymAlarm?.gymWindowDurationSeconds ?: (gymTargetSec * 3))
            .coerceAtLeast(gymTargetSec + 60)

        val statusMsg = prefs.getString("gym_status_message", "") ?: ""

        return WidgetStateSnapshot(
            isAllPermissionsGranted = isAllPerms,
            isPunishmentActive = isPunishment,
            isGymActive = isGymActive,
            isSurveillanceActive = isSurveillance,
            activeAlarmId = prefs.getLong("active_alarm_id", -1L),
            gymAlarmId = gymAlarmId,
            isGymRinging = prefs.getBoolean("is_gym_alarm_ringing", false),
            isInsideGym = prefs.getBoolean("is_currently_inside_gym", false),
            isGpsOff = statusMsg.contains("GPS OFF", ignoreCase = true),
            isRoofHold = statusMsg.contains("ROOF HOLD", ignoreCase = true),
            gymAccumulatedSec = prefs.getInt("gym_accumulated_seconds", 0).coerceAtLeast(0),
            gymTargetSec = gymTargetSec,
            gymWindowTotalSec = gymWindowTotalSec,
            gymWindowEndTime = prefs.getLong("gym_window_end_time", 0L),
            gymLastDistanceM = prefs.getFloat("gym_last_distance_m", -1f),
            gymStatusMessage = statusMsg,
            currentCheck = prefs.getInt("cached_current_check", 1).coerceAtLeast(1),
            totalChecks = prefs.getInt("cached_total_checks", 1).coerceAtLeast(1),
            punishmentCurrentRound = prefs.getInt("punishment_current_round", 1).coerceAtLeast(1),
            punishmentTotalRounds = prefs.getInt("punishment_total_rounds", 100).coerceAtLeast(1),
            punishmentCooldownEnd = prefs.getLong("punishment_cooldown_end_time", 0L),
            nextMorningAlarm = findNextScheduledAlarm(allAlarms.filter { !it.isGymMode && it.isEnabled }),
            nextGymAlarm = findNextScheduledAlarm(allAlarms.filter { it.isGymMode && it.isEnabled }),
            enabledAlarmsCount = allAlarms.count { it.isEnabled }
        )
    }

    /**
     * 1. Circular Chronograph Watch-Dial Ring (200x200 px, strokePx = 11f)
     * - Smoked Frosted Center Vignette
     * - 60-Tick Precision Watch Dial (every 5th major)
     * - Recessed #24FFFFFF Track
     * - Progress Arc (#A1A1AA -> #FFFFFF) + BlurMaskFilter(9f) outer glow + pinpoint white tip dot
     */
    fun renderChronographRing(progress: Float, isDimmed: Boolean): Bitmap {
        val size = 200
        val arcStrokePx = 11f
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val outerTickRadius = 96f
        val ringRadius = 77f
        val arcBounds = RectF(
            cx - ringRadius,
            cy - ringRadius,
            cx + ringRadius,
            cy + ringRadius
        )

        // 1. Smoked Frosted Center Vignette
        val vignetteRadius = ringRadius - (arcStrokePx * 0.45f)
        val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                cx,
                cy,
                vignetteRadius,
                intArrayOf(0x66000000, 0x38000000, Color.TRANSPARENT),
                floatArrayOf(0f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, vignetteRadius, vignettePaint)

        // 2. 60-Tick Precision Watch Dial
        val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = 2.0f
            strokeCap = Paint.Cap.ROUND
            color = if (isDimmed) 0x24FFFFFF else 0x48FFFFFF
        }
        val minorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = 1.4f
            strokeCap = Paint.Cap.ROUND
            color = if (isDimmed) 0x16FFFFFF else 0x26FFFFFF
        }

        for (i in 0 until 60) {
            val angleRad = ((i * 6.0) - 90.0) * (PI / 180.0)
            val cosA = cos(angleRad).toFloat()
            val sinA = sin(angleRad).toFloat()
            val isMajor = (i % 5 == 0)
            val tickLen = if (isMajor) 5.5f else 3.0f
            val innerR = outerTickRadius - tickLen

            canvas.drawLine(
                cx + (innerR * cosA),
                cy + (innerR * sinA),
                cx + (outerTickRadius * cosA),
                cy + (outerTickRadius * sinA),
                if (isMajor) majorTickPaint else minorTickPaint
            )
        }

        // 3. Recessed Full 360° Track
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = arcStrokePx
            strokeCap = Paint.Cap.ROUND
            color = 0x24FFFFFF
        }
        canvas.drawCircle(cx, cy, ringRadius, trackPaint)

        // 4. Progress Arc + Outer Glow + Pinpoint Leading Tip Dot
        val clamped = progress.coerceIn(0f, 1f)
        if (clamped > 0.005f) {
            val sweepAngle = (clamped * 360f).coerceAtLeast(3f)

            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = arcStrokePx
                strokeCap = Paint.Cap.ROUND
                color = if (isDimmed) COLOR_SILVER else COLOR_PURE_WHITE
                alpha = if (isDimmed) 28 else 62
                maskFilter = BlurMaskFilter(9f, BlurMaskFilter.Blur.NORMAL)
            }
            canvas.drawArc(arcBounds, -90f, sweepAngle, false, glowPaint)

            val arcStartColor = if (isDimmed) COLOR_DIM_GRAY else COLOR_SILVER
            val arcEndColor = if (isDimmed) COLOR_SILVER else COLOR_PURE_WHITE
            val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = arcStrokePx
                strokeCap = Paint.Cap.ROUND
                shader = LinearGradient(
                    arcBounds.left,
                    arcBounds.top,
                    arcBounds.right,
                    arcBounds.bottom,
                    arcStartColor,
                    arcEndColor,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawArc(arcBounds, -90f, sweepAngle, false, arcPaint)

            // Pinpoint Pure White Dot at Leading Edge (only when active/non-dimmed)
            if (!isDimmed) {
                val tipRad = ((-90.0 + sweepAngle) * PI / 180.0)
                val tipX = cx + (ringRadius * cos(tipRad).toFloat())
                val tipY = cy + (ringRadius * sin(tipRad).toFloat())
                val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = COLOR_PURE_WHITE
                }
                canvas.drawCircle(tipX, tipY, arcStrokePx * 0.38f, tipPaint)
            }
        }

        return bitmap
    }

    /**
     * 2. Monochrome Capsule Progress Bar (320x18 px)
     */
    fun renderCapsuleBar(progress: Float, isDimmed: Boolean): Bitmap {
        val width = 320
        val height = 18
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val trackRect = RectF(1f, 1f, width - 1f, height - 1f)
        val radius = (height - 2f) / 2f

        // Recessed Pill Track
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0x20FFFFFF
        }
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

        // Monochrome Gradient Fill (#A1A1AA -> #FFFFFF)
        val clamped = progress.coerceIn(0f, 1f)
        if (clamped > 0.005f) {
            val maxW = trackRect.width()
            val fillW = (maxW * clamped).coerceAtLeast(height - 2f)
            val fillRect = RectF(trackRect.left, trackRect.top, trackRect.left + fillW, trackRect.bottom)
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    fillRect.left,
                    fillRect.top,
                    fillRect.right,
                    fillRect.top,
                    if (isDimmed) COLOR_DIM_GRAY else COLOR_SILVER,
                    if (isDimmed) COLOR_SILVER else COLOR_PURE_WHITE,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRoundRect(fillRect, radius, radius, fillPaint)
        }

        // Hairline 1.2f Border
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = 1.2f
            color = 0x2AFFFFFF
        }
        canvas.drawRoundRect(trackRect, radius, radius, borderPaint)

        return bitmap
    }

    /**
     * 3. Monochrome Status Dot (24x24 px)
     * - LIVE: Solid white core + soft white BlurMaskFilter(4f) halo
     * - ALERT: Double concentric white ring + center dot
     * - STANDBY: Hollow thin #66FFFFFF outline circle
     */
    fun renderStatusDot(state: DotState): Bitmap {
        val size = 24
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        when (state) {
            DotState.LIVE -> {
                val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = 0xB8FFFFFF.toInt()
                    maskFilter = BlurMaskFilter(4f, BlurMaskFilter.Blur.NORMAL)
                }
                canvas.drawCircle(cx, cy, 6.2f, haloPaint)

                val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = COLOR_PURE_WHITE
                }
                canvas.drawCircle(cx, cy, 4.6f, corePaint)
            }

            DotState.ALERT -> {
                val outerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    this.strokeWidth = 1.7f
                    color = COLOR_PURE_WHITE
                }
                canvas.drawCircle(cx, cy, 9.2f, outerRing)

                val innerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    this.strokeWidth = 1.4f
                    color = COLOR_SILVER
                }
                canvas.drawCircle(cx, cy, 5.5f, innerRing)

                val centerDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = COLOR_PURE_WHITE
                }
                canvas.drawCircle(cx, cy, 2.2f, centerDot)
            }

            DotState.STANDBY -> {
                val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    this.strokeWidth = 1.8f
                    color = 0x66FFFFFF
                }
                canvas.drawCircle(cx, cy, 6.2f, outlinePaint)
            }
        }

        return bitmap
    }

    // =========================================================================
    // PER-INSTANCE SIZING & PENDING INTENT HELPERS
    // =========================================================================

    fun getMinSizeDp(
        manager: AppWidgetManager,
        appWidgetId: Int,
        defaultWidthDp: Int,
        defaultHeightDp: Int
    ): Pair<Int, Int> {
        val options = manager.getAppWidgetOptions(appWidgetId)
        val rawW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        val rawH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        val minW = if (rawW > 0) rawW else defaultWidthDp
        val minH = if (rawH > 0) rawH else defaultHeightDp
        return Pair(minW, minH)
    }

    fun buildOpenDashboardPendingIntent(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun buildOpenGymHudPendingIntent(context: Context, gymAlarmId: Long, requestCode: Int): PendingIntent {
        val intent = Intent(context, AlarmTriggerActivity::class.java).apply {
            putExtra("ALARM_ID", gymAlarmId)
            putExtra("IS_GYM_MODE", true)
            putExtra("IS_WAKEUP_CHECK", false)
            putExtra("IS_PUNISHMENT", false)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun buildOpenPenaltyPendingIntent(context: Context, alarmId: Long, requestCode: Int): PendingIntent {
        val intent = Intent(context, AlarmTriggerActivity::class.java).apply {
            putExtra("ALARM_ID", alarmId)
            putExtra("IS_PUNISHMENT", true)
            putExtra("IS_GYM_MODE", false)
            putExtra("IS_WAKEUP_CHECK", false)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun buildRefreshPendingIntent(
        context: Context,
        providerClass: Class<*>,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, providerClass).apply {
            action = ACTION_MANUAL_REFRESH
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // =========================================================================
    // SCHEDULE & FORMATTING UTILITIES
    // =========================================================================

    private fun findNextScheduledAlarm(alarms: List<AlarmEntity>): AlarmEntity? {
        if (alarms.isEmpty()) return null
        val now = System.currentTimeMillis()
        return alarms.minByOrNull { computeNextOccurrenceMillis(it, now) }
    }

    fun computeNextOccurrenceMillis(alarm: AlarmEntity, now: Long): Long {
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

    fun formatAlarmTimeFull(alarm: AlarmEntity?): String {
        if (alarm == null) return "OFF"
        if (alarm.pauseUntilTimestamp > System.currentTimeMillis()) return "PAUSED"
        val amPm = if (alarm.hour >= 12) "PM" else "AM"
        val h12 = when {
            alarm.hour == 0 -> 12
            alarm.hour > 12 -> alarm.hour - 12
            else -> alarm.hour
        }
        val base = String.format(Locale.US, "%02d:%02d %s", h12, alarm.minute, amPm)
        return if (alarm.skipNextOnce) "$base (1X)" else base
    }

    fun formatAlarmClockDigits(alarm: AlarmEntity?): String {
        if (alarm == null) return "--:--"
        val h12 = when {
            alarm.hour == 0 -> 12
            alarm.hour > 12 -> alarm.hour - 12
            else -> alarm.hour
        }
        return String.format(Locale.US, "%02d:%02d", h12, alarm.minute)
    }

    fun formatAlarmAmPmTag(alarm: AlarmEntity?): String {
        if (alarm == null) return "OFF"
        if (alarm.pauseUntilTimestamp > System.currentTimeMillis()) return "PAUSED"
        val amPm = if (alarm.hour >= 12) "PM" else "AM"
        return if (alarm.skipNextOnce) "$amPm SKIP" else amPm
    }

    fun formatAlarmUltraShort(alarm: AlarmEntity?): String {
        if (alarm == null) return "--"
        if (alarm.pauseUntilTimestamp > System.currentTimeMillis()) return "PSD"
        val suffix = if (alarm.hour >= 12) "P" else "A"
        val h12 = when {
            alarm.hour == 0 -> 12
            alarm.hour > 12 -> alarm.hour - 12
            else -> alarm.hour
        }
        return String.format(Locale.US, "%02d:%02d%s", h12, alarm.minute, suffix)
    }

    fun formatTimerCompact(totalSeconds: Int): String {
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

    fun formatDistanceCompact(meters: Float): String {
        return if (meters < 1000f) "${meters.toInt()}m" else String.format(Locale.US, "%.1fkm", meters / 1000f)
    }

    fun formatClockFromMillis(epochMillis: Long): String {
        if (epochMillis <= 0L) return "--:--"
        return SimpleDateFormat("hh:mm a", Locale.US).format(Date(epochMillis))
    }

    fun formatDurationShortMillis(millis: Long): String {
        val totalMin = (millis / 60_000L).coerceAtLeast(1L)
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    fun computeTimeUntilProgress(alarm: AlarmEntity?): Float {
        if (alarm == null) return 0f
        if (alarm.pauseUntilTimestamp > System.currentTimeMillis()) return 0.15f
        val now = System.currentTimeMillis()
        val nextMillis = computeNextOccurrenceMillis(alarm, now)
        val diffMillis = (nextMillis - now).coerceIn(0L, 24L * 60L * 60L * 1000L)
        val remainingRatio = diffMillis.toFloat() / (24f * 60f * 60f * 1000f)
        return (1f - remainingRatio).coerceIn(0.08f, 1.0f)
    }
}
