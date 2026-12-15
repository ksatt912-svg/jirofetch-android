package com.jirofetch.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.jirofetch.app.MainActivity
import com.jirofetch.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JiroFetch::DownloadLock")?.apply {
            setReferenceCounted(false)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification("Starting download…", null))
        if (wakeLock?.isHeld == false) {
            runCatching { wakeLock?.acquire(30 * 60 * 1000L) }
        }
        if (monitorJob == null) {
            monitorJob = serviceScope.launch {
                DownloadRepository.tasks.collectLatest { tasks ->
                    val active = tasks.filter {
                        it.state == TaskState.QUEUED ||
                            it.state == TaskState.DOWNLOADING ||
                            it.state == TaskState.MUXING
                    }
                    if (active.isEmpty()) {
                        delay(400L)
                        val stillActive = DownloadRepository.tasks.value.any {
                            it.state == TaskState.QUEUED ||
                                it.state == TaskState.DOWNLOADING ||
                                it.state == TaskState.MUXING
                        }
                        if (!stillActive) {
                            releaseWakeLock()
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    } else {
                        val lead = active.first()
                        val pct = if (lead.totalBytes > 0L) (lead.progressFraction * 100f).toInt() else null
                        val status = when (lead.state) {
                            TaskState.MUXING -> "Muxing audio & video… (${lead.title})"
                            TaskState.QUEUED -> "Queued: ${lead.title}"
                            else -> {
                                val mbSec = lead.speedBytesPerSec / (1024f * 1024f)
                                if (pct != null) {
                                    "${lead.title} · $pct% (${String.format("%.1f", mbSec)} MB/s)"
                                } else {
                                    lead.title
                                }
                            }
                        }
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.notify(NOTIFICATION_ID, buildNotification(status, pct))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            runCatching { wakeLock?.release() }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JiroFetch Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows parallel chunk download & A/V mux progress"
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String, progressPct: Int?): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("JiroFetch")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                if (progressPct != null) {
                    setProgress(100, progressPct, false)
                } else {
                    setProgress(0, 0, true)
                }
            }
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "jirofetch_downloads"
        private const val NOTIFICATION_ID = 9001
    }
}
