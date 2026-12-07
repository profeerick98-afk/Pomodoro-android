package com.pomodoro.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    private val tickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                PomodoroService.ACTION_TICK -> {
                    val secondsLeft = intent.getIntExtra(PomodoroService.EXTRA_SECONDS, 0)
                    val finished = intent.getBooleanExtra(PomodoroService.EXTRA_FINISHED, false)
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "if (window.onAndroidTick) window.onAndroidTick($secondsLeft, $finished);",
                            null
                        )
                    }
                }
                PomodoroService.ACTION_CONTROL -> {
                    val control = intent.getStringExtra(PomodoroService.EXTRA_CONTROL) ?: ""
                    val secondsLeft = intent.getIntExtra(PomodoroService.EXTRA_SECONDS, 0)
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "if (window.onAndroidControl) window.onAndroidControl('$control', $secondsLeft);",
                            null
                        )
                    }
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNotificationPermissionIfNeeded()

        webView = WebView(this)
        setContentView(webView)

        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = true

        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.loadUrl("file:///android_asset/index.html")

        val filter = IntentFilter().apply {
            addAction(PomodoroService.ACTION_TICK)
            addAction(PomodoroService.ACTION_CONTROL)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(tickReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(tickReceiver, filter)
        }
    }

    override fun onResume() {
        super.onResume()
        webView.evaluateJavascript(
            "if (window.syncTimerFromClock) window.syncTimerFromClock();",
            null
        )
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(tickReceiver)
        } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun startService(seconds: Int, label: String, alarmMode: String) {
            val intent = Intent(this@MainActivity, PomodoroService::class.java).apply {
                action = PomodoroService.ACTION_START
                putExtra(PomodoroService.EXTRA_SECONDS, seconds)
                putExtra(PomodoroService.EXTRA_LABEL, label)
                putExtra(PomodoroService.EXTRA_ALARM_MODE, alarmMode)
            }
            ContextCompat.startForegroundService(this@MainActivity, intent)
        }

        @JavascriptInterface
        fun stopService() {
            val intent = Intent(this@MainActivity, PomodoroService::class.java).apply {
                action = PomodoroService.ACTION_STOP
            }
            startService(intent)
        }

        @JavascriptInterface
        fun stopAlarm() {
            val intent = Intent(this@MainActivity, PomodoroService::class.java).apply {
                action = PomodoroService.ACTION_STOP_ALARM
            }
            startService(intent)
        }
    }
}
