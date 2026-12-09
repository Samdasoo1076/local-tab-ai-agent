package kr.leejimin.localaiagent.platform

import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kr.leejimin.localaiagent.core.Json
import kr.leejimin.localaiagent.core.ThinkBlocks
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID

/** Korean TTS for reading answers aloud. */
class Speaker(context: Context) {

    private var engine: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    private var onDone: (() -> Unit)? = null

    init {
        engine = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                runCatching { engine?.language = Locale.KOREAN }
                engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        onDone?.invoke()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        onDone?.invoke()
                    }
                })
                pending?.let { text ->
                    pending = null
                    speak(text)
                }
            }
        }
    }

    fun isReady(): Boolean = ready

    fun speak(text: String, onFinished: (() -> Unit)? = null) {
        val clean = ThinkBlocks.strip(text).replace(Regex("[*#`>]"), "").trim().take(6_000)
        if (clean.isBlank()) return
        onDone = onFinished
        if (!ready) {
            pending = clean
            return
        }
        engine?.stop()
        engine?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "tab-agent-" + UUID.randomUUID())
    }

    fun stop() {
        pending = null
        onDone = null
        runCatching { engine?.stop() }
    }

    fun shutdown() {
        runCatching { engine?.stop() }
        runCatching { engine?.shutdown() }
        engine = null
        ready = false
    }
}

/** Android SpeechRecognizer (ko-KR) — the default STT path. */
class VoiceInput(private val context: Context) {

    private var recognizer: SpeechRecognizer? = null
    private var onResult: ((String?, String?) -> Unit)? = null

    fun start(listener: (text: String?, error: String?) -> Unit) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener(null, "이 기기에서 음성 인식을 쓸 수 없어요.")
            return
        }
        stop()
        onResult = listener
        val created = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = created
        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit

            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                finish(text, if (text.isNullOrBlank()) "음성을 알아듣지 못했어요." else null)
            }

            override fun onError(error: Int) {
                finish(null, recognizeError(error))
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching { created.startListening(intent) }.onFailure { finish(null, it.message) }
    }

    private fun finish(text: String?, error: String?) {
        val callback = onResult
        onResult = null
        stop()
        callback?.invoke(text, error)
    }

    fun stop() {
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun recognizeError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "마이크 오류가 났어요."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "마이크 권한이 필요해요."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "음성 인식 서버 연결이 안 됩니다."
        SpeechRecognizer.ERROR_NO_MATCH -> "말을 알아듣지 못했어요. 다시 말해 주세요."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "음성 인식이 사용 중이에요."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "소리가 들리지 않았어요."
        else -> "음성 인식 오류 ($code)"
    }
}

/**
 * Records m4a with MediaRecorder and transcribes it with Groq Whisper
 * (`whisper-large-v3-turbo`) when the user prefers Groq STT.
 */
class WhisperRecorder(private val context: Context, private val prefs: Prefs) {

    private var recorder: MediaRecorder? = null
    private var file: File? = null

    @Suppress("DEPRECATION")
    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()

    fun start(): Boolean {
        val key = prefs.groqKey
        if (key.isBlank()) throw IllegalStateException("Groq Whisper를 쓰려면 Groq API 키가 필요해요.")
        val target = File(context.cacheDir, "voice-" + System.currentTimeMillis() + ".m4a")
        file = target
        val created = newRecorder()
        recorder = created
        created.setAudioSource(MediaRecorder.AudioSource.MIC)
        created.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        created.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        created.setAudioEncodingBitRate(64_000)
        created.setAudioSamplingRate(44_100)
        created.setOutputFile(target.absolutePath)
        created.prepare()
        created.start()
        return true
    }

    fun stopAndTranscribe(): String {
        val created = recorder ?: throw IllegalStateException("녹음이 시작되지 않았어요.")
        recorder = null
        runCatching { created.stop() }
        runCatching { created.release() }
        val target = file ?: throw IllegalStateException("녹음 파일이 없어요.")
        try {
            return transcribe(target)
        } finally {
            runCatching { target.delete() }
            file = null
        }
    }

    fun cancel() {
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null
        file?.let { runCatching { it.delete() } }
        file = null
    }

    private fun transcribe(target: File): String {
        val key = prefs.groqKey
        val boundary = "----TabAgent" + System.currentTimeMillis()
        val connection = (URL("https://api.groq.com/openai/v1/audio/transcriptions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        try {
            connection.outputStream.use { output ->
                fun field(name: String, value: String) {
                    output.write(("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n").toByteArray())
                }
                field("model", "whisper-large-v3-turbo")
                field("language", "ko")
                field("response_format", "json")
                output.write(
                    ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"voice.m4a\"\r\n" +
                        "Content-Type: audio/mp4\r\n\r\n").toByteArray(),
                )
                target.inputStream().use { it.copyTo(output) }
                output.write("\r\n".toByteArray())
                output.write(("--$boundary--\r\n").toByteArray())
                output.flush()
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException("Whisper 실패 (HTTP $code)")
            val text = Json.parseLenient(body)?.get("text")?.asString()?.trim().orEmpty()
            if (text.isEmpty()) throw IOException("음성을 글로 바꾸지 못했어요.")
            return text
        } finally {
            connection.disconnect()
        }
    }
}
