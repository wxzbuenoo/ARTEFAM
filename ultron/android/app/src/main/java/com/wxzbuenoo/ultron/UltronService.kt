package com.wxzbuenoo.ultron

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Locale
import kotlin.concurrent.thread

/**
 * ULTRON no celular: ouvido e boca finos.
 * Escuta permanente (reconhecedor do Android, pt-BR), acorda com
 * "Ultron", conversa continua por 45 s sem repetir o nome, manda
 * o comando pro notebook (cerebro) e toca a voz do filme de la.
 * Sem notebook, responde o basico local e fala com a voz do aparelho.
 */
class UltronService : Service(), RecognitionListener {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val main = Handler(Looper.getMainLooper())
    private var awakeUntil = 0L
    private var speaking = false
    private var destroyed = false

    companion object {
        @Volatile var running = false
        @Volatile var estado = "esperando"
        @Volatile var ultimoTexto = ""
        const val JANELA_MS = 45_000L
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("ultron", "ULTRON ouvindo",
                NotificationManager.IMPORTANCE_LOW))
        val notif = Notification.Builder(this, "ultron")
            .setContentTitle("ULTRON")
            .setContentText("Ouvindo. Fala Ultron pra chamar.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(1, notif)
        tts = TextToSpeech(this) { tts?.language = Locale("pt", "BR") }
        main.post { ligarEscuta() }
    }

    override fun onDestroy() {
        destroyed = true
        running = false
        estado = "esperando"
        recognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }

    private fun ligarEscuta() {
        if (destroyed || speaking) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            estado = "sem reconhecedor"
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer?.setRecognitionListener(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }
        try {
            recognizer?.startListening(intent)
            if (System.currentTimeMillis() >= awakeUntil) estado = "esperando"
        } catch (e: Exception) {
            main.postDelayed({ ligarEscuta() }, 1500)
        }
    }

    private fun religar(ms: Long = 350) {
        if (destroyed) return
        main.postDelayed({ ligarEscuta() }, ms)
    }

