package com.postcog.yue2.lab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * A foreground service held while a model transfer or a generation runs, so Android keeps the app
 * (and the engine process it is bound to) alive with the screen off. It does no work itself; it
 * shows the job's progress and holds a partial wake lock until the job ends.
 */
class KeepAliveService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val jobs = (application as LabApp).jobs
        if (intent?.action == PAUSE) jobs.pauseGeneration()
        val n = notification(this, jobs)
        val type = if (jobs.generationRunning && Build.VERSION.SDK_INT >= 35) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, type) else startForeground(ID, n)
        if (wake == null) {
            wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yue2:job").apply { acquire(6 * 60 * 60 * 1000L) }
        }
        if (!jobs.keepAlive) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wake?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "jobs"
        private const val PAUSE = "pause"

        fun start(context: Context, jobs: Jobs) {
            try {
                context.startForegroundService(Intent(context, KeepAliveService::class.java))
            } catch (e: Exception) {
                (context.applicationContext as LabApp).store.diagnostics.warn(
                    "keep_alive", "could not start the foreground service; the job runs only while the app is open",
                    mapOf("error" to e.toString()),
                )
            }
        }

        fun update(context: Context, jobs: Jobs) {
            if (!jobs.keepAlive) return
            context.getSystemService(NotificationManager::class.java).notify(ID, notification(context, jobs))
        }

        fun stopIfIdle(context: Context, jobs: Jobs) {
            if (!jobs.keepAlive) context.stopService(Intent(context, KeepAliveService::class.java))
        }

        private fun notification(context: Context, jobs: Jobs): Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Running jobs", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("YuE2 Lab")
                .setContentText(jobs.statusLine())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .apply {
                    val g = jobs.generation
                    if (jobs.generationRunning && g?.pausable == true && !g.paused) addAction(Notification.Action.Builder(null, "Pause",
                        PendingIntent.getService(context, 1, Intent(context, KeepAliveService::class.java).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE)).build())
                }
                .build()
        }
    }
}
