package com.jarvis.ai

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != JarvisCoreService.ACTION_UI_UPDATE) return
            val running = intent.getBooleanExtra(JarvisCoreService.EXTRA_RUNNING, false)
            val heard = intent.getStringExtra(JarvisCoreService.EXTRA_HEARD)
            val reply = intent.getStringExtra(JarvisCoreService.EXTRA_REPLY)

            val h = if (heard != null) JSONObject.quote(heard) else "null"
            val r = if (reply != null) JSONObject.quote(reply) else "null"
            webView.post {
                webView.evaluateJavascript("window.onJarvisUpdate($running, $h, $r);", null)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(Color.BLACK)

        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            webViewClient = WebViewClient()
            addJavascriptInterface(JarvisBridge(), "JarvisNative")
            loadUrl("file:///android_asset/index.html")
        }

        setContentView(webView)
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(JarvisCoreService.ACTION_UI_UPDATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
        refreshSetupStatus()
    }

    override fun onStop() {
        super.onStop()
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
    }

    private fun refreshSetupStatus() {
        if (!::webView.isInitialized) return
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val accOk = JarvisAccessibilityService.isEnabled()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batOk = pm.isIgnoringBatteryOptimizations(packageName)
        val brainOk = JarvisBrain.isModelAvailableOnDisk(this)
        val running = JarvisCoreService.isRunning

        webView.post {
            webView.evaluateJavascript(
                "window.onSetupStatus($micOk, $accOk, $batOk, $brainOk, $running);",
                null
            )
        }
    }

    private fun startJarvisWithPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 201)
            return
        }

        val intent = Intent(this, JarvisCoreService::class.java).apply {
            action = JarvisCoreService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshSetupStatus()
        if (requestCode == 201 && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startJarvisWithPermissions()
        }
    }

    inner class JarvisBridge {
        @JavascriptInterface
        fun startJarvis() = runOnUiThread { startJarvisWithPermissions() }

        @JavascriptInterface
        fun stopJarvis() = runOnUiThread {
            startService(Intent(this@MainActivity, JarvisCoreService::class.java).apply {
                action = JarvisCoreService.ACTION_STOP
            })
        }

        @JavascriptInterface
        fun openAccessibilitySettings() = runOnUiThread {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        @JavascriptInterface
        fun requestBatteryUnrestricted() = runOnUiThread {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        @JavascriptInterface
        fun downloadBrain() {
            uiScope.launch {
                val ok = JarvisBrain.downloadOfflineBrain(this@MainActivity) { pct, msg ->
                    val safe = JSONObject.quote(msg)
                    webView.post {
                        webView.evaluateJavascript("window.onBrainProgress($pct, $safe);", null)
                    }
                }
                refreshSetupStatus()
                if (ok) {
                    webView.post {
                        webView.evaluateJavascript("window.onBrainProgress(100, 'Offline AI Brain Ready (530MB)');", null)
                    }
                }
            }
        }

        @JavascriptInterface
        fun saveLoginVault(user: String, pass: String) {
            JarvisAccessibilityService.saveCredentials(this@MainActivity, user, pass)
        }

        @JavascriptInterface
        fun getSavedLoginUser(): String = JarvisAccessibilityService.getSavedUser(this@MainActivity)

        @JavascriptInterface
        fun refreshStatus() = runOnUiThread { refreshSetupStatus() }
    }
}
