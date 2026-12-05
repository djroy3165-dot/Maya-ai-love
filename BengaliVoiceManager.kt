package com.jarvisai.bengali.voice

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.jarvisai.bengali.data.ApiClient
import com.jarvisai.bengali.data.VoiceEngineMode
import com.jarvisai.bengali.data.VoiceSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

enum class VoiceGender { FEMALE, MALE, UNKNOWN }

data class DetectedAndroidVoice(
    val name: String,
    val localeTag: String,
    val gender: VoiceGender,
    val isVerifiedFemale: Boolean,
    val score: Int,
    val raw: Voice
)

class BengaliVoiceManager(
    private val context: Context,
    private val apiClient: ApiClient,
    private val scope: CoroutineScope,
    private val onSpeakingChange: (Boolean) -> Unit,
    private val onListeningChange: (Boolean) -> Unit,
    private val onVoicesUpdated: (List<DetectedAndroidVoice>) -> Unit,
    private val onNotice: (String) -> Unit
) {
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var mediaPlayer: MediaPlayer? = null
    private var tempAudioFile: File? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var cachedVoices: List<DetectedAndroidVoice> = emptyList()

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        scope.launch(Dispatchers.Main) { onSpeakingChange(true) }
                    }

                    override fun onDone(utteranceId: String?) {
                        scope.launch(Dispatchers.Main) { onSpeakingChange(false) }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        scope.launch(Dispatchers.Main) { onSpeakingChange(false) }
                    }
                })
                refreshVoices()
            }
        }
    }

    fun refreshVoices(): List<DetectedAndroidVoice> {
        val engine = tts ?: return emptyList()
        if (!ttsReady) return emptyList()

        val found = runCatching { engine.voices.orEmpty() }
            .getOrDefault(emptySet())
            .filter { voice ->
                val lang = voice.locale?.language?.lowercase(Locale.ROOT).orEmpty()
                val tag = voice.locale?.toLanguageTag()?.lowercase(Locale.ROOT).orEmpty()
                lang == "bn" || tag.startsWith("bn-") || voice.name.lowercase(Locale.ROOT).contains("bn-")
            }
            .map { voice ->
                val gender = classifyGender(voice)
                val tag = voice.locale?.toLanguageTag().orEmpty().ifBlank { "bn-IN" }
                DetectedAndroidVoice(
                    name = voice.name,
                    localeTag = tag,
                    gender = gender,
                    isVerifiedFemale = gender == VoiceGender.FEMALE,
                    score = scoreVoice(voice, gender),
                    raw = voice
                )
            }
            .sortedByDescending { it.score }

        cachedVoices = found
        scope.launch(Dispatchers.Main) { onVoicesUpdated(found) }
        return found
    }

    private fun classifyGender(voice: Voice): VoiceGender {
        val id = "${voice.name} ${voice.features?.joinToString(" ").orEmpty()}".lowercase(Locale.ROOT)
        val malePatterns = listOf("male", "bn-in-x-bnm", "bn-in-x-bnd", "bn-bd-x-bab", "bn-bd-x-bna", "pradeep", "bashkar")
        if (malePatterns.any { id.contains(it) && !id.contains("female") }) {
            return VoiceGender.MALE
        }
        val femalePatterns = listOf("female", "bn-in-x-bnf", "bn-in-x-bna", "bn-in-x-bnc", "bn-bd-x-ban", "tanishaa", "nabanita", "piya")
        if (femalePatterns.any { id.contains(it) }) {
            return VoiceGender.FEMALE
        }
        return VoiceGender.UNKNOWN
    }

    private fun scoreVoice(voice: Voice, gender: VoiceGender): Int {
        var score = when (gender) {
            VoiceGender.FEMALE -> 100
            VoiceGender.UNKNOWN -> 15
            VoiceGender.MALE -> -200
        }
        val tag = voice.locale?.toLanguageTag()?.lowercase(Locale.ROOT).orEmpty()
        if (tag == "bn-bd") score += 30
        else if (tag == "bn-in") score += 28
        if (!voice.isNetworkConnectionRequired) score += 10
        if (voice.quality >= Voice.QUALITY_HIGH) score += 10
        return score
    }

    fun resolvePreferredFemaleVoice(selectedName: String?): DetectedAndroidVoice? {
        val voices = if (cachedVoices.isNotEmpty()) cachedVoices else refreshVoices()
        if (!selectedName.isNullOrBlank()) {
            val chosen = voices.firstOrNull { it.name == selectedName && it.gender != VoiceGender.MALE }
            if (chosen != null) return chosen
        }
        return voices.firstOrNull { it.isVerifiedFemale }
    }

    fun stopSpeaking() {
        runCatching { tts?.stop() }
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        tempAudioFile?.delete()
        tempAudioFile = null
        onSpeakingChange(false)
    }

    fun previewVoice(settings: VoiceSettings) {
        speak(
            text = "হ্যালো সোনা! আমি মায়া, তোমার মিষ্টি বাংলা অ্যাসিস্ট্যান্ট। আমার এই নারী কণ্ঠটা তোমার কেমন লাগছে?",
            settings = settings,
            forceSpeak = true
        )
    }

    fun speak(text: String, settings: VoiceSettings, forceSpeak: Boolean = false) {
        if (!forceSpeak && !settings.autoSpeak) return
        val clean = text.trim().take(500)
        if (clean.isBlank()) return

        stopSpeaking()

        val femaleDeviceVoice = resolvePreferredFemaleVoice(settings.selectedDeviceVoiceName)

        when (settings.engineMode) {
            VoiceEngineMode.DEVICE_ONLY -> {
                if (femaleDeviceVoice == null) {
                    onNotice(NO_FEMALE_VOICE_MESSAGE)
                    return
                }
                speakOnDevice(clean, femaleDeviceVoice)
            }
            VoiceEngineMode.DEVICE_FIRST -> {
                if (femaleDeviceVoice != null) {
                    speakOnDevice(clean, femaleDeviceVoice)
                } else {
                    speakViaGeminiFemale(clean, settings.geminiVoice, fallbackVoice = null, notifyOnFailure = forceSpeak)
                }
            }
            VoiceEngineMode.GEMINI_ONLY -> {
                speakViaGeminiFemale(clean, settings.geminiVoice, fallbackVoice = femaleDeviceVoice, notifyOnFailure = forceSpeak)
            }
        }
    }

    private fun speakOnDevice(text: String, voice: DetectedAndroidVoice) {
        if (voice.gender == VoiceGender.MALE) {
            onNotice(NO_FEMALE_VOICE_MESSAGE)
            return
        }
        val engine = tts ?: return
        if (!ttsReady) return
        // Explicitly select the verified Bengali female voice — natural pitch (1.0f), never fake male pitch
        engine.voice = voice.raw
        engine.setPitch(1.0f)
        engine.setSpeechRate(0.98f)
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    private fun speakViaGeminiFemale(
        text: String,
        geminiVoice: String,
        fallbackVoice: DetectedAndroidVoice?,
        notifyOnFailure: Boolean
    ) {
        onSpeakingChange(true)
        scope.launch {
            val result = apiClient.synthesizeGeminiFemaleWav(text, geminiVoice)
            result.onSuccess { wavBytes ->
                withContext(Dispatchers.IO) {
                    val file = File(context.cacheDir, "jarvis_tts_${System.currentTimeMillis()}.wav")
                    file.writeBytes(wavBytes)
                    withContext(Dispatchers.Main) {
                        playWavFile(file)
                    }
                }
            }.onFailure {
                withContext(Dispatchers.Main) {
                    onSpeakingChange(false)
                    if (fallbackVoice != null && fallbackVoice.gender != VoiceGender.MALE) {
                        speakOnDevice(text, fallbackVoice)
                    } else if (notifyOnFailure) {
                        onNotice(NO_FEMALE_VOICE_MESSAGE)
                    }
                }
            }
        }
    }

    private fun playWavFile(file: File) {
        tempAudioFile?.delete()
        tempAudioFile = file
        val player = MediaPlayer()
        mediaPlayer = player
        runCatching {
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener {
                stopSpeaking()
            }
            player.setOnErrorListener { _, _, _ ->
                stopSpeaking()
                true
            }
            player.prepare()
            player.start()
            onSpeakingChange(true)
        }.onFailure {
            stopSpeaking()
        }
    }

    fun startListening(onTranscript: (String) -> Unit) {
        stopSpeaking()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onNotice("সোনা, এই ডিভাইসে স্পিচ রিকগনিশন চালু নেই। নিচে বাংলায় টাইপ করো।")
            return
        }
        stopListening()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { onListeningChange(true) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { onListeningChange(false) }
            override fun onError(error: Int) {
                onListeningChange(false)
                onNotice("সোনা, কথা স্পষ্ট শুনতে পাইনি। আবার চেষ্টা করো প্লিজ।")
            }
            override fun onResults(results: Bundle?) {
                onListeningChange(false)
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                if (!text.isNullOrBlank()) {
                    onTranscript(text)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-BD")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        recognizer.startListening(intent)
    }

    fun stopListening() {
        runCatching {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
        onListeningChange(false)
    }

    fun release() {
        stopSpeaking()
        stopListening()
        runCatching { tts?.shutdown() }
        tts = null
    }

    companion object {
        const val NO_FEMALE_VOICE_MESSAGE =
            "সোনা, তোমার ডিভাইসে কোনো বাংলা নারী কণ্ঠ (bn-IN বা bn-BD) পাওয়া যায়নি। পুরুষ কণ্ঠ এড়াতে অডিও চালু করা হয়নি। সেটিংস থেকে Gemini AI নারী কণ্ঠ বেছে নাও অথবা Android Settings > Text-to-speech > Google Speech Services থেকে বাংলা নারী ভয়েস ডাউনলোড করো।"
    }
}
