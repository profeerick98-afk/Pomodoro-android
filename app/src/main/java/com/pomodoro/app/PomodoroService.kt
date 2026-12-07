package com.pomodoro.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat

class PomodoroService : Service() {

    companion object {
        const val CHANNEL_TIMER = "pomodoro_timer_channel"
        const val CHANNEL_ALERT = "pomodoro_alert_channel"
        const val NOTIF_ID = 101
        const val ALERT_NOTIF_ID = 102

        const val ACTION_START = "com.pomodoro.app.START"
        const val ACTION_PAUSE = "com.pomodoro.app.PAUSE"
        const val ACTION_RESUME = "com.pomodoro.app.RESUME"
        const val ACTION_SKIP = "com.pomodoro.app.SKIP"
        const val ACTION_STOP = "com.pomodoro.app.STOP"
        const val ACTION_STOP_ALARM = "com.pomodoro.app.STOP_ALARM"

        const val ACTION_TICK = "com.pomodoro.app.TICK"
        const val ACTION_CONTROL = "com.pomodoro.app.CONTROL"

        const val EXTRA_SECONDS = "seconds"
        const val EXTRA_LABEL = "label"
        const val EXTRA_ALARM_MODE = "alarmMode"
        const val EXTRA_FINISHED = "finished"
        const val EXTRA_CONTROL = "control"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var endTimeMs: Long = 0L
    private var pausedSecondsLeft: Int = 0
    private var currentLabel: String = "Enfoque"
    private var alarmMode: String = "short"
    private var isRunning = false
    private var isPaused = false
    private var isAlarmPlaying = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaPlayer: MediaPlayer? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isRunning || isPaused) return
            val remainingSec = ((endTimeMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
            updateNotification(remainingSec)
            sendTickBroadcast(remainingSec, remainingSec <= 0)

            if (remainingSec <= 0) {
                isRunning = false
                isPaused = false
                isAlarmPlaying = (alarmMode == "continuous")
                sendCompletionAlert()
                stopForegroundOnly()
                if (!isAlarmPlaying) {
                    stopSelf()
                }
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
                isAlarmPlaying = false
                stopAlarmMedia()
                val seconds = intent.getIntExtra(EXTRA_SECONDS, 1500)
                currentLabel = intent.getStringExtra(EXTRA_LABEL) ?: "Enfoque"
                alarmMode = intent.getStringExtra(EXTRA_ALARM_MODE) ?: "short"
                endTimeMs = System.currentTimeMillis() + seconds * 1000L
                pausedSecondsLeft = seconds
                isRunning = true
                isPaused = false

                acquireWakeLock(seconds)
                startForegroundCompat(buildTimerNotification(seconds, false))
                handler.removeCallbacks(tickRunnable)
                handler.post(tickRunnable)
            }
            ACTION_PAUSE -> {
                if (isRunning && !isPaused) {
                    pausedSecondsLeft = ((endTimeMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
                    isPaused = true
                    handler.removeCallbacks(tickRunnable)
                    releaseWakeLock()
                    updateNotification(pausedSecondsLeft)
                    sendControlBroadcast("pause", pausedSecondsLeft)
                }
            }
            ACTION_RESUME -> {
                if (isRunning && isPaused) {
                    endTimeMs = System.currentTimeMillis() + pausedSecondsLeft * 1000L
                    isPaused = false
                    acquireWakeLock(pausedSecondsLeft)
                    sendControlBroadcast("resume", pausedSecondsLeft)
                    handler.removeCallbacks(tickRunnable)
                    handler.post(tickRunnable)
                }
            }
            ACTION_SKIP -> {
                isAlarmPlaying = false
                stopAlarmMedia()
                sendControlBroadcast("skip", 0)
                stopSelfClean()
            }
            ACTION_STOP -> {
                isRunning = false
                isPaused = false
                stopForegroundOnly()
                if (!isAlarmPlaying) {
                    stopSelf()
                }
            }
            ACTION_STOP_ALARM -> {
                isAlarmPlaying = false
                stopAlarmMedia()
                sendControlBroadcast("stopAlarm", 0)
                if (!isRunning) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun acquireWakeLock(seconds: Int) {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PomodoroFocus::TimerLock")
            wakeLock?.acquire((seconds + 10) * 1000L)
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {}
    }

    private fun stopForegroundOnly() {
        handler.removeCallbacks(tickRunnable)
        releaseWakeLock()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun stopSelfClean() {
        isRunning = false
        isPaused = false
        stopForegroundOnly()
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

    private fun sendControlBroadcast(control: String, secondsLeft: Int) {
        val intent = Intent(ACTION_CONTROL).apply {
            setPackage(packageName)
            putExtra(EXTRA_CONTROL, control)
            putExtra(EXTRA_SECONDS, secondsLeft)
        }
        sendBroadcast(intent)
    }

    private fun updateNotification(secondsLeft: Int) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildTimerNotification(secondsLeft, isPaused))
    }

    private fun servicePendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, PomodoroService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this, reqCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildTimerNotification(secondsLeft: Int, paused: Boolean): Notification {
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

        val title = if (paused) "En pausa ($formatted) — Pomodoro Focus" else "$formatted — Pomodoro Focus"
        val builder = NotificationCompat.Builder(this, CHANNEL_TIMER)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(currentLabel)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingOpen)
            .setSilent(true)

        if (paused) {
            builder.addAction(
                android.R.drawable.ic_media_play,
                "Reanudar",
                servicePendingIntent(ACTION_RESUME, 11)
            )
        } else {
            builder.addAction(
                android.R.drawable.ic_media_pause,
                "Pausar",
                servicePendingIntent(ACTION_PAUSE, 12)
            )
        }

        builder.addAction(
            android.R.drawable.ic_media_next,
            "Saltar",
            servicePendingIntent(ACTION_SKIP, 13)
        )

        return builder.build()
    }

    private fun getVibrator(): Vibrator {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }

    private fun triggerVibration(strong: Boolean, repeat: Boolean) {
        try {
            val v = getVibrator()
            val pattern = if (strong) {
                longArrayOf(0, 600, 250, 600, 250, 600)
            } else {
                longArrayOf(0, 300, 150, 300)
            }
            val repeatIdx = if (repeat) 0 else -1
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(pattern, repeatIdx))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(pattern, repeatIdx)
            }
        } catch (_: Exception) {}
    }

    private fun playBundledAlarm(loop: Boolean) {
        try {
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                val afd = resources.openRawResourceFd(R.raw.alarm)
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                isLooping = loop
                setOnCompletionListener { mp ->
                    if (!loop) {
                        try { mp.release() } catch (_: Exception) {}
                        if (mediaPlayer === mp) mediaPlayer = null
                    }
                }
                prepare()
                start()
            }
        } catch (_: Exception) {}
    }

    private fun stopAlarmMedia() {
        try {
            mediaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (_: Exception) {}
        mediaPlayer = null
        try {
            getVibrator().cancel()
        } catch (_: Exception) {}
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(ALERT_NOTIF_ID)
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

        val builder = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("¡Tiempo completado!")
            .setContentText("Finalizó: $currentLabel")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingOpen)

        when (alarmMode) {
            "vibrate" -> {
                builder.setAutoCancel(true).setSilent(true)
                triggerVibration(strong = true, repeat = false)
            }
            "continuous" -> {
                builder.setOngoing(true)
                    .setSilent(true)
                    .addAction(
                        android.R.drawable.ic_menu_close_clear_cancel,
                        "Detener alarma",
                        servicePendingIntent(ACTION_STOP_ALARM, 14)
                    )
                triggerVibration(strong = true, repeat = true)
                playBundledAlarm(loop = true)
            }
            else -> {
                builder.setAutoCancel(true).setSilent(true)
                triggerVibration(strong = false, repeat = false)
                playBundledAlarm(loop = false)
            }
        }

        nm.notify(ALERT_NOTIF_ID, builder.build())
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
            ).apply {
                setSound(null, null)
            }
            nm.createNotificationChannel(timerChannel)
            nm.createNotificationChannel(alertChannel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        isPaused = false
        isAlarmPlaying = false
        handler.removeCallbacks(tickRunnable)
        releaseWakeLock()
        stopAlarmMedia()
        super.onDestroy()
    }
}
