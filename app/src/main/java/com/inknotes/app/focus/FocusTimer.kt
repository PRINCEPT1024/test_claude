package com.inknotes.app.focus

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.inknotes.app.R
import com.inknotes.app.model.Pomodoro
import com.inknotes.app.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The Pomodoro timer that keeps going when the app is closed: its state lives in preferences,
 * an alarm fires when the running phase ends, and a notification counts down (the system draws
 * the countdown, so the app needn't run). Breaks start on their own after a focus session.
 */
object FocusTimer {
    private const val PREFS = "focus"
    private const val KEY_STATE = "state"
    private const val CHANNEL_TIMER = "focus_timer"
    private const val CHANNEL_ALERT = "focus_alert"
    private const val NOTIFY_TIMER = 4101
    private const val NOTIFY_ALERT = 4102
    private const val ALERT_WINDOW_MS = 10 * 60_000L

    const val ACTION_ALARM = "com.inknotes.app.focus.ALARM"
    const val ACTION_PAUSE = "com.inknotes.app.focus.PAUSE"
    const val ACTION_RESUME = "com.inknotes.app.focus.RESUME"
    const val ACTION_STOP = "com.inknotes.app.focus.STOP"
    const val ACTION_START = "com.inknotes.app.focus.START"
    const val ACTION_SKIP = "com.inknotes.app.focus.SKIP"

    private val _state = MutableStateFlow(Pomodoro())
    /** The timer, for screens that show it (refreshed by [load] and every change). */
    val state: StateFlow<Pomodoro> = _state.asStateFlow()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Read the saved timer, catching up on phases that ended while nobody was looking. */
    fun load(context: Context): Pomodoro {
        val saved = Pomodoro.fromJson(prefs(context).getString(KEY_STATE, null))
        val now = System.currentTimeMillis()
        var p = saved
        // At most a couple of steps: focus → break → idle.
        var ended = Pomodoro.Phase.IDLE
        repeat(3) {
            val next = p.advance(now)
            if (next != p) ended = p.phase
            p = next
        }
        if (p != saved) {
            save(context, p, schedule = true)
            // Ring for the phase that just ended (only if it ended recently, not hours ago).
            if (now - saved.endsAt < ALERT_WINDOW_MS) alert(context, ended, p)
        } else {
            _state.value = p
        }
        return p
    }

    fun start(context: Context) = change(context) { it.startFocus(System.currentTimeMillis()) }
    fun pause(context: Context) = change(context) { it.pause(System.currentTimeMillis()) }
    fun resume(context: Context) = change(context) { it.resume(System.currentTimeMillis()) }
    fun stop(context: Context) = change(context) { it.stop() }
    fun skip(context: Context) = change(context) { it.skip(System.currentTimeMillis()) }
    fun reschedule(context: Context) = change(context) { it }
    fun setPlan(context: Context, plan: Pomodoro.Plan) = change(context) { if (it.plan == plan) it else it.copy(plan = plan) }

    private fun change(context: Context, f: (Pomodoro) -> Pomodoro): Pomodoro {
        val next = f(load(context))
        save(context, next, schedule = true)
        return next
    }

    private fun save(context: Context, p: Pomodoro, schedule: Boolean) {
        prefs(context).edit().putString(KEY_STATE, p.toJson()).apply()
        _state.value = p
        if (schedule) {
            scheduleAlarm(context, p)
            showTimerNotification(context, p)
        }
    }

    /** The alarm went off: move to the next phase and say so ([load] does both). */
    internal fun onAlarm(context: Context) {
        val before = Pomodoro.fromJson(prefs(context).getString(KEY_STATE, null))
        val after = load(context)
        if (after == before) scheduleAlarm(context, before) // went off early: set it again
    }

    // ---------------------------------------------------------------- alarm

    private fun alarmIntent(context: Context) = PendingIntent.getBroadcast(
        context, 0, Intent(context, FocusReceiver::class.java).setAction(ACTION_ALARM),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun scheduleAlarm(context: Context, p: Pomodoro) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmIntent(context)
        am.cancel(pi)
        if (!p.isRunning) return
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        runCatching {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, p.endsAt, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, p.endsAt, pi)
        }.onFailure {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, p.endsAt, pi)
        }
    }

    // ---------------------------------------------------------------- notifications

    private fun canNotify(context: Context) =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun channels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_TIMER) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_TIMER, context.getString(R.string.focus_channel_timer), NotificationManager.IMPORTANCE_LOW))
        }
        if (nm.getNotificationChannel(CHANNEL_ALERT) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ALERT, context.getString(R.string.focus_channel_alert), NotificationManager.IMPORTANCE_HIGH))
        }
    }

    private fun action(context: Context, action: String, code: Int) = PendingIntent.getBroadcast(
        context, code, Intent(context, FocusReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Bring the app back as it was (e.g. the note being written), like tapping its icon. */
    private fun openApp(context: Context): PendingIntent {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, MainActivity::class.java)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return PendingIntent.getActivity(context, 7, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun phaseName(context: Context, phase: Pomodoro.Phase): String = context.getString(
        when (phase) {
            Pomodoro.Phase.FOCUS -> R.string.focus_phase_focus
            Pomodoro.Phase.SHORT_BREAK -> R.string.focus_phase_short
            Pomodoro.Phase.LONG_BREAK -> R.string.focus_phase_long
            Pomodoro.Phase.IDLE -> R.string.focus_phase_idle
        },
    )

    private fun showTimerNotification(context: Context, p: Pomodoro) {
        val nm = NotificationManagerCompat.from(context)
        if (p.phase == Pomodoro.Phase.IDLE || !canNotify(context)) {
            nm.cancel(NOTIFY_TIMER)
            return
        }
        channels(context)
        val now = System.currentTimeMillis()
        val b = NotificationCompat.Builder(context, CHANNEL_TIMER)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(phaseName(context, p.phase))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp(context))
        if (p.isPaused) {
            b.setContentText(context.getString(R.string.focus_paused_left, Pomodoro.clock(p.left(now))))
            b.addAction(R.drawable.ic_play, context.getString(R.string.focus_resume), action(context, ACTION_RESUME, 2))
        } else {
            b.setWhen(p.endsAt).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            b.setContentText(context.getString(R.string.focus_today, p.doneToday(now)))
            b.addAction(R.drawable.ic_pause, context.getString(R.string.focus_pause), action(context, ACTION_PAUSE, 1))
        }
        b.addAction(R.drawable.ic_stop, context.getString(R.string.focus_stop), action(context, ACTION_STOP, 3))
        // canNotify() checked the permission; it can still be revoked in between.
        try { nm.notify(NOTIFY_TIMER, b.build()) } catch (_: SecurityException) { }
    }

    private fun alert(context: Context, ended: Pomodoro.Phase, now: Pomodoro) {
        if (!canNotify(context)) return
        channels(context)
        val (title, text) = when (ended) {
            Pomodoro.Phase.FOCUS -> context.getString(R.string.focus_done_title) to
                context.getString(R.string.focus_done_text, now.plan.minutes(now.phase))
            else -> context.getString(R.string.focus_break_over_title) to context.getString(R.string.focus_break_over_text)
        }
        val b = NotificationCompat.Builder(context, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(openApp(context))
        if (now.phase == Pomodoro.Phase.IDLE) {
            b.addAction(R.drawable.ic_play, context.getString(R.string.focus_start), action(context, ACTION_START, 4))
        } else {
            b.addAction(R.drawable.ic_play, context.getString(R.string.focus_skip_break), action(context, ACTION_SKIP, 5))
        }
        try { NotificationManagerCompat.from(context).notify(NOTIFY_ALERT, b.build()) } catch (_: SecurityException) { }
    }

    internal fun clearAlert(context: Context) = NotificationManagerCompat.from(context).cancel(NOTIFY_ALERT)
}

/** Alarm and notification buttons of the focus timer. */
class FocusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            FocusTimer.ACTION_ALARM -> FocusTimer.onAlarm(context)
            FocusTimer.ACTION_PAUSE -> FocusTimer.pause(context)
            FocusTimer.ACTION_RESUME -> FocusTimer.resume(context)
            FocusTimer.ACTION_STOP -> { FocusTimer.stop(context); FocusTimer.clearAlert(context) }
            FocusTimer.ACTION_START -> { FocusTimer.clearAlert(context); FocusTimer.start(context) }
            FocusTimer.ACTION_SKIP -> {
                // "Skip break": end the break and go straight into the next focus session.
                FocusTimer.clearAlert(context)
                FocusTimer.skip(context)
                FocusTimer.start(context)
            }
            // Alarms are cleared on reboot and app updates: set them again.
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> FocusTimer.reschedule(context)
        }
    }
}
