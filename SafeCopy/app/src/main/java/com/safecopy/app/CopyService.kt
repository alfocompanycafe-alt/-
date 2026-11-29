package com.safecopy.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class CopyService : Service() {
    private var lastNotif = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("progress", "تقدم النسخ", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("alerts", "تنبيهات النسخ", NotificationManager.IMPORTANCE_HIGH))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val first = progressNotif("جاري التحضير…", null)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(1, first)
        }

        // عملية نسخ واحدة فقط في كل مرة
        if (intent == null || !Controller.running.compareAndSet(false, true)) {
            if (!Controller.running.get()) stopSelf()
            return START_NOT_STICKY
        }

        val job = CopyJob(
            mode = Mode.valueOf(intent.getStringExtra("mode") ?: "ALL"),
            destTree = Uri.parse(intent.getStringExtra("dest")),
            sourceTree = intent.getStringExtra("src")?.let { Uri.parse(it) },
            verifyHash = intent.getBooleanExtra("verify", false),
            minBattery = intent.getIntExtra("minBat", 15),
            resumeRun = intent.getStringExtra("run"),
            useMtp = intent.getBooleanExtra("mtp", false)
        )
        Controller.paused = false
        Controller.cancelled = false

        Thread {
            try {
                Controller.sink = { p -> updateNotif(p) }
                CopyEngine(applicationContext, job) { msg -> alertNotif(msg) }.run()
            } finally {
                Controller.sink = null
                val p = Controller.progress
                stopForeground(STOP_FOREGROUND_REMOVE)
                Controller.running.set(false)
                finalNotif(p)
                stopSelf()
            }
        }.start()
        return START_NOT_STICKY
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun progressNotif(text: String, p: Progress?): Notification {
        val b = NotificationCompat.Builder(this, "progress")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("SAFE COPY")
            .setContentText(text)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (p != null && p.total > 0) b.setProgress(p.total, p.done + p.failed, false) else b.setProgress(0, 0, true)
        return b.build()
    }

    private fun updateNotif(p: Progress) {
        val now = System.currentTimeMillis()
        if (now - lastNotif < 1000) return
        lastNotif = now
        val text = when (p.phase) {
            Phase.COPYING -> (p.done + p.failed).toString() + " / " + p.total + " • " + fmt(p.speedBps) + "/ث"
            else -> p.message.ifEmpty { "جاري العمل…" }
        }
        getSystemService(NotificationManager::class.java).notify(1, progressNotif(text, p))
    }

    private fun alertNotif(msg: String) {
        val n = NotificationCompat.Builder(this, "alerts")
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("SAFE COPY")
            .setContentText(msg)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(3, n)
    }

    private fun finalNotif(p: Progress) {
        val n = NotificationCompat.Builder(this, "alerts")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("SAFE COPY")
            .setContentText(p.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(p.message))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(2, n)
    }
}
