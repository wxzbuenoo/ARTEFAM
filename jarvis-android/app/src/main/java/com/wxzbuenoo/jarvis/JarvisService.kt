package com.wxzbuenoo.jarvis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Plantão do JARVIS: foreground service (microfone) com notificação fixa.
 * Fica ouvindo em loop, ignora tudo até ouvir "JARVIS", responde falando
 * em pt-BR chamando o Lucas de "senhor", curto e sem explicação.
 */
class JarvisService : Service(), RecognitionListener, TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START = "com.wxzbuenoo.jarvis.START"
        const val ACTION_STOP = "com.wxzbuenoo.jarvis.STOP"
        private const val CHANNEL_ID = "jarvis_plantao"
        private const val NOTIF_ID = 1
        private const val AWAKE_WINDOW_MS = 25_000L

        @Volatile
        var running: Boolean = false
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var listening = false
    private var speaking = false
    private var awakeUntil = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var consecutiveErrors = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            startInForeground()
            acquireWakeLock()
            startListening()
            speak("JARVIS de plantão, senhor.")
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacksAndMessages(null)
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        try { wakeLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    // ---------- Notificação fixa ----------

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, "JARVIS de plantão", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Mantém o JARVIS ouvindo em segundo plano" }
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(channel)
    }

    private fun startInForeground() {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, JarvisService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("JARVIS de plantão")
            .setContentText("Chame \"JARVIS\" para falar comigo, senhor.")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Desligar", stopIntent).build())
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JARVIS:plantao").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    // ---------- Voz (fala) ----------

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("pt", "BR"))
            ttsReady = result != TextToSpeech.LANG_MISSING_DATA &&
                result != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setPitch(0.85f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { onSpeechFinished() }
                @Deprecated("deprecated")
                override fun onError(id: String?) { onSpeechFinished() }
                override fun onError(id: String?, code: Int) { onSpeechFinished() }
            })
        }
    }

    private fun speak(text: String) {
        main.post {
            speaking = true
            stopListening()
            if (ttsReady) {
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis-${System.currentTimeMillis()}")
                // Segurança: se o TTS não avisar o fim, volta a ouvir mesmo assim.
                main.postDelayed({ if (speaking) onSpeechFinished() }, 30_000)
            } else {
                main.postDelayed({ onSpeechFinished() }, 800)
            }
        }
    }

    private fun onSpeechFinished() {
        main.post {
            if (!speaking) return@post
            speaking = false
            if (running) startListening()
        }
    }

    // ---------- Escuta contínua ----------

    private fun startListening() {
        main.post {
            if (!running || speaking || listening) return@post
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                main.postDelayed({ startListening() }, 5_000)
                return@post
            }
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                    setRecognitionListener(this@JarvisService)
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                // Janelas de silêncio maiores = menos reinícios do reconhecedor.
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 4000L)
            }
            try {
                recognizer?.startListening(intent)
                listening = true
            } catch (_: Exception) {
                listening = false
                main.postDelayed({ startListening() }, 1_500)
            }
        }
    }

    private fun stopListening() {
        if (!listening) return
        listening = false
        try { recognizer?.cancel() } catch (_: Exception) {}
    }

    private fun restartListening(delayMs: Long = 350) {
        listening = false
        if (running && !speaking) main.postDelayed({ startListening() }, delayMs)
    }

    // ---------- RecognitionListener ----------

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}

    override fun onError(error: Int) {
        // Silêncio/sem correspondência é o normal no plantão: só reinicia.
        consecutiveErrors++
        val delay = when {
            error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1_200L
            consecutiveErrors > 8 -> 3_000L
            else -> 400L
        }
        restartListening(delay)
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val texts = partialResults
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            .orEmpty()
        // Acorda já no resultado parcial, sem esperar a frase terminar.
        if (texts.any { containsWakeWord(it) } && System.currentTimeMillis() > awakeUntil) {
            awakeUntil = System.currentTimeMillis() + AWAKE_WINDOW_MS
        }
    }

    override fun onResults(results: Bundle?) {
        consecutiveErrors = 0
        val texts = results
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            .orEmpty()
        listening = false
        val heard = texts.firstOrNull { it.isNotBlank() }
        if (heard != null) handleHeard(heard)
        if (running && !speaking) main.postDelayed({ startListening() }, 300)
    }

    override fun onEvent(eventType: Int, params: Bundle?) {}

    // ---------- Cérebro local + comandos ----------

    private fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale("pt", "BR")), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun containsWakeWord(text: String): Boolean {
        val n = " ${normalize(text)} "
        // Grafias que o reconhecedor costuma devolver para "JARVIS".
        return listOf(" jarvis ", " jarviz ", " jarves ", " jarvi ", " jervis ", " charvis ")
            .any { n.contains(it) }
    }

    private fun stripWakeWord(text: String): String {
        var n = normalize(text)
        for (w in listOf("jarvis", "jarviz", "jarves", "jarvi", "jervis", "charvis")) {
            n = n.replace(Regex("\\b$w\\b"), " ")
        }
        return n.replace(Regex("\\s+"), " ").trim()
    }

    private fun handleHeard(heard: String) {
        val now = System.currentTimeMillis()
        val called = containsWakeWord(heard)
        val awake = now <= awakeUntil
        if (!called && !awake) return // sentinela: ignora conversa alheia

        val command = stripWakeWord(heard)
        awakeUntil = now + AWAKE_WINDOW_MS

        if (command.isBlank()) {
            speak("Pois não, senhor?")
            return
        }
        handleCommand(command)
    }

    private fun handleCommand(command: String) {
        when {
            command.contains("pare de ouvir") || command.contains("pode descansar") ||
                command.contains("desliga") && command.contains("plantao") -> {
                awakeUntil = 0
                speak("De plantão, senhor.")
            }
            command.contains("que horas") || command == "horas" -> {
                val hora = SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())
                speak("São $hora, senhor.")
            }
            command.contains("que dia") || command.contains("data de hoje") -> {
                val data = SimpleDateFormat("EEEE, d 'de' MMMM", Locale("pt", "BR")).format(Date())
                speak("Hoje é $data, senhor.")
            }
            command.contains("bateria") -> {
                val level = batteryLevel()
                speak(if (level >= 0) "Bateria em $level%, senhor." else "Não consegui ler a bateria, senhor.")
            }
            command.contains("quem e voce") || command.contains("seu nome") ->
                speak("JARVIS, seu assistente, senhor.")
            command.contains("status") ->
                speak("Todos os sistemas online, senhor.")
            command.startsWith("timer") || command.contains("timer de") ||
                command.contains("me lembra em") || command.contains("lembrete em") ->
                handleTimer(command)
            else -> askBrain(command)
        }
    }

    private fun handleTimer(command: String) {
        val match = Regex("(\\d+)\\s*(minuto|minutos|segundo|segundos|hora|horas)").find(command)
        if (match == null) {
            speak("Quantos minutos, senhor?")
            return
        }
        val amount = match.groupValues[1].toLong()
        val unit = match.groupValues[2]
        val ms = when {
            unit.startsWith("hora") -> amount * 3_600_000
            unit.startsWith("minuto") -> amount * 60_000
            else -> amount * 1_000
        }
        val label = "$amount ${if (amount == 1L) unit.dropLast(1) else unit}"
        speak("Timer de $label iniciado, senhor.")
        main.postDelayed({
            if (running) speak("Senhor, o timer de $label acabou.")
        }, ms)
    }

    private fun askBrain(question: String) {
        stopListening()
        thread(name = "jarvis-brain") {
            val answer = Brain.ask(question)
            if (answer != null) {
                speak(answer)
            } else {
                speak("Cérebro ocupado agora, senhor. Pergunte de novo.")
            }
        }
    }

    private fun batteryLevel(): Int {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return -1
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) level * 100 / scale else -1
    }
}
