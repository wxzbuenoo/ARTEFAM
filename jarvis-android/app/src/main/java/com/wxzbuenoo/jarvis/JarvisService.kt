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
import android.media.AudioManager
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
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Plantão do JARVIS: foreground service (microfone) com notificação fixa.
 * Fica ouvindo em loop, ignora tudo até ouvir "JARVIS", responde falando
 * em pt-BR chamando o Lucas de "senhor", curto e sem explicação.
 *
 * v2: sem apito — o beep do SpeechRecognizer sai no STREAM_SYSTEM a cada
 * reinício do loop; durante o plantão esse stream fica mudo (restaurado ao
 * desligar). Reinícios com backoff e resultados ignorados enquanto fala.
 * Publica estado em JarvisState para o painel de controle.
 */
class JarvisService : Service(), RecognitionListener, TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START = "com.wxzbuenoo.jarvis.START"
        const val ACTION_STOP = "com.wxzbuenoo.jarvis.STOP"
        const val ACTION_COMMAND = "com.wxzbuenoo.jarvis.COMMAND"
        const val EXTRA_COMMAND = "command"
        private const val CHANNEL_ID = "jarvis_plantao"
        private const val NOTIF_ID = 1
        private const val AWAKE_WINDOW_MS = 40_000L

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
    private var thinking = false
    private var awakeUntil = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var consecutiveErrors = 0
    private var mutedSystemStream = false
    private var permissionErrorSpoken = false
    private var pendingUtterances = 0
    private val timerRunnables = mutableMapOf<String, Runnable>()
    private val restartRunnable = Runnable { startListening() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_COMMAND -> {
                val command = intent.getStringExtra(EXTRA_COMMAND).orEmpty()
                if (!running) startPlantao(announce = false)
                if (command.isNotBlank()) {
                    JarvisState.addLog("Painel: $command")
                    main.postDelayed({ handleCommand(normalize(command)) }, 350)
                }
            }
            else -> if (!running) startPlantao(announce = true)
        }
        return START_STICKY
    }

    private fun startPlantao(announce: Boolean) {
        running = true
        permissionErrorSpoken = false
        startInForeground()
        acquireWakeLock()
        muteSystemStream()
        JarvisState.mode = "SENTINELA"
        JarvisState.micStatus = "ok"
        JarvisState.addLog("Plantão ligado")
        startListening()
        if (announce) speak("JARVIS de plantão, senhor.")
    }

    override fun onDestroy() {
        running = false
        speaking = false
        thinking = false
        main.removeCallbacksAndMessages(null)
        timerRunnables.clear()
        JarvisState.clearProtocols()
        JarvisState.mode = "DESLIGADO"
        JarvisState.addLog("Plantão desligado")
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        try { wakeLock?.release() } catch (_: Exception) {}
        unmuteSystemStream()
        super.onDestroy()
    }

    // ---------- Anti-apito ----------
    // O beep de início/fim do SpeechRecognizer sai no STREAM_SYSTEM.
    // Mutamos só esse stream durante o plantão e restauramos ao desligar.
    // A voz do JARVIS sai no STREAM_MUSIC, então continua audível.

    private fun muteSystemStream() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (!am.isStreamMute(AudioManager.STREAM_SYSTEM)) {
                am.adjustStreamVolume(
                    AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0
                )
                mutedSystemStream = true
            }
        } catch (_: Exception) { /* aparelho sem suporte: segue sem mute */ }
    }

    private fun unmuteSystemStream() {
        if (!mutedSystemStream) return
        mutedSystemStream = false
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(
                AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0
            )
        } catch (_: Exception) {}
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
            thinking = false
            JarvisState.mode = "FALANDO"
            JarvisState.lastReply = text
            JarvisState.addLog("JARVIS: $text")
            stopListening()
            if (ttsReady) {
                val params = Bundle().apply {
                    putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                }
                // Fila, sem cortar a fala anterior no meio.
                pendingUtterances++
                tts?.speak(text, TextToSpeech.QUEUE_ADD, params, "jarvis-${System.currentTimeMillis()}")
                // Segurança: se o TTS não avisar o fim, volta a ouvir mesmo assim.
                main.postDelayed({ if (speaking) { pendingUtterances = 0; onSpeechFinished() } }, 45_000)
            } else {
                main.postDelayed({ onSpeechFinished() }, 800)
            }
        }
    }

    private fun onSpeechFinished() {
        main.post {
            if (pendingUtterances > 0) pendingUtterances--
            if (pendingUtterances > 0) return@post // ainda tem fala na fila
            if (!speaking) return@post
            speaking = false
            updateMode()
            if (running) restartListening(450)
        }
    }

    private fun updateMode() {
        if (!running) {
            JarvisState.mode = "DESLIGADO"
        } else if (!speaking && !thinking) {
            JarvisState.mode =
                if (System.currentTimeMillis() <= awakeUntil) "ACORDADO" else "SENTINELA"
        }
    }

    // ---------- Escuta contínua ----------

    private fun startListening() {
        if (!running || speaking || thinking || listening) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            JarvisState.micStatus = "reconhecedor indisponível"
            restartListening(5_000)
            return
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
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 6000L)
        }
        try {
            recognizer?.startListening(intent)
            listening = true
        } catch (_: Exception) {
            listening = false
            restartListening(1_500)
        }
    }

    private fun stopListening() {
        main.removeCallbacks(restartRunnable)
        if (!listening) return
        listening = false
        try { recognizer?.cancel() } catch (_: Exception) {}
    }

    /** Um único reinício pendente por vez, com backoff — nada de loop apertado. */
    private fun restartListening(delayMs: Long) {
        listening = false
        main.removeCallbacks(restartRunnable)
        if (running && !speaking && !thinking) {
            main.postDelayed(restartRunnable, delayMs)
        }
    }

    private fun recreateRecognizer() {
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        listening = false
    }

    // ---------- RecognitionListener ----------

    override fun onReadyForSpeech(params: Bundle?) { consecutiveErrors = 0 }
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}

    override fun onError(error: Int) {
        listening = false
        if (speaking || thinking) return // eco da própria voz: ignora
        consecutiveErrors++
        when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                JarvisState.micStatus = "sem permissão de microfone"
                JarvisState.addLog("Microfone sem permissão")
                if (!permissionErrorSpoken) {
                    permissionErrorSpoken = true
                    speak("Permissão do microfone negada, senhor.")
                }
                restartListening(15_000)
            }
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                try { recognizer?.cancel() } catch (_: Exception) {}
                restartListening(1_500)
            }
            SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_CLIENT -> {
                JarvisState.micStatus = "reiniciando reconhecedor"
                recreateRecognizer()
                restartListening(2_000)
            }
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_SERVER -> {
                JarvisState.micStatus = "sem rede para reconhecer"
                restartListening(3_000)
            }
            else -> { // NO_MATCH / SPEECH_TIMEOUT: silêncio normal do plantão
                if (consecutiveErrors > 10) {
                    recreateRecognizer()
                    consecutiveErrors = 0
                    restartListening(2_500)
                } else {
                    // Backoff suave: 600ms crescendo até ~2s.
                    restartListening(600L + minOf(consecutiveErrors * 150L, 1_400L))
                }
            }
        }
    }

    override fun onPartialResults(partialResults: Bundle?) {
        if (speaking || thinking) return
        val texts = partialResults
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            .orEmpty()
        // Acorda já no resultado parcial, sem esperar a frase terminar.
        if (texts.any { containsWakeWord(it) } && System.currentTimeMillis() > awakeUntil) {
            awakeUntil = System.currentTimeMillis() + AWAKE_WINDOW_MS
            updateMode()
        } else if (System.currentTimeMillis() <= awakeUntil && texts.any { it.isNotBlank() }) {
            // Falando ainda: renova a janela para não cortar no meio.
            awakeUntil = System.currentTimeMillis() + AWAKE_WINDOW_MS
        }
    }

    override fun onResults(results: Bundle?) {
        listening = false
        if (speaking || thinking) return
        consecutiveErrors = 0
        JarvisState.micStatus = "ok"
        val texts = results
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            .orEmpty()
        val heard = texts.firstOrNull { it.isNotBlank() }
        if (heard != null) handleHeard(heard)
        if (running && !speaking && !thinking) restartListening(500)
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

        JarvisState.lastHeard = heard
        JarvisState.addLog("Você: $heard")
        val command = stripWakeWord(heard)
        awakeUntil = now + AWAKE_WINDOW_MS
        updateMode()

        if (command.isBlank()) {
            speak("Pois não, senhor?")
            return
        }
        handleCommand(command)
    }

    private fun handleCommand(command: String) {
        awakeUntil = System.currentTimeMillis() + AWAKE_WINDOW_MS
        when {
            command.contains("pare de ouvir") || command.contains("pode descansar") ||
                (command.contains("desliga") && command.contains("plantao")) -> {
                awakeUntil = 0
                speak("De plantão, senhor.")
            }
            command.contains("briefing") -> briefing()
            command.contains("diagnostico") -> diagnostico()
            command.contains("comandos") || command == "ajuda" ->
                speak("Comandos: briefing, diagnóstico, timer, lembrete, clima, bateria, horas e perguntas livres, senhor.")
            command.contains("clima") || command.contains("tempo la fora") -> clima()
            command.contains("cancela") && command.contains("timer") -> cancelTimers()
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

    // ---------- Briefing / diagnóstico / clima ----------

    private fun greeting(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when {
            hour < 6 -> "Boa madrugada"
            hour < 12 -> "Bom dia"
            hour < 18 -> "Boa tarde"
            else -> "Boa noite"
        }
    }

    private fun briefing() {
        thinking = true
        JarvisState.mode = "PENSANDO"
        stopListening()
        thread(name = "jarvis-briefing") {
            val hora = SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())
            val data = SimpleDateFormat("EEEE, d 'de' MMMM", Locale("pt", "BR")).format(Date())
            val level = batteryLevel()
            val weather = fetchWeather()
            val parts = mutableListOf("${greeting()}, senhor. São $hora de $data.")
            if (weather != null) parts.add(weather)
            if (level >= 0) parts.add("Bateria em $level%.")
            speak(parts.joinToString(" "))
        }
    }

    private fun diagnostico() {
        val level = batteryLevel()
        val mic = if (SpeechRecognizer.isRecognitionAvailable(this)) "microfone ok" else "microfone indisponível"
        val bateria = if (level >= 0) "bateria $level%" else "bateria ilegível"
        speak("Diagnóstico concluído: $mic, cérebro online, $bateria, senhor.")
    }

    private fun clima() {
        thinking = true
        JarvisState.mode = "PENSANDO"
        stopListening()
        thread(name = "jarvis-clima") {
            val weather = fetchWeather()
            speak(weather ?: "Não consegui ler o clima agora, senhor.")
        }
    }

    /** Clima de Várzea Paulista via Open-Meteo (grátis, sem chave). */
    private fun fetchWeather(): String? {
        var conn: HttpURLConnection? = null
        return try {
            val url = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=-23.21&longitude=-46.83" +
                "&current=temperature_2m,weather_code&timezone=America%2FSao_Paulo"
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
            }
            if (conn.responseCode !in 200..299) return null
            val text = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
                .use { it.readText() }
            val current = JSONObject(text).optJSONObject("current") ?: return null
            val temp = current.optDouble("temperature_2m", Double.NaN)
            if (temp.isNaN()) return null
            val code = current.optInt("weather_code", -1)
            val condition = when (code) {
                0 -> "céu limpo"
                1, 2 -> "parcialmente nublado"
                3 -> "nublado"
                45, 48 -> "neblina"
                51, 53, 55, 56, 57 -> "garoa"
                61, 63, 65, 66, 67, 80, 81, 82 -> "chuva"
                71, 73, 75, 77, 85, 86 -> "neve"
                95, 96, 99 -> "tempestade"
                else -> "tempo estável"
            }
            "${temp.toInt()} graus em Várzea Paulista, $condition."
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    // ---------- Timers / lembretes (protocolos) ----------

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
        val isReminder = command.contains("lembra") || command.contains("lembrete")
        val reminderText = if (isReminder) {
            command.substringAfter(" de ", "").trim().ifBlank { "lembrete" }
        } else ""
        val protocolLabel = if (isReminder) "Lembrete: $reminderText" else "Timer de $label"

        val runnable = Runnable {
            timerRunnables.remove(protocolLabel)
            JarvisState.removeProtocol(protocolLabel)
            if (running) {
                speak(
                    if (isReminder) "Senhor, lembrete: $reminderText."
                    else "Senhor, o timer de $label acabou."
                )
            }
        }
        timerRunnables[protocolLabel]?.let { main.removeCallbacks(it) }
        timerRunnables[protocolLabel] = runnable
        JarvisState.removeProtocol(protocolLabel)
        JarvisState.addProtocol(protocolLabel, System.currentTimeMillis() + ms)
        JarvisState.addLog("Protocolo: $protocolLabel")
        main.postDelayed(runnable, ms)
        speak(
            if (isReminder) "Lembrete em $label, senhor."
            else "Timer de $label iniciado, senhor."
        )
    }

    private fun cancelTimers() {
        if (timerRunnables.isEmpty()) {
            speak("Nenhum timer ativo, senhor.")
            return
        }
        timerRunnables.values.forEach { main.removeCallbacks(it) }
        timerRunnables.clear()
        JarvisState.clearProtocols()
        speak("Timers cancelados, senhor.")
    }

    private fun askBrain(question: String) {
        thinking = true
        JarvisState.mode = "PENSANDO"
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
