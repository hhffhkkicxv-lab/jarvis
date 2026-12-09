package com.jarvis.ai

import android.content.Context
import android.os.Environment
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

object JarvisBrain {

    private var llmInference: LlmInference? = null
    @Volatile
    var isModelLoaded: Boolean = false
        private set

    @Volatile
    var isDownloading: Boolean = false
        private set

    // Compact ~530MB quantized MediaPipe model URL (under 1GB)
    private const val DEFAULT_MODEL_URL =
        "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"

    fun getModelFile(context: Context): File {
        val internal = File(context.filesDir, "jarvis_brain.task")
        if (internal.exists() && internal.length() > 50_000_000L) return internal

        // Also allow manual placement in /sdcard/Download/jarvis_brain.task
        val downloads = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "jarvis_brain.task"
        )
        if (downloads.exists() && downloads.length() > 50_000_000L) return downloads

        return internal
    }

    fun isModelAvailableOnDisk(context: Context): Boolean {
        val f = getModelFile(context)
        return f.exists() && f.length() > 50_000_000L
    }

    suspend fun initIfAvailable(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (isModelLoaded && llmInference != null) return@withContext true
        val modelFile = getModelFile(context)
        if (!modelFile.exists() || modelFile.length() < 50_000_000L) return@withContext false

        return@withContext try {
            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelFile.absolutePath)
                .setMaxTokens(220)
                .build()
            llmInference = LlmInference.createFromOptions(context.applicationContext, options)
            isModelLoaded = true
            true
        } catch (_: Exception) {
            isModelLoaded = false
            false
        }
    }

    suspend fun downloadOfflineBrain(
        context: Context,
        onProgress: (Int, String) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        if (isDownloading) return@withContext false
        isDownloading = true
        val destFile = File(context.filesDir, "jarvis_brain.task")
        val tempFile = File(context.filesDir, "jarvis_brain.tmp")

        try {
            onProgress(1, "Connecting to AI repository...")
            val url = URL(DEFAULT_MODEL_URL)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 30000
            }
            conn.connect()

            val totalBytes = conn.contentLengthLong
            var downloaded = 0L
            val buffer = ByteArray(16384)

            conn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (totalBytes > 0) {
                            val pct = ((downloaded * 100) / totalBytes).toInt().coerceIn(1, 99)
                            val mb = downloaded / (1024 * 1024)
                            val totalMb = totalBytes / (1024 * 1024)
                            onProgress(pct, "Downloading AI Brain: ${mb}MB / ${totalMb}MB ($pct%)")
                        }
                    }
                }
            }

            if (destFile.exists()) destFile.delete()
            tempFile.renameTo(destFile)
            onProgress(100, "Initializing Offline Neural Core...")
            val loaded = initIfAvailable(context)
            isDownloading = false
            loaded
        } catch (e: Exception) {
            tempFile.delete()
            isDownloading = false
            onProgress(0, "Download failed: ${e.message ?: "Check internet"}")
            false
        }
    }

    suspend fun askBrain(context: Context, userQuery: String): String = withContext(Dispatchers.IO) {
        if (!isModelLoaded) {
            initIfAvailable(context)
        }

        val engine = llmInference
        if (engine != null && isModelLoaded) {
            return@withContext try {
                val prompt = "You are JARVIS, a smart, polite, concise personal AI assistant. Answer clearly in 2-3 short sentences using natural Hinglish or English matching the user: $userQuery"
                val raw = engine.generateResponse(prompt).trim()
                if (raw.isNotEmpty()) raw else fallbackSmartAnswer(userQuery)
            } catch (_: Exception) {
                fallbackSmartAnswer(userQuery)
            }
        }

        return@withContext fallbackSmartAnswer(userQuery)
    }

    private fun fallbackSmartAnswer(q: String): String {
        val lower = q.lowercase()
        return when {
            "story" in lower || "kahani" in lower ->
                "Ek raat ek young inventor ne apna khud ka offline AI banaya, jo bina internet ke poora system control karta tha. Aur aaj wo AI aapke phone mein active hai, sir."
            "caption" in lower || "shayari" in lower ->
                "Silent work, loud results. Apne rules khud likho aur har din level up karo."
            "joke" in lower || "chutkula" in lower ->
                "Teacher ne pucha: Wi-Fi aur dosti mein kya farak hai? Student bola: Wi-Fi password maangta hai, aur saccha dost hotspot!"
            "who are you" in lower || "kaun ho" in lower ->
                "Main Jarvis hoon sir, aapka personal offline AI assistant. Aap mujhe phone control, translation, typing, aur writing ke liye command de sakte hain."
            else ->
                "Offline AI Brain abhi load nahi hai sir. Setup tab se 1-tap mein 530MB ka AI Brain download kar lijiye, phir main har sawaal aur writing offline kar paunga."
        }
    }

    // --- Offline On-Device Translator (ML Kit) ---
    fun resolveLanguageCode(langName: String): String {
        val l = langName.lowercase().trim()
        return when {
            "hindi" in l -> TranslateLanguage.HINDI
            "japanese" in l || "japani" in l -> TranslateLanguage.JAPANESE
            "spanish" in l -> TranslateLanguage.SPANISH
            "french" in l -> TranslateLanguage.FRENCH
            "german" in l -> TranslateLanguage.GERMAN
            "korean" in l -> TranslateLanguage.KOREAN
            "arabic" in l -> TranslateLanguage.ARABIC
            "russian" in l -> TranslateLanguage.RUSSIAN
            "bengali" in l -> TranslateLanguage.BENGALI
            "tamil" in l -> TranslateLanguage.TAMIL
            "telugu" in l -> TranslateLanguage.TELUGU
            "marathi" in l -> TranslateLanguage.MARATHI
            "gujarati" in l -> TranslateLanguage.GUJARATI
            "urdu" in l -> TranslateLanguage.URDU
            else -> TranslateLanguage.ENGLISH
        }
    }

    suspend fun translateOffline(
        text: String,
        sourceLang: String = TranslateLanguage.ENGLISH,
        targetLang: String = TranslateLanguage.HINDI
    ): String = suspendCancellableCoroutine { cont ->
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceLang)
            .setTargetLanguage(targetLang)
            .build()
        val translator = Translation.getClient(options)
        val conditions = DownloadConditions.Builder().build()

        translator.downloadModelIfNeeded(conditions)
            .addOnSuccessListener {
                translator.translate(text)
                    .addOnSuccessListener { translated ->
                        translator.close()
                        if (cont.isActive) cont.resume(translated)
                    }
                    .addOnFailureListener {
                        translator.close()
                        if (cont.isActive) cont.resume(text)
                    }
            }
            .addOnFailureListener {
                translator.close()
                if (cont.isActive) cont.resume(text)
            }
    }
}
