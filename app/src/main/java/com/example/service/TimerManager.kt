package com.example.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.ActiveTimer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Process-wide concurrent timer queue that keeps running inside the foreground service even when
 * the Compose UI is closed. Posts high-priority completion alerts and optionally hands off to
 * the system Clock app via `AlarmClock.ACTION_SET_TIMER`.
 */
class TimerManager(
    private val appContext: Context,
    dispatcher: CoroutineDispatcher = Dispatchers.Default
) {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val jobs = mutableMapOf<String, Job>()
    private val timersMap = mutableMapOf<String, ActiveTimer>()

    private val _activeTimers = MutableStateFlow<List<ActiveTimer>>(emptyList())
    val activeTimers: StateFlow<List<ActiveTimer>> = _activeTimers.asStateFlow()

    @Volatile
    var onTimerFired: ((ActiveTimer) -> Unit)? = null

    companion object {
        const val TIMER_CHANNEL_ID = "botbridge_timers_channel"

        fun formatDuration(totalSeconds: Int): String {
            val h = totalSeconds / 3600
            val m = (totalSeconds % 3600) / 60
            val s = totalSeconds % 60
            return when {
                h > 0 -> String.format("%d:%02d:%02d", h, m, s)
                else -> String.format("%d:%02d", m, s)
            }
        }
    }

    init {
        ensureNotificationChannel()
    }

    private fun ensureNotificationChannel() {
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            TIMER_CHANNEL_ID,
            appContext.getString(R.string.timer_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = appContext.getString(R.string.timer_channel_desc)
            enableVibration(true)
        }
        nm.createNotificationChannel(channel)
    }

    fun scheduleTimer(seconds: Int, label: String, useSystemAlarmClock: Boolean = false): ActiveTimer {
        val safeSecs = seconds.coerceIn(1, 86400)
        val cleanLabel = label.trim().ifBlank { "Timer" }.take(40)
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString().take(8)
        val timer = ActiveTimer(
            id = id,
            label = cleanLabel,
            totalSeconds = safeSecs,
            remainingSeconds = safeSecs,
            fireAtMs = now + safeSecs * 1000L,
            createdAtMs = now
        )
        val job = scope.launch(start = CoroutineStart.LAZY) {
            while (true) {
                val remainingMs = timer.fireAtMs - System.currentTimeMillis()
                if (remainingMs <= 0L) break
                val remSecs = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                synchronized(this@TimerManager) {
                    if (jobs[id] !== coroutineContext[Job]) return@launch
                    timersMap[id] = timer.copy(remainingSeconds = remSecs)
                    publishSorted()
                }
                delay(minOf(remainingMs, 1000L))
            }
            synchronized(this@TimerManager) {
                if (jobs[id] !== coroutineContext[Job]) return@launch
                timersMap.remove(id)
                jobs.remove(id)
                publishSorted()
            }
            postCompletionNotification(timer)
            onTimerFired?.invoke(timer)
        }
        synchronized(this) {
            // Observers can cancel immediately when the timer becomes visible.
            jobs[id] = job
            timersMap[id] = timer
            publishSorted()
        }
        if (job.start() && useSystemAlarmClock) {
            launchSystemTimerIntent(safeSecs, cleanLabel)
        }
        return timer
    }

    @Synchronized
    fun cancelTimer(timerId: String): Boolean {
        val job = jobs.remove(timerId)
        val removed = timersMap.remove(timerId)
        job?.cancel()
        publishSorted()
        return removed != null
    }

    @Synchronized
    fun clearAll() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        timersMap.clear()
        publishSorted()
    }

    private fun publishSorted() {
        _activeTimers.value = timersMap.values.sortedBy { it.fireAtMs }
    }

    private fun launchSystemTimerIntent(seconds: Int, label: String) {
        runCatching {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_MESSAGE, "BotBridge: $label")
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        }
    }

    private fun postCompletionNotification(timer: ActiveTimer) {
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        val openIntent = PendingIntent.getActivity(
            appContext,
            timer.id.hashCode(),
            Intent(appContext, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(appContext, TIMER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(appContext.getString(R.string.timer_done_title, timer.label))
            .setContentText(appContext.getString(R.string.timer_done_body, formatDuration(timer.totalSeconds)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        nm.notify(timer.id.hashCode(), notification)
    }
}
