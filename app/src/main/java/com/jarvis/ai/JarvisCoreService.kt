package com.jarvis.ai

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import com.google.mlkit.nl.translate.TranslateLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class JarvisCoreService : Service() {

    companion object {
        const val ACTION_START = "com.jarvis.ai.START"
        const val ACTION_STOP = "com.jarvis.ai.STOP"
        const val ACTION_UI_UPDATE = "com.jarvis.ai.UI_UPDATE"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_HEARD = "heard"
        const val EXTRA_REPLY = "reply"

        var isRunning = false
        private const val CHANNEL_ID = "jarvis_core_channel"
        private const val NOTIF_ID = 2001
    }

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var isSpeaking = false
    private var isConversationUnlocked = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val wakeWords = listOf("jarvis", "जार्विस", "jervis", "jarvish")

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        initTts()
        serviceScope.launch {
            JarvisBrain.initIfAvailable(this@JarvisCoreService)
        }
    }

    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("en", "IN"))
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.setLanguage(Locale.US)
                }
                tts?.setSpeechRate(1.02f)
                tts?.setPitch(0.95f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { isSpeaking = true }
                    override fun onDone(utteranceId: String?) {
                        isSpeaking = false
                        if (isRunning) mainHandler.postDelayed({ startListeningCycle() }, 200)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        isSpeaking = false
                        if (isRunning) mainHandler.postDelayed({ startListeningCycle() }, 200)
                    }
                })
                isTtsReady = true
            }
        }
    }

    private fun speak(text: String) {
        broadcastUpdate(null, text)
        if (!isTtsReady) return
        mainHandler.post {
            isSpeaking = true
            try { speechRecognizer?.stopListening() } catch (_: Exception) {}
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_utt")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCleanly()
            return START_NOT_STICKY
        }

        if (!isRunning) {
            isRunning = true
            val notif = buildNotification("Online in background — say \"Jarvis\"")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            setupRecognizer()
            speak("Jarvis online sir. Bataiye kya karna hai?")
        }

        return START_STICKY
    }

    // Revive service automatically even if user swipes app from recents
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (isRunning) {
            val restartIntent = Intent(applicationContext, JarvisCoreService::class.java).apply {
                action = ACTION_START
            }
            val pending = PendingIntent.getService(
                applicationContext, 1, restartIntent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarm = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarm.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 800, pending)
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun setupRecognizer() {
        mainHandler.post {
            speechRecognizer?.destroy()
            if (!SpeechRecognizer.isRecognitionAvailable(this)) return@post

            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    if (isRunning && !isSpeaking) {
                        mainHandler.postDelayed({ startListeningCycle() }, 300)
                    }
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!matches.isNullOrEmpty()) {
                        processVoiceInput(matches)
                    }
                    if (isRunning && !isSpeaking) {
                        mainHandler.postDelayed({ startListeningCycle() }, 200)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!partial.isNullOrBlank()) broadcastUpdate(partial, null)
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            startListeningCycle()
        }
    }

    private fun startListeningCycle() {
        if (!isRunning || isSpeaking) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            mainHandler.postDelayed({ startListeningCycle() }, 600)
        }
    }

    private fun processVoiceInput(matches: List<String>) {
        var spoken = matches[0]
        var foundWake: String? = null

        for (candidate in matches) {
            val lower = candidate.lowercase().trim()
            val w = wakeWords.firstOrNull { lower.contains(it) }
            if (w != null) {
                spoken = candidate
                foundWake = w
                break
            }
        }

        if (!isConversationUnlocked && foundWake == null) {
            broadcastUpdate(spoken, null)
            return
        }

        broadcastUpdate(spoken, null)
        val lower = spoken.lowercase().trim()
        val cmd = if (foundWake != null) lower.substringAfter(foundWake).trim() else lower

        // 1. Pure Greeting when user calls "Jarvis"
        if (cmd.isEmpty() || cmd in listOf("hello", "hi", "hey", "suno", "sun", "are you there")) {
            val greetings = listOf(
                "Ji sir, sun raha hoon. Bataiye kya karna hai?",
                "Yes sir, Jarvis at your service.",
                "Haanji sir, boliye kya order hai?"
            )
            speak(greetings.random())
            return
        }

        // 2. Lock / Unlock Continuous Mode
        if ("lock" in cmd && "unlock" !in cmd) {
            isConversationUnlocked = true
            speak("Continuous mode active sir. Ab seedha command dijiye.")
            return
        }
        if ("unlock" in cmd) {
            isConversationUnlocked = false
            speak("Wake word mode wapas on kar diya hai sir.")
            return
        }

        // 3. Chat Translation: Read incoming screen message & translate
        if (containsAny(cmd, "kya likha hai", "read message", "translate screen", "saamne wale ne", "translate chat")) {
            val acc = JarvisAccessibilityService.instance
            if (acc == null) {
                speak("Sir, screen padhne ke liye pehle Jarvis Accessibility permission on kijiye.")
                return
            }
            val screenText = acc.readScreenMessages()
            if (screenText.isEmpty()) {
                speak("Screen par koi readable message nahi mila sir.")
                return
            }
            serviceScope.launch {
                val translated = JarvisBrain.translateOffline(
                    screenText,
                    TranslateLanguage.ENGLISH,
                    TranslateLanguage.HINDI
                )
                speak("Message mein likha hai: $translated")
            }
            return
        }

        // 4. Translate & Type in Another Language (e.g., "Japanese mein likho tum kaise ho")
        if ("mein likho" in cmd || "me likho" in cmd || "translate and type" in cmd) {
            val parts = if ("mein likho" in cmd) cmd.split("mein likho", limit = 2)
            else if ("me likho" in cmd) cmd.split("me likho", limit = 2)
            else cmd.split("translate and type", limit = 2)

            val langPart = parts.getOrNull(0)?.trim() ?: "english"
            val msgPart = parts.getOrNull(1)?.trim() ?: ""
            if (msgPart.isNotEmpty()) {
                val targetCode = JarvisBrain.resolveLanguageCode(langPart)
                serviceScope.launch {
                    val translated = JarvisBrain.translateOffline(msgPart, TranslateLanguage.HINDI, targetCode)
                    val typed = JarvisAccessibilityService.instance?.typeTextIntoFocusedField(translated) == true
                    if (typed) {
                        speak("Type kar diya hai sir.")
                    } else {
                        copyToClipboard(translated)
                        speak("Translate karke clipboard par copy kar diya hai: $translated")
                    }
                }
                return
            }
        }

        // 5. Direct In-App Voice Typing ("type ..." / "likho ...")
        if (cmd.startsWith("type ") || cmd.startsWith("likho ") || cmd.startsWith("write ")) {
            val textToType = cmd.substringAfter(" ").trim()
            if (textToType.isNotEmpty()) {
                val typed = JarvisAccessibilityService.instance?.typeTextIntoFocusedField(textToType) == true
                if (typed) {
                    speak("Likha gaya sir.")
                } else {
                    copyToClipboard(textToType)
                    speak("Input box focus mein nahi tha, clipboard par copy kar diya hai.")
                }
                return
            }
        }

        // 6. Auto-Login ("login karo" / "fill password")
        if (containsAny(cmd, "login karo", "auto login", "fill login", "id password")) {
            val ok = JarvisAccessibilityService.instance?.performAutoLogin(this) == true
            if (ok) {
                speak("Login details fill kar di hain sir.")
            } else {
                speak("Is screen par login box nahi mila ya vault khali hai sir.")
            }
            return
        }

        // 7. Clear App Cache ("WhatsApp ka clear cache karo")
        if (containsAny(cmd, "clear cache", "cache clear", "cache saaf")) {
            val appQuery = cmd.replace("clear cache", "").replace("cache clear", "")
                .replace("cache saaf", "").replace("ka", "").replace("karo", "").trim()
            val pkg = findInstalledAppPackage(appQuery)
            if (pkg != null) {
                JarvisAccessibilityService.instance?.triggerAutoClearCacheSequence()
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
                speak("$appQuery ki settings khol kar cache clear kar raha hoon sir.")
            } else {
                speak("Kaunse app ka cache clear karna hai sir? Naam saaf boliye.")
            }
            return
        }

        // 8. Wi-Fi Reset & Private DNS Settings
        if (containsAny(cmd, "reset wifi", "wifi reset", "network reset", "internet reset")) {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            } else {
                Intent(Settings.ACTION_WIFI_SETTINGS)
            }.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            startActivity(intent)
            speak("Internet panel khol diya hai sir, yahan se Wi-Fi toggle ya reset kar sakte hain.")
            return
        }

        if (containsAny(cmd, "dns", "private dns")) {
            copyToClipboard("dns.google")
            val intent = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            speak("Network settings khol di hain aur dns.google clipboard par copy kar diya hai sir.")
            return
        }

        // 9. Hardware & System Controls (Torch, Volume, Battery, Time, Alarm, Navigation)
        if (containsAny(cmd, "torch", "flashlight", "light")) {
            val turnOn = !containsAny(cmd, "off", "band")
            toggleFlashlight(turnOn)
            speak(if (turnOn) "Flashlight on kar di hai sir." else "Flashlight off kar di hai sir.")
            return
        }

        if (containsAny(cmd, "volume full", "full volume", "awaz full", "aawaz full")) {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
            speak("Media volume full kar di hai sir.")
            return
        }

        if (containsAny(cmd, "mute", "silent", "chup")) {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            speak("Phone mute kar diya hai sir.")
            return
        }

        if (containsAny(cmd, "battery", "charge")) {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            speak("Sir, abhi battery $pct percent hai.")
            return
        }

        if (containsAny(cmd, "time", "samay", "kitne baje")) {
            val timeStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            speak("Abhi $timeStr ho rahe hain sir.")
            return
        }

        if (containsAny(cmd, "alarm")) {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            speak("Alarm setup khol raha hoon sir.")
            return
        }

        // Screen Navigation
        if (containsAny(cmd, "home screen", "go home", "home jao")) {
            JarvisAccessibilityService.instance?.performHome()
            speak("Home screen par aa gaye sir.")
            return
        }
        if (containsAny(cmd, "go back", "back jao", "piche jao")) {
            JarvisAccessibilityService.instance?.performBack()
            speak("Back.")
            return
        }
        if (containsAny(cmd, "screenshot")) {
            JarvisAccessibilityService.instance?.performScreenshot()
            speak("Screenshot le liya sir.")
            return
        }
        if (containsAny(cmd, "scroll down", "niche scroll", "neeche scroll")) {
            JarvisAccessibilityService.instance?.performScroll(true)
            speak("Scrolled down.")
            return
        }
        if (containsAny(cmd, "scroll up", "upar scroll")) {
            JarvisAccessibilityService.instance?.performScroll(false)
            speak("Scrolled up.")
            return
        }

        // 10. Open Settings or Any Installed App ("YouTube kholo", "Settings kholo", "ibisPaint kholo")
        if (cmd.endsWith("kholo") || cmd.startsWith("open ")) {
            val targetName = cmd.removePrefix("open ").removeSuffix("kholo").trim()
            if ("setting" in targetName) {
                startActivity(Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                speak("Settings khol raha hoon sir.")
                return
            }
            val pkg = findInstalledAppPackage(targetName)
            if (pkg != null) {
                val launch = packageManager.getLaunchIntentForPackage(pkg)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launch)
                    speak("$targetName khol raha hoon sir.")
                    return
                }
            }
        }

        // 11. Everything else -> Offline AI Brain (Questions, Writing, Ideas)
        serviceScope.launch {
            val aiAnswer = JarvisBrain.askBrain(this@JarvisCoreService, cmd)
            speak(aiAnswer)
        }
    }

    private fun findInstalledAppPackage(query: String): String? {
        if (query.isBlank()) return null
        val q = query.lowercase().trim()
        val pm = packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        for (app in apps) {
            val label = pm.getApplicationLabel(app).toString().lowercase()
            if (label == q || label.contains(q)) {
                return app.packageName
            }
        }
        return null
    }

    private fun toggleFlashlight(state: Boolean) {
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull() ?: return
            cm.setTorchMode(id, state)
        } catch (_: Exception) {}
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Jarvis", text))
    }

    private fun containsAny(text: String, vararg keys: String): Boolean = keys.any { text.contains(it) }

    private fun broadcastUpdate(heard: String?, reply: String?) {
        val intent = Intent(ACTION_UI_UPDATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_RUNNING, isRunning)
            if (heard != null) putExtra(EXTRA_HEARD, heard)
            if (reply != null) putExtra(EXTRA_REPLY, reply)
        }
        sendBroadcast(intent)
    }

    private fun stopCleanly() {
        isRunning = false
        isSpeaking = false
        mainHandler.removeCallbacksAndMessages(null)
        speechRecognizer?.stopListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
        tts?.stop()
        broadcastUpdate("—", "Jarvis offline.")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Jarvis Core Service", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("J.A.R.V.I.S. Active")
            .setContentText(text)
            .setSmallIcon(R.drawable.app_logo)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