    override fun onResults(results: Bundle?) {
        val textos = results?.getStringArrayList(
            SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
        val texto = textos.firstOrNull()?.trim().orEmpty()
        if (texto.isNotEmpty()) tratar(texto) else religar()
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val textos = partialResults?.getStringArrayList(
            SpeechRecognizer.RESULTS_RECOGNITION) ?: return
        val texto = textos.firstOrNull().orEmpty()
        if (System.currentTimeMillis() >= awakeUntil &&
            detectar(texto, false).first != "ignorar") {
            awakeUntil = System.currentTimeMillis() + JANELA_MS
            estado = "ouvindo"
        }
    }

    override fun onError(error: Int) {
        // silencio/timeout sao normais na escuta permanente: religa
        religar(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200 else 400)
    }

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    private fun normalizar(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        return n.replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
    }

    /** ("ignorar"|"acordou"|"comando", comando) — igual ao notebook. */
    private fun detectar(texto: String, acordado: Boolean):
            Pair<String, String> {
        val t = normalizar(texto)
        if (t.isEmpty()) return "ignorar" to ""
        val forte = Regex("^(ultron|utron|ultrons|o trono|ultra|outrom)\\b\\s*(.*)$")
            .find(t)
        if (forte != null) {
            val resto = forte.groupValues[2].trim()
            return if (resto.length >= 2) "comando" to resto
                   else "acordou" to ""
        }
        val outro = Regex("^outro\\b\\s*(.*)$").find(t)
        if (outro != null) {
            val resto = outro.groupValues[1].trim()
            if (resto.isEmpty()) return "acordou" to ""
            val comum = setOf("dia", "lado", "ano", "mes", "lugar",
                "jeito", "nome", "numero", "cliente", "movel", "quarto")
            if (resto.split(" ")[0] in comum) return "ignorar" to ""
            val inicios = listOf("que horas", "qual", "quanto", "quando",
                "onde", "quem", "como", "liga", "desliga", "abre",
                "fecha", "toca", "para", "me lembra", "lembra", "anota",
                "mostra", "pesquisa", "calcula", "resumo", "versao",
                "status", "voz", "quais", "testa", "usa", "manda")
            if (inicios.any { resto == it || resto.startsWith("$it ") })
                return "comando" to resto
            return "ignorar" to ""
        }
        return if (acordado) "comando" to t else "ignorar" to ""
    }

    private fun tratar(texto: String) {
        ultimoTexto = texto
        val acordado = System.currentTimeMillis() < awakeUntil
        val (tipo, comando) = detectar(texto, acordado)
        when (tipo) {
            "ignorar" -> religar()
            "acordou" -> falar("Pois não, senhor.") {
                awakeUntil = System.currentTimeMillis() + JANELA_MS
                estado = "ouvindo"
                religar()
            }
            else -> {
                estado = "pensando"
                thread {
                    val resposta = perguntarNotebook(comando)
                        ?: respostaLocal(comando)
                    main.post {
                        falar(resposta) {
                            awakeUntil = System.currentTimeMillis() + JANELA_MS
                            estado = "ouvindo"
                            religar()
                        }
                    }
                }
            }
        }
    }

    private fun prefs() = getSharedPreferences("ultron", Context.MODE_PRIVATE)

    private fun perguntarNotebook(comando: String): String? {
        val base = prefs().getString("endereco", "")?.trim().orEmpty()
        val token = prefs().getString("token", "")?.trim().orEmpty()
        if (base.isEmpty() || token.isEmpty()) return null
        return try {
            val conn = URL(base.trimEnd('/') + "/ask")
                .openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 6000
            conn.readTimeout = 30000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.outputStream.use {
                it.write(JSONObject().put("text", comando)
                    .toString().toByteArray())
            }
            if (conn.responseCode != 200) return null
            val r = JSONObject(conn.inputStream.bufferedReader().readText())
            val reply = r.optString("reply")
            if (reply.isBlank()) null else reply
        } catch (e: Exception) {
            null
        }
    }

    private fun respostaLocal(comando: String): String {
        val t = normalizar(comando)
        val agora = java.util.Calendar.getInstance()
        return when {
            t.contains("que horas") || t == "horas" ->
                "São ${agora.get(java.util.Calendar.HOUR_OF_DAY)}:" +
                "%02d, senhor.".format(agora.get(java.util.Calendar.MINUTE))
            t.contains("versao") || t == "status" ->
                "Ultron versão 1 no celular, senhor. Notebook não respondeu."
            else -> "Notebook não respondeu, senhor. Confere se ele " +
                    "está ligado e o endereço no aplicativo."
        }
    }

    private fun falar(texto: String, depois: () -> Unit) {
        speaking = true
        estado = "falando"
        recognizer?.cancel()
        thread {
            val tocou = tocarVozNotebook(texto)
            main.post {
                if (tocou) {
                    speaking = false
                    depois()
                } else {
                    val id = "ultron-${System.currentTimeMillis()}"
                    tts?.setOnUtteranceProgressListener(
                        object : android.speech.tts.UtteranceProgressListener() {
                            override fun onStart(u: String?) {}
                            override fun onDone(u: String?) {
                                main.post { speaking = false; depois() }
                            }
                            @Deprecated("deprecated")
                            override fun onError(u: String?) {
                                main.post { speaking = false; depois() }
                            }
                        })
                    tts?.speak(texto, TextToSpeech.QUEUE_FLUSH, null, id)
                }
            }
        }
    }

    private fun tocarVozNotebook(texto: String): Boolean {
        val base = prefs().getString("endereco", "")?.trim().orEmpty()
        val token = prefs().getString("token", "")?.trim().orEmpty()
        if (base.isEmpty() || token.isEmpty()) return false
        return try {
            val conn = URL(base.trimEnd('/') + "/voz")
                .openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 6000
            conn.readTimeout = 20000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.outputStream.use {
                it.write(JSONObject().put("text", texto)
                    .toString().toByteArray())
            }
            if (conn.responseCode != 200) return false
            val arquivo = File(cacheDir, "ultron-fala.mp3")
            conn.inputStream.use { entrada ->
                arquivo.outputStream().use { entrada.copyTo(it) }
            }
            val player = MediaPlayer()
            player.setDataSource(arquivo.absolutePath)
            player.prepare()
            val latch = java.util.concurrent.CountDownLatch(1)
            player.setOnCompletionListener { latch.countDown() }
            player.setOnErrorListener { _, _, _ -> latch.countDown(); true }
            player.start()
            latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
            player.release()
            true
        } catch (e: Exception) {
            false
        }
    }
}
