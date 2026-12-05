package com.pomodoro.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat

class PomodoroService : Service() {

    companion object {
        const val CHANNEL_TIMER = "pomodoro_timer_channel"
        const val CHANNEL_ALERT = "pomodoro_alert_channel"
        const val NOTIF_ID = 101
        const val ALERT_NOTIF_ID = 102

        const val ACTION_START = "com.pomodoro.app.START"
        const val ACTION_STOP = "com.pomodoro.app.STOP"
        const val ACTION_TICK = "com.pomodoro.app.TICK"

        const val EXTRA_SECONDS = "seconds"
        const val EXTRA_LABEL = "label"
        const val EXTRA_FINISHED = "finished"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var endTimeMs: Long = 0L
    private var currentLabel: String = "Enfoque"
    private var isRunning = false
    private var wakeLock: PowerManager.WakeLock? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            val remainingSec = ((endTimeMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
            updateNotification(remainingSec)
            sendTickBroadcast(remainingSec, remainingSec <= 0)

            if (remainingSec <= 0) {
                isRunning = false
                sendCompletionAlert()
                stopSelfClean()
            } else {
                handler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val seconds = intent.getIntExtra(EXTRA_SECONDS, 1500)
                currentLabel = intent.getStringExtra(EXTRA_LABEL) ?: "Enfoque"
                endTimeMs = System.currentTimeMillis() + seconds * 1000L
                isRunning = true

                acquireWakeLock(seconds)
                val notif = buildTimerNotification(seconds)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                } else {
                    startForeground(NOTIF_ID, notif)
                }

                handler.removeCallbacks(tickRunnable)
                handler.post(tickRunnable)
            }
            ACTION_STOP -> {
                stopSelfClean()
            }
        }
        return START_NOT_STICKY
    }

    private fun acquireWakeLock(seconds: Int) {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PomodoroFocus::TimerLock")
            wakeLock?.acquire((seconds + 10) * 1000L)
        } catch (_: Exception) {}
    }

    private fun stopSelfClean() {
        isRunning = false
        handler.removeCallbacks(tickRunnable)
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {}
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun sendTickBroadcast(secondsLeft: Int, finished: Boolean) {
        val intent = Intent(ACTION_TICK).apply {
            setPackage(packageName)
            putExtra(EXTRA_SECONDS, secondsLeft)
            putExtra(EXTRA_FINISHED, finished)
        }
        sendBroadcast(intent)
    }

    private fun updateNotification(secondsLeft: Int) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildTimerNotification(secondsLeft))
    }

    private fun buildTimerNotification(secondsLeft: Int): Notification {
        val min = secondsLeft / 60
        val sec = secondsLeft % 60
        val formatted = String.format("%02d:%02d", min, sec)

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingOpen = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_TIMER)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("$formatted — Pomodoro Focus")
            .setContentText(currentLabel)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingOpen)
            .setSilent(true)
            .build()
    }

    private fun sendCompletionAlert() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingOpen = PendingIntent.getActivity(
            this, 1, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val alert = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("¡Tiempo completado!")
            .setContentText("Finalizó: $currentLabel")
            .setAutoCancel(true)
            .setSound(soundUri)
            .setVibrate(longArrayOf(0, 300, 150, 300))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingOpen)
            .build()
        nm.notify(ALERT_NOTIF_ID, alert)
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val timerChannel = NotificationChannel(
                CHANNEL_TIMER,
                "Temporizador activo",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setSound(null, null)
            }
            val alertChannel = NotificationChannel(
                CHANNEL_ALERT,
                "Avisos de fin de Pomodoro",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(timerChannel)
            nm.createNotificationChannel(alertChannel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacks(tickRunnable)
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {}
        super.onDestroy()
    }
}
