package com.wxzbuenoo.jarvis

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.Manifest
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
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
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Plantão do JARVIS: foreground service (microfone) com notificação fixa.
 * Fica ouvindo em loop, ignora tudo até ouvir "JARVIS", responde falando
 * em pt-BR chamando o Lucas de "senhor", curto e sem explicação.
 *
 * v4: microfone melhor — reconhecedor on-device quando disponível
 * (Android 13+, sem apito e sem depender de rede) com fallback para o
 * reconhecedor padrão, nível de áudio publicado para o medidor do painel
 * e detecção do nome já no resultado parcial.
 * Anti-apito reforçado: durante o plantão os streams que o beep usa
 * (SYSTEM, NOTIFICATION e DTMF) ficam mudos — nunca ALARM nem MUSIC
 * (voz do JARVIS) — e são restaurados ao desligar, mesmo se o serviço
 * for morto (registro em Prefs). Interruptor no painel: "Silenciar apito".
 * Publica estado em JarvisState para o painel de controle.
 *
 * v5: não escuta outros aplicativos. Se outro app está tocando áudio/vídeo
 * (YouTube, música, jogo), a escuta pausa sozinha e só volta quando o som
 * para — assim o JARVIS não acorda ouvindo o vídeo. Interruptor no painel
 * "Ignorar quando outro app toca", ligado por padrão. A detecção usa
 * AudioManager.isMusicActive + AudioPlaybackCallback; a própria voz do
 * JARVIS (que sai no stream de música) nunca dispara a pausa: enquanto ele
 * fala/pensa e por uma folga curta depois, a detecção fica suspensa.
 *
 * v6: atualização dentro do app (Updater) e privacidade da escuta.
 * Sentinela estrito (padrão): enquanto o Lucas não chamar "JARVIS", nada
 * do que for ouvido é processado, guardado ou mostrado — sem texto
 * parcial, sem nível de mic, sem registro, sem cérebro; o reconhecedor
 * só procura o nome (igual "Ok Google"). Modo "Só no botão": microfone
 * totalmente desligado até tocar no núcleo/botão do painel ou na ação
 * "Falar" da notificação; depois da conversa, desliga de novo sozinho.
 *
 * v13: recuperação automática da escuta (o Lucas relatou "o microfone
 * não está pegando mais"). Watchdog do plantão religa a escuta sozinho
 * com backoff e sem apito se ela deveria estar ouvindo e não está;
 * reconhecedor alterna on-device <-> padrão após falhas seguidas (sem
 * banir nenhum para sempre); pausa por outro app tem teto de tempo e
 * retomada garantida; "Falar agora" sempre abre sessão limpa mesmo com
 * estado travado; sem permissão de microfone o serviço não morre em
 * silêncio — avisa no painel/notificação e volta sozinho ao conceder;
 * voz neural com timeout e geração: falhar nunca trava a escuta.
 *
 * v14: escuta permanente de verdade — o Lucas só fala e ele responde,
 * sem ligar/desligar nem apertar botão. Causa provável do "ACORDADO
 * ouvindo" com nível parado: sessão zumbi do reconhecedor (aceitava
 * startListening mas nunca entregava ready/RMS/parcial, comum no
 * on-device sem pacote pt-BR e com EXTRA_PREFER_OFFLINE forçado no
 * motor padrão) e watchdog lento demais (75s) para perceber. Agora:
 * sessão sem sinal de vida em poucos segundos é morta e religada,
 * troca de motor após sessões mortas, pt-BR on-device conferido via
 * checkRecognitionSupport, plantão liga sozinho ao abrir o app, no
 * boot e depois de atualizar o APK.
 *
 * v20: microfone ruim de novo + silêncio durante o processamento.
 * Causas atacadas: (1) silêncios de sessão longos demais (7–12s,
 * escuta leve 20s) faziam o resultado do comando demorar segundos
 * para sair — parecia que ele não ouviu; (2) watchdog matava sessão
 * saudável sem RMS em 9s, religando/apitando e abrindo buracos na
 * escuta; (3) ajustes presos e invisíveis desde a v19 ("só no
 * botão", "só minha voz", escuta leve) — migração destrava.
 * E nada de falar durante o processo: sem "pensando", sem resumo,
 * sem narrar o que está fazendo; só a resposta final, curta e
 * direta (1–2 frases), comando executado em silêncio ou "Feito".
 */
class JarvisService : Service(), RecognitionListener, TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START = "com.wxzbuenoo.jarvis.START"
        const val ACTION_STOP = "com.wxzbuenoo.jarvis.STOP"
        const val ACTION_COMMAND = "com.wxzbuenoo.jarvis.COMMAND"
        const val ACTION_REFRESH_SETTINGS = "com.wxzbuenoo.jarvis.REFRESH_SETTINGS"
        const val ACTION_LISTEN_ONCE = "com.wxzbuenoo.jarvis.LISTEN_ONCE"
        const val ACTION_UPDATE_CHECK = "com.wxzbuenoo.jarvis.UPDATE_CHECK"
        const val ACTION_UPDATE_DOWNLOAD = "com.wxzbuenoo.jarvis.UPDATE_DOWNLOAD"
        const val ACTION_AUTO_START = "com.wxzbuenoo.jarvis.AUTO_START"
        const val EXTRA_COMMAND = "command"
        private const val CHANNEL_ID = "jarvis_plantao"
        private const val NOTIF_ID = 1
        // v29 SENTINELA ESTRITO: janela curta de verdade. 90s fazia
        // conversa do ambiente virar comando ("falando sem eu chamar").
        private const val AWAKE_WINDOW_MS = 20_000L
        private const val FOLLOWUP_WINDOW_MS = 15_000L
        private const val MEDIA_CHECK_MS = 700L
        // Espera o som parar de vez antes de voltar a ouvir (troca de
        // anúncio, pausa curta entre vídeos não fazem ele ligar/desligar).
        private const val MEDIA_RESUME_DELAY_MS = 1_200L
        // Folga depois da própria fala: a voz do JARVIS sai no stream de
        // música e não pode ser confundida com outro aplicativo.
        private const val OWN_AUDIO_GRACE_MS = 3_500L
        // v13: watchdog e tetos anti-travamento.
        private const val WATCHDOG_MS = 1_000L
        private const val UPDATE_CHECK_MS = 15 * 60_000L // v31
        // Pausa por outro app nunca passa disso sem uma nova tentativa:
        // retoma a escuta e, se o vídeo ainda estiver tocando de verdade,
        // a verificação pausa de novo em menos de 1s.
        private const val MEDIA_PAUSE_CAP_MS = 3 * 60_000L
        // Ouvindo sem nenhum sinal do reconhecedor por tanto tempo =
        // sessão morta: recria o reconhecedor e religa.
        // v20: sessão já pronta (ready) sem RMS não é sessão morta —
        // muito motor não manda RMS no silêncio. Só mata rápido quem
        // nunca deu sinal de vida (SESSION_READY_CAP_MS).
        private const val LISTEN_SILENCE_CAP_MS = 120_000L // v27: sessão pronta sem RMS no silêncio é normal; matar a cada 30s abria buraco na escuta
        // v14: sessão que não deu sinal de vida (ready/RMS/parcial)
        // nesse tempo nasceu morta: mata e religa, sem esperar 75s.
        private const val SESSION_READY_CAP_MS = 6_000L
        // Sessões mortas seguidas no mesmo motor -> troca o motor.
        private const val DEAD_SESSION_LIMIT = 2
        // v17: janela acordada generosa (fala devagar sem cortar).
        private const val AWAKE_HARD_EXTRA_MS = 20_000L // teto total ~40s do chamado
        private const val THINKING_CAP_MS = 180_000L
        // Falhas sérias seguidas no mesmo reconhecedor -> troca o motor.
        private const val ENGINE_FAIL_LIMIT = 2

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
    @Volatile private var lastBrainFailSpokenAt = 0L
    @Volatile private var lastRepeatAskedAt = 0L

    /** v28: não entendeu com ele acordado: pede pra repetir uma
     *  vez (sem repetir o pedido toda hora) e mantém a janela
     *  de conversa aberta — nunca silêncio na cara dele. */
    @Volatile private var lastWakeAt = 0L
    private fun askRepeatOnce() {
        val now = System.currentTimeMillis()
        // v29: só pede pra repetir se o chamado foi confirmado há
        // pouco — falso despertar não vira fala sozinha.
        if (now - lastWakeAt > 20_000L) return
        if (now - lastRepeatAskedAt < 25_000L) return
        lastRepeatAskedAt = now
        awakeUntil = minOf(now + FOLLOWUP_WINDOW_MS, awakeHardCap)
        speak("Não entendi, senhor. Repete pra mim?")
    }
    private var awakeUntil = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var consecutiveErrors = 0
    private val mutedStreams = mutableSetOf<Int>()
    private var usingOnDevice = false
    // v28 CAPTAÇÃO: padrão Google primeiro — em pt-BR ele capta
    // melhor de longe e entende mais que o on-device do Galaxy,
    // que era uma das causas do "não me escuta de longe". O
    // on-device continua como reserva automática (sem rede/falha
    // seguida troca de motor, nenhum é banido).
    private var preferOnDevice = false
    private var engineFailures = 0
    private var restartPending = false
    private var restartScheduledAt = 0L // v27: reinício pendente preso não pode travar a escuta
    private var lastRecognizerEventAt = 0L
    // v14: sinais de vida da sessão atual do reconhecedor.
    private var sessionStartedAt = 0L
    private var sessionReady = false
    private var deadSessions = 0
    private var onDevicePtChecked = false
    private var onDevicePtOk = false
    private var mediaPausedSince = 0L
    private var speakingSince = 0L
    private var thinkingSince = 0L
    private var watchdogAttempts = 0
    // v13: geração da fala — fala antiga (nuvem atrasada, TTS atrasado)
    // nunca mexe no estado da fala nova nem toca por cima da escuta.
    private val speechGen = AtomicInteger(0)

    // v26 conversa natural: pedaços da fala do senhor são juntados
    // e ele só responde depois de um silêncio de verdade (1,6s sem
    // pedaço novo), sem cortar no meio nem atropelar.
    private var pendingUtterance = ""
    private val utteranceFlush: Runnable = Runnable {
        // v32 CONTINUIDADE: comando juntado nunca é descartado
        // porque ele estava falando/pensando — espera e entrega.
        if (pendingUtterance.isNotBlank() && speaking) {
            main.postDelayed(utteranceFlush, 600L)
            return@Runnable
        }
        val full = pendingUtterance.trim()
        pendingUtterance = ""
        if (full.isNotBlank()) {
            if (JarvisState.lastCommandAt == 0L) {
                JarvisState.lastCommandAt = System.currentTimeMillis()
            }
            handleCommand(full)
        }
    }
    /**
     * v28 VELOCIDADE sem cortar: comando que já parece completo
     * (pergunta, comando conhecido, frase curta fechada) responde
     * em ~0,45s; frase terminando em ligação ("e", "pra", "com",
     * "que"...) espera 1,4s pela continuação — tempo natural dele
     * sem a espera fixa de 1,6s em tudo.
     */
    private fun utteranceDelayMs(text: String): Long {
        val t = text.trim()
        val last = t.substringAfterLast(' ')
        if (last in setOf("e", "pra", "para", "com", "de", "que", "do",
                "da", "no", "na", "um", "uma", "o", "a", "por", "se")
        ) return 1_100L
        val known = listOf("que horas", "que dia", "bateria", "resumo",
            "revisao completa", "que versao", "qual sua versao",
            "status dos agentes", "quantos agentes", "cancela",
            "liga", "desliga", "lanterna", "orcamento", "cotacao",
            "timer", "lembra", "anota", "clima", "tempo")
        if (known.any { t.contains(it) }) return 200L
        return if (t.split(' ').size <= 6) 350L else 600L
    }
    private fun queueUtterance(chunk: String) {
        pendingUtterance = (pendingUtterance + " " + chunk).trim()
        main.removeCallbacks(utteranceFlush)
        main.postDelayed(utteranceFlush, utteranceDelayMs(pendingUtterance))
    }
    // v13: chamar "JARVIS" cancela a tarefa atual (fala/pensamento) e
    // foca na nova; agentes em segundo plano (timer, pedidos pra Gi)
    // NÃO são mortos. taskGen invalida a resposta anterior em andamento.
    private val taskGen = AtomicInteger(0)
    @Volatile private var foregroundAgentId = 0
    // v27 agentes REAIS em paralelo: pool com teto (o resto espera
    // na fila), cancelamento próprio ("cancela os agentes") e
    // resultado guardado se ele chamar JARVIS no meio — chamar de
    // novo interrompe a fala e ouve o novo comando, NÃO mata os
    // agentes trabalhando em segundo plano.
    private val agentPool = Executors.newFixedThreadPool(Agents.MAX_PARALLEL) { r ->
        Thread(r, "jarvis-agente").apply { isDaemon = true }
    }
    private val agentCancelGen = AtomicInteger(0)
    private val compoundSeq = AtomicInteger(0)
    @Volatile private var foregroundCompoundId = 0
    @Volatile private var pendingAgentReply = ""
    // v27 duas palmas pra acordar (extra, desligado por padrão):
    // dois picos fortes seguidos com vale no meio, janela curta.
    private var lastClapAt = 0L
    private var clapValleySeen = true
    private var lastClapWakeAt = 0L
    @Volatile private var ownSpeechText = ""
    private var bargeErrors = 0
    private val timerAgentIds = mutableMapOf<String, Int>()
    // v13 proativo: alarme sugerido aguardando o "sim" do Lucas.
    private var pendingAlarmHour = -1
    private var pendingAlarmMinute = 0
    private var pendingAlarmLabel = ""
    // v18: só minha voz (calibração), Artefam, bateria inteligente.
    @Volatile private var lastConfidence = -1f
    private var calibratingVoice = false
    private val calibrationSamples = mutableListOf<Float>()
    // v32 MIC: nível real captado (RMS do reconhecedor), calibração
    // guiada e parcial salvo quando a sessão cai no meio da frase.
    @Volatile private var micPeakRmsDb = -90f
    @Volatile private var micNoiseRmsDb = -90f
    @Volatile private var micPeakAt = 0L
    private var calibratingMic = false
    private var calibrationPeakDb = -90f
    private var calibrationCalls = 0
    @Volatile private var salvagedPartial = ""
    @Volatile private var partialWakeAt = 0L
    private var pendingWhatsAppText = ""
    // v31: resposta ditada esperando o "envia" dele. Nunca sai
    // sozinha: sem confirmação falada, nada é enviado.
    private var pendingReply: Pair<Messages.Msg, String>? = null
    // v31: ligação esperando autorização falada dele na hora.
    private var pendingCall: Pair<String, String>? = null
    // v33: restaurar backup esperando confirmação falada dele.
    private var pendingRestore = false
    private var screenOffSince = 0L
    @Volatile private var lightListening = false
    // v31: autoevolução de verdade — confere atualização a cada
    // 15 min enquanto o plantão roda (antes: só a cada 6h e sem
    // loop, então a v30 só chegaria de madrugada = não funcionou).
    private val updateCheckRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            maybeAutoCheckUpdate()
            // v33: ajustes sincronizados com o servidor (trocar de
            // celular sem perder nada), no mesmo ritmo calmo.
            Thread { try { Sync.syncNow(this@JarvisService) }
                catch (_: Exception) { } }
                .apply { isDaemon = true; start() }
            if (running) main.postDelayed(this, UPDATE_CHECK_MS)
        }
    }
    // v31: acordou/desbloqueou o celular = confere na hora.
    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (running) maybeAutoCheckUpdate()
        }
    }
    private var wakeReceiverOn = false
    private val proactiveRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            proactiveCheck()
            if (running) main.postDelayed(this, 5 * 60_000L)
        }
    }
    private var smoothedLevel = 0f
    private var permissionErrorSpoken = false
    private var pendingUtterances = 0
    private var lastVoiceName = ""
    // v5: pausa enquanto outro app toca
    private var mediaPaused = false
    // v6: teto da janela acordada — fala do ambiente não renova para sempre.
    private var awakeHardCap = 0L
    private var recognizerRestarts = 0
    private var mediaQuietSince = 0L
    private var ownAudioGraceUntil = 0L
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private val timerRunnables = mutableMapOf<String, Runnable>()
    private val restartRunnable = Runnable { startListening() }
    // v6: no modo "Só no botão", desliga o mic quando a janela acaba.
    private val buttonWindowRunnable = Runnable {
        if (Prefs.buttonOnly(this) && running &&
            System.currentTimeMillis() > awakeUntil && !speaking && !thinking
        ) {
            stopListening()
            JarvisState.hearing = false
            JarvisState.partialHeard = ""
            JarvisState.micLevel = 0f
            JarvisState.micStatus = "desligado (só no botão)"
            updateMode()
            updateNotification(null)
        }
    }
    private val mediaCheckRunnable = object : Runnable {
        override fun run() {
            checkOtherAppAudio()
            if (running) main.postDelayed(this, MEDIA_CHECK_MS)
        }
    }
    // v13: vigia do plantão — se deveria estar ouvindo e não está,
    // religa sozinho (backoff, sem apito). Também destrava fala,
    // pensamento e pausa de mídia presos.
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            watchdogTick()
            if (running) main.postDelayed(this, WATCHDOG_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Prefs.setWasRunning(this, false)
                Prefs.setUserOff(this, true)
                restoreBeepStreams()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_SETTINGS -> {
                // Interruptores do painel mexidos ("Silenciar apito",
                // "Ignorar quando outro app toca", modo de escuta).
                if (running) {
                    applyBeepSilence()
                    if (!Prefs.ignoreOtherApps(this) && mediaPaused) resumeFromMediaPause()
                    if (Prefs.buttonOnly(this) &&
                        System.currentTimeMillis() > awakeUntil
                    ) {
                        // Trocou para "Só no botão": mic desliga na hora.
                        stopListening()
                        JarvisState.micStatus = "desligado (só no botão)"
                        JarvisState.micLevel = 0f
                        JarvisState.hearing = false
                        JarvisState.partialHeard = ""
                        updateMode()
                        updateNotification(null)
                    } else if (!Prefs.buttonOnly(this) &&
                        !speaking && !thinking
                    ) {
                        JarvisState.micStatus = "ok"
                        restartListening(400)
                    }
                    checkOtherAppAudio()
                }
            }
            ACTION_LISTEN_ONCE -> {
                // v13: "Falar agora" SEMPRE funciona, mesmo com plantão,
                // sentinela, pausa de mídia ou fala travados: limpa o
                // estado, recria o reconhecedor e abre sessão nova.
                if (!running) startPlantao(announce = false)
                forceCleanListen("Falar agora")
            }
            ACTION_AUTO_START -> {
                // v14: abrir o app / boot / pós-atualização liga o
                // plantão sozinho, sem falar e sem apertar nada. Se já
                // está ligado mas surdo, religa a escuta limpa.
                if (!running) startPlantao(announce = false)
                else if (!listening && !restartPending &&
                    !speaking && !thinking && !Prefs.buttonOnly(this)
                ) forceCleanListen("Abertura do app")
            }
            ACTION_UPDATE_CHECK -> checkUpdate(announce = true)
            ACTION_UPDATE_DOWNLOAD -> downloadUpdate()
            ACTION_COMMAND -> {
                val command = intent.getStringExtra(EXTRA_COMMAND).orEmpty()
                if (!running) startPlantao(announce = false)
                if (command.isNotBlank()) {
                    JarvisState.addLog("Painel: $command")
                    main.postDelayed({ handleCommand(normalize(command)) }, 350)
                }
            }
            else -> if (!running) startPlantao(announce = true)
                else forceCleanListen("Ligar plantão") // v13: já ligado mas surdo? religa a escuta
        }
        return START_STICKY
    }

    private fun startPlantao(announce: Boolean) {
        Prefs.migrateV20(this) // v20: destrava ajustes de escuta presos
        Prefs.migrateV21(this) // v21: super IA, sem perder memória/tarefas
        Prefs.migrateV27(this) // v27: escuta permanente, destrava ajustes que param a escuta
        Evolution.refreshState(this) // v25: linha da autoevolução no painel
        running = true
        Prefs.setWasRunning(this, true)
        Prefs.setUserOff(this, false)
        JarvisState.armor = Prefs.armor(this)
        JarvisState.eco = Prefs.eco(this)
        permissionErrorSpoken = false
        startInForeground()
        acquireWakeLock()
        applyBeepSilence()
        JarvisState.mode = "SENTINELA"
        JarvisState.listenSince = System.currentTimeMillis()
        JarvisState.listenRelights = 0
        scheduleReviveAlarm()
        JarvisState.addLog("Plantão ligado")
        registerPlaybackCallback()
        main.removeCallbacks(mediaCheckRunnable)
        main.postDelayed(mediaCheckRunnable, MEDIA_CHECK_MS)
        main.removeCallbacks(watchdogRunnable)
        main.postDelayed(watchdogRunnable, WATCHDOG_MS)
        if (!hasMicPermission()) {
            // v13: sem permissão o serviço NÃO morre em silêncio: fica
            // de plantão avisando, e o watchdog religa a escuta sozinho
            // assim que o Lucas conceder no painel.
            JarvisState.micPermissionOk = false
            JarvisState.micStatus = "sem permissão de microfone"
            JarvisState.lastError = "Microfone sem permissão — toque em PERMITIR MICROFONE no painel."
            JarvisState.addLog("Plantão ligado sem permissão de microfone")
            updateListenStatus()
            updateNotification("Microfone sem permissão, senhor. Abra o JARVIS e toque em permitir.")
        } else if (Prefs.buttonOnly(this)) {
            JarvisState.micPermissionOk = true
            JarvisState.micStatus = "desligado (só no botão)"
            JarvisState.mode = "BOTAO"
            updateListenStatus()
        } else {
            JarvisState.micPermissionOk = true
            JarvisState.micStatus = "ok"
            startListening()
            updateListenStatus()
        }
        // v33: fone conectado vira o microfone (Bluetooth/fio/USB);
        // entrou/saiu fone, a rota troca e a escuta reinicia na hora.
        HeadsetMic.register(this, main) {
            if (running && !speaking && !thinking) restartListening(300)
        }
        HeadsetMic.refreshRoute(this)
        checkOnDevicePortuguese()
        // v30: sincroniza o perfil de voz com o servidor (troca
        // feita no PC vale no celular também).
        Thread {
            // v33: celular novo conectado baixa voz/apelidos/
            // calibração/aprendizados; o de sempre só sobe o que mudou.
            try {
                Sync.syncNow(this)?.let { fala ->
                    main.post { if (running && !speaking) speak(fala, long = true) }
                }
            } catch (_: Exception) { }
            AgentServer.serverVoiceProfile(this)?.let { pid ->
                val id = CloudVoice.resolveId("cloud:$pid")
                if (Prefs.selectedVoice(this) != id) {
                    Prefs.setSelectedVoice(this, id)
                    JarvisState.voiceName = CloudVoice.labelFor(id)
                }
            }
        }.apply { isDaemon = true; start() }
        maybeAutoCheckUpdate()
        main.removeCallbacks(updateCheckRunnable)
        main.postDelayed(updateCheckRunnable, UPDATE_CHECK_MS)
        if (!wakeReceiverOn) {
            try {
                registerReceiver(wakeReceiver, IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                })
                wakeReceiverOn = true
            } catch (_: Exception) {}
        }
        scheduleTaskReminders() // v8: lembretes das tarefas com hora
        main.removeCallbacks(proactiveRunnable)
        main.postDelayed(proactiveRunnable, 60_000L) // v13: modo proativo
        // v10: voz natural sempre ativa, reaplicada a cada início do plantão.
        applyJarvisVoice()
        // v14: aquece o cache da voz neural com as frases comuns.
        val selVoice = Prefs.selectedVoice(this)
        if (!selVoice.startsWith("device:")) {
            JarvisState.voiceName = CloudVoice.labelFor(selVoice)
            JarvisState.voiceSource = "nuvem neural (padrão JARVIS)"
            CloudVoice.prefetchCommon(this, selVoice)
        }
        // v20: ligar o plantão não fala nada (só o painel/notificação
        // mostram); voz só quando precisa dele de verdade.
        if (announce && !hasMicPermission()) speak("Preciso da permissão do microfone, senhor. Abra o painel e toque em permitir.")
        // v28: voltou de uma autoatualização? Anuncia uma vez só.
        val curCode = Updater.currentVersionCode(this)
        if (Prefs.lastAutoUpdateCode(this) == curCode &&
            Prefs.announcedVersionCode(this) < curCode
        ) {
            Prefs.setAnnouncedVersionCode(this, curCode)
            main.postDelayed({
                if (running && !speaking) speak(
                    "Atualizei pra versão ${Updater.currentVersionName(this)}, senhor.",
                    reason = "evolução automática (autorizada por você)"
                )
            }, 2_500L)
        }
    }

    /**
     * v27: rede de segurança da escuta permanente. Se o Android
     * matar o serviço (bateria/memória), um alarme inexato acorda o
     * BootReceiver, que religa o plantão — salvo desligamento
     * manual do Lucas (userOff). Reagendado a cada início.
     */
    private fun scheduleReviveAlarm(delayMs: Long = 15 * 60_000L) {
        try {
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(this, BootReceiver::class.java)
                .setAction(BootReceiver.ACTION_REVIVE)
            val pending = PendingIntent.getBroadcast(
                this, 27, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + delayMs, pending
            )
        } catch (_: Exception) { /* watchdog/START_STICKY continuam */ }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Fechar o app nos recentes não pode matar a escuta.
        if (!Prefs.userOff(this)) scheduleReviveAlarm(30_000L)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        // v27: se o Android matou o serviço (não foi o Lucas que
        // desligou), agenda a volta sozinho em 1 minuto.
        if (!Prefs.userOff(this)) scheduleReviveAlarm(60_000L)
        running = false
        HeadsetMic.unregister(this)
        HeadsetMic.releaseRoute(this)
        if (wakeReceiverOn) {
            try { unregisterReceiver(wakeReceiver) } catch (_: Exception) {}
            wakeReceiverOn = false
        }
        mediaPaused = false
        JarvisState.mediaPlaying = false
        unregisterPlaybackCallback()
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
        JarvisState.micLevel = 0f
        JarvisState.hearing = false
        JarvisState.partialHeard = ""
        JarvisState.listenStatus = "Desligado"
        JarvisState.recovering = false
        speechGen.incrementAndGet()
        restoreBeepStreams()
        super.onDestroy()
    }

    // ---------- Anti-apito reforçado ----------
    // O beep de início/fim do SpeechRecognizer do Google sai, conforme o
    // aparelho, no STREAM_SYSTEM, STREAM_NOTIFICATION ou STREAM_DTMF a cada
    // reinício do loop. Durante o plantão mutamos só esses três (nunca
    // ALARM — despertador continua tocando — nem MUSIC, que é a voz do
    // JARVIS). Só desmutamos o que nós mutamos: se o Lucas já tinha um
    // stream mudo, ele continua mudo. O registro em Prefs garante a
    // restauração mesmo se o serviço for morto sem onDestroy.
    // O reconhecedor on-device (v4) nem apita; isto é a rede de segurança
    // para quando o fallback do Google entra.

    private val beepStreams = intArrayOf(
        AudioManager.STREAM_SYSTEM,
        AudioManager.STREAM_NOTIFICATION,
        AudioManager.STREAM_DTMF
    )

    private fun applyBeepSilence() {
        if (Prefs.silenceBeep(this)) muteBeepStreams() else restoreBeepStreams()
    }

    /**
     * Guarda anti-apito no instante de ligar/desligar o reconhecedor:
     * reaplica o mute dos streams do beep e muta também o toque (RING)
     * só por um instante — em alguns aparelhos o beep sai por ele — e
     * restaura em seguida, sem silenciar ligações durante o plantão.
     */
    private fun beepGuard() {
        if (!Prefs.silenceBeep(this)) return
        muteBeepStreams()
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (!am.isStreamMute(AudioManager.STREAM_RING)) {
                am.adjustStreamVolume(
                    AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0
                )
                main.postDelayed({
                    try {
                        if (running) am.adjustStreamVolume(
                            AudioManager.STREAM_RING,
                            AudioManager.ADJUST_UNMUTE, 0
                        )
                    } catch (_: Exception) {}
                }, 1100)
            }
        } catch (_: Exception) {}
    }

    private fun muteBeepStreams() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            for (stream in beepStreams) {
                if (!am.isStreamMute(stream)) {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                    mutedStreams.add(stream)
                }
            }
            Prefs.setMutedStreams(this, mutedStreams)
        } catch (_: Exception) { /* aparelho sem suporte: segue sem mute */ }
    }

    private fun restoreBeepStreams() {
        val toRestore = mutedStreams + Prefs.mutedStreams(this)
        mutedStreams.clear()
        Prefs.setMutedStreams(this, emptySet())
        if (toRestore.isEmpty()) return
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            for (stream in toRestore) {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
            }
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

    private fun buildNotification(text: String?): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, JarvisService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val talkIntent = PendingIntent.getService(
            this, 3,
            Intent(this, JarvisService::class.java).setAction(ACTION_LISTEN_ONCE),
            PendingIntent.FLAG_IMMUTABLE
        )
        val briefingIntent = PendingIntent.getService(
            this, 2,
            Intent(this, JarvisService::class.java)
                .setAction(ACTION_COMMAND)
                .putExtra(EXTRA_COMMAND, "briefing"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("JARVIS de plantão")
            .setContentText(
                text ?: if (Prefs.buttonOnly(this) &&
                    System.currentTimeMillis() > awakeUntil
                ) "Microfone desligado. Toque em Falar, senhor."
                else "Chame \"JARVIS\" para falar comigo, senhor."
            )
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Falar", talkIntent).build())
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Briefing", briefingIntent).build())
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Desligar", stopIntent).build())
            .build()
    }

    private fun updateNotification(text: String?) {
        if (!running) return
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIF_ID, buildNotification(text))
        } catch (_: Exception) {}
    }

    private fun startInForeground() {
        val notification = buildNotification(null)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (_: Exception) {
            // v13: sem permissão de microfone o Android 14+ pode recusar
            // o tipo microfone e derrubar o serviço. Tenta sem tipo para
            // o plantão continuar vivo avisando, em vez de morrer calado.
            try { startForeground(NOTIF_ID, notification) } catch (_: Exception) { }
            JarvisState.lastError =
                "O Android recusou o microfone em segundo plano — confira a permissão no painel."
        }
    }

    private fun hasMicPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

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
            // v10: voz natural sempre ativa, já na inicialização do TTS.
            applyJarvisVoice()
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { onSpeechFinished(id) }
                @Deprecated("deprecated")
                override fun onError(id: String?) { onSpeechFinished(id) }
                override fun onError(id: String?, code: Int) { onSpeechFinished(id) }
            })
        }
    }

    /**
     * v11: fala com a voz escolhida no seletor. Voz da nuvem (neural,
     * gratuita, sem chave) é o padrão porque o aparelho só tem voz
     * compacta/robótica; sem internet ou se a nuvem falhar, cai
     * sozinho para o TTS do aparelho, sem cortar a resposta.
     */
    /**
     * v20: silêncio durante o processamento e resposta final curta e
     * direta. Nada de narrar o processo; a fala final é cortada em
     * no máximo 2 frases curtas, salvo o que ele pediu longo de
     * propósito (resumo, briefing, comandos, diagnóstico).
     */
    private fun speak(
        text: String, long: Boolean = false,
        reason: String = "chamado pelo nome/comando"
    ) {
        // v29: registra POR QUE falou, pra revisão completa
        // diagnosticar qualquer fala sem chamado.
        JarvisState.lastSpeechReason = reason
        JarvisState.lastSpeechAt = System.currentTimeMillis()
        val finalText = if (long) text else shortenForSpeech(text)
        speakFinal(finalText)
    }

    private fun shortenForSpeech(text: String): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= 240) {
            val sentences = clean.split(Regex("(?<=[.!?])\\s+"))
            return if (sentences.size <= 2) clean
            else sentences.take(2).joinToString(" ")
        }
        val cut = clean.take(240)
        val lastEnd = maxOf(cut.lastIndexOf('.'), cut.lastIndexOf('!'),
            cut.lastIndexOf('?'))
        return if (lastEnd > 60) cut.substring(0, lastEnd + 1)
        else cut.substringBeforeLast(' ') + ", senhor."
    }

    private fun speakFinal(text: String) {
        val selected = Prefs.selectedVoice(this)
        if (selected.startsWith("device:")) {
            applySelectedDeviceVoice(selected)
            speakDevice(text)
            return
        }
        main.post {
            val gen = speechGen.incrementAndGet()
            speaking = true
            speakingSince = System.currentTimeMillis()
            thinking = false
            ownAudioGraceUntil = System.currentTimeMillis() + OWN_AUDIO_GRACE_MS
            JarvisState.mode = "FALANDO"
            JarvisState.lastReply = text
            JarvisState.addLog("JARVIS: $text")
            // v14: painel diz quem está falando desde o início.
            JarvisState.voiceName = CloudVoice.labelFor(selected)
            JarvisState.voiceSource = "buscando a voz do filme..."
            updateListenStatus()
            ownSpeechText = text
            bargeErrors = 0
            startBargeInListening()
            val spokeAny = AtomicBoolean(false)
            // v13: voz neural NUNCA trava a escuta. Se a nuvem não
            // começar a falar rápido, cai para o TTS do aparelho; se
            // travar no meio, encerra e volta a ouvir. A geração faz a
            // thread atrasada desistir sem tocar por cima da escuta.
            // v16: sem timer roubando a fala para o robô do aparelho;
            // a própria thread da nuvem decide o fallback no fim.
            val safetyMs = (20_000L + text.length * 160L).coerceAtMost(110_000L)
            main.postDelayed({
                if (gen == speechGen.get() && speaking) {
                    speechGen.incrementAndGet()
                    pendingUtterances = 0
                    speaking = false
                    JarvisState.addLog("Fala demorou demais: voltando a ouvir")
                    updateMode()
                    if (running) restartListening(450)
                }
            }, safetyMs)
            Thread {
                // v23 VOZ SEM CORTES ENTRE FRASES: antes ele buscava a
                // próxima frase só DEPOIS que a atual acabava — buraco
                // de silêncio no meio da resposta — e, se a nuvem
                // falhasse numa frase do meio, o resto sumia calado.
                // Agora a próxima frase é pré-buscada enquanto a atual
                // toca, e o que a nuvem não entregar é falado pela voz
                // do aparelho: resposta cortada, nunca.
                val chunks = splitForSpeech(text)
                fun fetchChunk(chunk: String, retry: Boolean): CloudVoice.Fetched? {
                    val first = try {
                        CloudVoice.fetchWithSource(this@JarvisService, selected, chunk)
                    } catch (_: Exception) { null }
                    if (first != null || !retry) return first
                    // Rede estava viva segundos atrás (frase anterior
                    // falou): uma segunda chance antes de cair pro
                    // aparelho. Na primeira frase não repete, para não
                    // dobrar a espera sem internet.
                    return try {
                        CloudVoice.fetchWithSource(this@JarvisService, selected, chunk)
                    } catch (_: Exception) { null }
                }
                var pending = java.util.concurrent.FutureTask<CloudVoice.Fetched?> {
                    fetchChunk(chunks.first(), retry = false)
                }
                Thread(pending).apply { isDaemon = true; start() }
                var remaining: String? = null
                var lastSpokenSource = CloudVoice.lastSource
                for ((index, chunk) in chunks.withIndex()) {
                    if (gen != speechGen.get()) break
                    val fetched = try { pending.get() } catch (_: Exception) { null }
                    if (gen != speechGen.get()) break
                    if (fetched == null) {
                        remaining = chunks.drop(index).joinToString(" ")
                        break
                    }
                    // Pré-busca a próxima enquanto esta toca.
                    if (index < chunks.lastIndex) {
                        val next = chunks[index + 1]
                        pending = java.util.concurrent.FutureTask<CloudVoice.Fetched?> {
                            fetchChunk(next, retry = true)
                        }
                        Thread(pending).apply { isDaemon = true; start() }
                    }
                    if (index == 0 && JarvisState.lastCommandAt > 0) {
                        JarvisState.lastReplyMs =
                            System.currentTimeMillis() - JarvisState.lastCommandAt
                        JarvisState.lastFirstWordMs = JarvisState.lastReplyMs
                        JarvisState.lastCommandAt = 0L
                    }
                    spokeAny.set(true)
                    lastSpokenSource = fetched.source
                    // Painel honesto de quem está falando, já durante
                    // a fala, com a fonte DESTA frase (v22/v23).
                    JarvisState.voiceSource = fetched.source
                    try {
                        CloudVoice.playBlocking(
                            fetched.file,
                            (16_000L + chunk.length * 180L).coerceAtMost(55_000L),
                            1f // v29: Google sem desacelerar (soava robô)
                        )
                    } catch (_: Exception) {
                        if (index < chunks.lastIndex) {
                            remaining = chunks.drop(index + 1).joinToString(" ")
                        }
                        break
                    }
                    if (index < chunks.lastIndex) {
                        try { Thread.sleep(pauseAfter(chunk)) } catch (_: Exception) { }
                    }
                }
                if (gen != speechGen.get()) return@Thread // fala substituída
                JarvisState.voiceName = CloudVoice.labelFor(selected)
                val rest = remaining
                if (rest != null) {
                    JarvisState.voiceSource = if (spokeAny.get())
                        "aparelho (nuvem caiu no meio)"
                    else "aparelho — nuvem falhou" +
                        if (CloudVoice.lastError.isNotBlank())
                            " (${CloudVoice.lastError})" else ""
                    JarvisState.addLog("Nuvem não entregou uma frase: resto na voz do aparelho")
                    main.post {
                        if (gen != speechGen.get()) return@post
                        // Sem nuvem (ou nuvem caiu no meio): o resto
                        // sai na voz do aparelho, sem perder nada.
                        speakDevice(rest)
                    }
                } else {
                    JarvisState.voiceSource = lastSpokenSource
                    main.post {
                        if (gen != speechGen.get()) return@post
                        pendingUtterances = 1
                        onSpeechFinished("jarvis-$gen-cloud")
                    }
                }
            }.start()
        }
    }

    private fun applySelectedDeviceVoice(selected: String) {
        try {
            val name = selected.removePrefix("device:")
            val voice = tts?.voices?.firstOrNull { it.name == name }
            if (voice != null) {
                tts?.voice = voice
                JarvisState.voiceName = "Aparelho — $name"
                JarvisState.voiceSource = "aparelho (escolhida no painel)"
            }
        } catch (_: Exception) { }
    }

    private fun speakDevice(text: String) {
        main.post {
            val gen = speechGen.incrementAndGet()
            speaking = true
            speakingSince = System.currentTimeMillis()
            thinking = false
            ownAudioGraceUntil = System.currentTimeMillis() + OWN_AUDIO_GRACE_MS
            JarvisState.mode = "FALANDO"
            JarvisState.lastReply = text
            JarvisState.addLog("JARVIS: $text")
            updateListenStatus()
            ownSpeechText = text
            bargeErrors = 0
            startBargeInListening()
            if (JarvisState.lastCommandAt > 0) {
                JarvisState.lastReplyMs =
                    System.currentTimeMillis() - JarvisState.lastCommandAt
                JarvisState.lastCommandAt = 0L
            }
            if (ttsReady) {
                // v10: voz JARVIS natural SEMPRE ativa, reaplicada a cada
                // fala — não depende de o Lucas ativar nada. Personalidade
                // do filme sem voz robótica: tom quase natural (forçar
                // grave demais era o que soava robô na v8), ritmo calmo,
                // voz mais humanizada do aparelho e pausas entre frases.
                // Sem clonar a voz do ator.
                applyJarvisVoice()
                val params = Bundle().apply {
                    putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                }
                // Fila, sem cortar a fala anterior no meio. Respostas
                // longas vão frase a frase, com pausa natural entre elas,
                // igual gente falando — nada de despejar tudo de uma vez.
                val chunks = splitForSpeech(text)
                chunks.forEachIndexed { index, chunk ->
                    pendingUtterances++
                    tts?.speak(
                        chunk, TextToSpeech.QUEUE_ADD, params,
                        "jarvis-$gen-$index"
                    )
                    if (index < chunks.lastIndex) {
                        pendingUtterances++
                        tts?.playSilentUtterance(
                            pauseAfter(chunk), TextToSpeech.QUEUE_ADD,
                            "jarvis-$gen-pause$index"
                        )
                    }
                }
                // Segurança: se o TTS não avisar o fim, volta a ouvir
                // mesmo assim — só a própria geração, nunca uma fala nova.
                val safetyMs = (18_000L + text.length * 140L).coerceAtMost(100_000L)
                main.postDelayed({
                    if (gen == speechGen.get() && speaking) {
                        speechGen.incrementAndGet()
                        try { tts?.stop() } catch (_: Exception) { }
                        pendingUtterances = 0
                        speaking = false
                        updateMode()
                        if (running) restartListening(450)
                    }
                }, safetyMs)
            } else {
                main.postDelayed({
                    if (gen == speechGen.get()) {
                        speaking = false
                        updateMode()
                        if (running) restartListening(450)
                    }
                }, 800)
            }
        }
    }


    /**
     * v11 execução silenciosa (pedido do Lucas): comando óbvio executa
     * sem resumo e sem explicação. Só fala se falhou ou precisa dele.
     */
    private fun speakQuiet(result: String) {
        val needsHim = listOf(
            "Não consegui", "Preciso", "Não achei", "Ainda", "qual aplicativo",
            "não tem lanterna", "Confira", "permissão"
        ).any { result.contains(it, ignoreCase = true) }
        JarvisState.lastReply = result
        JarvisState.addLog("JARVIS: $result")
        if (needsHim) speak(result)
        else if (running) restartListening(350)
    }

    private fun onSpeechFinished(utteranceId: String? = null) {
        // v13: fim de fala antiga não encerra a fala nova.
        val gen = utteranceId?.removePrefix("jarvis-")
            ?.substringBefore("-")?.toIntOrNull()
        if (gen != null && gen != speechGen.get()) return
        main.post {
            if (gen != null && gen != speechGen.get()) return@post
            if (pendingUtterances > 0) pendingUtterances--
            if (pendingUtterances > 0) return@post // ainda tem fala na fila
            if (!speaking) return@post
            speaking = false
            ownAudioGraceUntil = System.currentTimeMillis() + OWN_AUDIO_GRACE_MS
            // v29 SENTINELA ESTRITO: depois de responder a um
            // chamado, só 8s pra emendar outra pergunta; depois
            // disso, só pelo nome. Aviso autorizado (timer,
            // notificação) NÃO abre janela de conversa.
            val nowMs = System.currentTimeMillis()
            if (JarvisState.lastSpeechReason.startsWith("chamado") &&
                nowMs - lastWakeAt < 120_000L
            ) {
                awakeUntil = nowMs + FOLLOWUP_WINDOW_MS
                awakeHardCap = awakeUntil
            } else if (nowMs > awakeUntil) {
                awakeUntil = 0L
                awakeHardCap = 0L
            }
            updateMode()
            if (running) restartListening(250)
        }
    }

    private fun updateMode() {
        if (!running) {
            JarvisState.mode = "DESLIGADO"
        } else if (thinking) {
            // v32: amarelo nunca pisca/cancela — enquanto pensa,
            // o estado é PENSANDO e o pensamento segue em segundo
            // plano mesmo se a escuta estiver se recuperando.
            JarvisState.mode = "PENSANDO"
        } else if (!speaking) {
            JarvisState.mode = when {
                mediaPaused -> "SENTINELA" // v27: outro app tocando não desliga a sentinela
                System.currentTimeMillis() <= awakeUntil -> "ACORDADO"
                Prefs.buttonOnly(this) -> "BOTAO"
                else -> "SENTINELA"
            }
        }
        updateListenStatus()
    }

    /** v13: estado da escuta em pt-BR simples, para o painel. */
    private fun updateListenStatus() {
        JarvisState.micPermissionOk = hasMicPermission()
        JarvisState.listenStatus = when {
            !running -> "Desligado"
            !JarvisState.micPermissionOk -> "Microfone sem permissão"
            mediaPaused && listening && sessionReady ->
                "Ouvindo (outro app tocando, só JARVIS acorda)"
            mediaPaused -> "Reconectando a escuta"
            speaking -> "Falando"
            thinking -> "Pensando"
            Prefs.buttonOnly(this) &&
                System.currentTimeMillis() > awakeUntil ->
                "Microfone desligado (só no botão)"
            listening && sessionReady -> if (System.currentTimeMillis() <= awakeUntil)
                "Ouvindo o senhor" else "Ouvindo (esperando chamar JARVIS)"
            listening -> "Ligando o microfone"
            else -> "Reconectando a escuta"
        }
        JarvisState.recovering =
            running && JarvisState.listenStatus == "Reconectando a escuta"
    }

    // ---------- v5: não escutar outros aplicativos ----------
    // O Lucas estava no YouTube e o JARVIS ouviu o vídeo. Agora, se outro
    // app está tocando (stream de música ativo), a escuta pausa: ele não
    // acorda com o vídeo nem gasta microfone à toa. Quando o som para por
    // alguns segundos, volta a ouvir sozinho. Limite honesto: o Android não
    // diz QUAL app está tocando sem permissão extra, então a detecção é
    // "há mídia tocando" — vale para YouTube, música e jogos. A própria voz
    // do JARVIS sai no mesmo stream, por isso a detecção fica suspensa
    // enquanto ele fala/pensa e por uma folga curta depois da fala.

    private fun registerPlaybackCallback() {
        if (playbackCallback != null) return
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val callback = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(
                    configs: MutableList<AudioPlaybackConfiguration>?
                ) {
                    // Reage na hora que um vídeo começa/para, sem esperar
                    // o próximo ciclo de verificação.
                    main.post { checkOtherAppAudio() }
                }
            }
            am.registerAudioPlaybackCallback(callback, main)
            playbackCallback = callback
        } catch (_: Exception) { /* sem callback: a verificação periódica cobre */ }
    }

    private fun unregisterPlaybackCallback() {
        val callback = playbackCallback ?: return
        playbackCallback = null
        try {
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                .unregisterAudioPlaybackCallback(callback)
        } catch (_: Exception) {}
    }

    private fun otherAppPlaying(): Boolean {
        if (!Prefs.ignoreOtherApps(this)) return false
        // Nunca confundir a própria voz (ou o cérebro pensando) com vídeo.
        if (speaking || thinking) return false
        if (System.currentTimeMillis() < ownAudioGraceUntil) return false
        return try {
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive
        } catch (_: Exception) {
            false
        }
    }

    private fun checkOtherAppAudio() {
        if (!running) return
        // v27: outro app tocando NÃO desliga a escuta. A sentinela
        // continua ouvindo só o nome "JARVIS" (ambiente/vídeo é
        // descartado) e volta ao normal sozinha quando o som para.
        if (otherAppPlaying()) {
            mediaQuietSince = 0L
            if (!mediaPaused) pauseForOtherApp()
        } else if (mediaPaused) {
            // Só retoma depois do silêncio se confirmar: pausa curta entre
            // vídeos/anúncios não faz a escuta ligar e desligar.
            val now = System.currentTimeMillis()
            if (!Prefs.ignoreOtherApps(this)) {
                resumeFromMediaPause()
            } else if (mediaQuietSince == 0L) {
                mediaQuietSince = now
            } else if (now - mediaQuietSince >= MEDIA_RESUME_DELAY_MS) {
                resumeFromMediaPause()
            }
        }
    }

    private fun pauseForOtherApp() {
        mediaPaused = true
        mediaPausedSince = System.currentTimeMillis()
        mediaQuietSince = 0L
        awakeUntil = 0L
        JarvisState.mediaPlaying = true
        JarvisState.hearing = false
        JarvisState.partialHeard = ""
        JarvisState.micLevel = 0f
        JarvisState.micStatus = "ok"
        // v27: NÃO para a escuta — só fecha a janela acordada pra
        // fala do vídeo não virar comando. Sentinela segue viva.
        if (!listening && !restartPending) restartListening(300)
        updateMode()
        updateListenStatus()
        JarvisState.addLog("Outro app tocando: sentinela continua, só o nome acorda")
    }

    private fun resumeFromMediaPause() {
        if (!mediaPaused) return
        mediaPaused = false
        mediaPausedSince = 0L
        mediaQuietSince = 0L
        JarvisState.mediaPlaying = false
        JarvisState.micStatus = "ok"
        updateMode()
        updateListenStatus()
        updateNotification(null)
        JarvisState.addLog("Som parou: escuta normal de volta")
        if (running && !listening && !restartPending) restartListening(300)
    }

    // ---------- Escuta contínua ----------

    private fun startListening() {
        restartPending = false
        if (!running || listening) {
            updateListenStatus()
            return
        }
        // Falando/pensando a escuta continua só para ouvir "JARVIS" e
        // interromper na hora (v13); o resto é descartado.
        if (!hasMicPermission()) {
            // Não fica tentando o reconhecedor sem permissão: avisa e o
            // watchdog religa sozinho quando o Lucas conceder.
            JarvisState.micStatus = "sem permissão de microfone"
            JarvisState.lastError =
                "Microfone sem permissão — toque em PERMITIR MICROFONE no painel."
            updateListenStatus()
            updateNotification("Microfone sem permissão, senhor. Abra o JARVIS e toque em permitir.")
            return
        }
        // "Só no botão": mic totalmente desligado fora da janela do toque.
        if (Prefs.buttonOnly(this) &&
            System.currentTimeMillis() > awakeUntil && !speaking && !thinking
        ) {
            JarvisState.micStatus = "desligado (só no botão)"
            updateMode()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            JarvisState.micStatus = "reconhecedor indisponível"
            JarvisState.lastError = "Reconhecedor de voz indisponível neste aparelho agora."
            updateListenStatus()
            restartListening(1_500)
            return
        }
        if (recognizer == null) {
            recognizer = createBestRecognizer()
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 10)
            // v32 MIC: viés pro nome dele e comandos — o Google
            // passa a esperar "Jarvis" e capta voz normal de longe
            // sem precisar gritar (biasing, Android 13+).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putStringArrayListExtra(
                    RecognizerIntent.EXTRA_BIASING_STRINGS,
                    arrayListOf("Jarvis", "Jarvis que horas são",
                        "Jarvis revisão completa", "Jarvis calibrar microfone",
                        "Jarvis tocar curtidos no Spotify",
                        "Jarvis quanto você tá gastando de memória",
                        "Artefam", "orçamento Artefam")
                )
            }
            // v20: alguns aparelhos só entregam resultado com o pacote
            // de quem chamou declarado.
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            // v14: offline só no motor on-device. Forçar offline no
            // motor padrão sem pacote pt-BR baixado fazia a sessão
            // nascer muda ("ouvindo" com nível parado).
            if (usingOnDevice) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            // v14: silêncio curto no sentinela = ciclo rápido de
            // tentativas (wake word não fica preso numa sessão morta);
            // acordado, janela generosa para terminar o comando.
            val awakeNow = System.currentTimeMillis() <= awakeUntil
            // v17: sessões bem mais longas — falar devagar, com pausa
            // no meio, não corta; e reiniciar menos = apitar menos.
            // v18 bateria inteligente: escuta leve = sessões bem mais
            // longas e menos reinícios, wake word continua valendo.
            val light = lightListening && !awakeNow
            // v20: silêncios bem mais curtos que na v17/v18. Os valores
            // antigos (7–20s) seguravam o resultado do comando por
            // segundos depois de ele terminar de falar — parecia que o
            // microfone não funcionava. Pausa no meio da frase continua
            // tolerada pela janela acordada e pelos resultados parciais.
            // v28 VELOCIDADE: os valores da v26 (6s de silêncio +
            // sessão mínima de 9s acordado) eram o maior gargalo —
            // ele terminava de falar e esperava segundos no escuro
            // ("fica quieto"). Agora o resultado sai ~1,3–2s depois
            // que ele para, e a junção de fragmentos (queueUtterance)
            // protege a pausa no meio da frase sem segurar tudo.
            // v29 MIC+VELOCIDADE: resultado sai ~0,9-1,4s depois que
            // ele para de falar (era 1,3-2s); a junção de fragmentos
            // e os parciais protegem a pausa no meio da frase.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (awakeNow) 1400L else 2000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (awakeNow) 900L else 1300L)
            // v32: sentinela com sessão longa = menos reinícios =
            // menos buracos onde o começo da frase se perdia.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                if (awakeNow) 2000L else 8000L)
        }
        // v33: garante a rota do fone antes de cada sessão (o SCO
        // pode ter caído; fone com fio o sistema já entrega).
        HeadsetMic.refreshRoute(this)
        beepGuard()
        try {
            recognizer?.startListening(intent)
            listening = true
            sessionStartedAt = System.currentTimeMillis()
            sessionReady = false
            lastRecognizerEventAt = sessionStartedAt
            recognizerRestarts++
            if (JarvisState.micStatus != "ok") JarvisState.micStatus = "ok"
            updateListenStatus()
        } catch (_: Exception) {
            listening = false
            JarvisState.lastError = "Não consegui ligar o microfone agora; tentando de novo."
            updateListenStatus()
            restartListening(700)
        }
    }

    /**
     * v14: confere se o reconhecedor on-device tem pt-BR de verdade.
     * isOnDeviceRecognitionAvailable() sozinho não garante o idioma:
     * sem o pacote, a sessão aceita startListening e fica muda.
     * Sem pt-BR on-device, usa o motor padrão direto.
     */
    private fun checkOnDevicePortuguese() {
        if (onDevicePtChecked) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            onDevicePtChecked = true
            return
        }
        try {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
                onDevicePtChecked = true
                onDevicePtOk = false
                return
            }
            val rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            }
            rec.checkRecognitionSupport(
                intent,
                { r -> main.post(r) },
                object : android.speech.RecognitionSupportCallback {
                    override fun onSupportResult(support: android.speech.RecognitionSupport) {
                        val langs = support.supportedOnDeviceLanguages +
                            support.pendingOnDeviceLanguages
                        onDevicePtOk = langs.any {
                            it.equals("pt-BR", true) || it.startsWith("pt", true)
                        }
                        onDevicePtChecked = true
                        try { rec.destroy() } catch (_: Exception) { }
                        JarvisState.addLog(
                            if (onDevicePtOk) "Reconhecedor no aparelho tem pt-BR"
                            else "Sem pt-BR no aparelho: usando reconhecedor padrão"
                        )
                        if (!onDevicePtOk && usingOnDevice && running &&
                            !speaking && !thinking
                        ) {
                            preferOnDevice = false
                            recreateRecognizer()
                            restartListening(300)
                        }
                    }
                    override fun onError(error: Int) {
                        onDevicePtChecked = true
                        onDevicePtOk = false
                        try { rec.destroy() } catch (_: Exception) { }
                        if (usingOnDevice && running &&
                            !speaking && !thinking
                        ) {
                            preferOnDevice = false
                            recreateRecognizer()
                            restartListening(300)
                        }
                    }
                }
            )
        } catch (_: Exception) {
            onDevicePtChecked = true
            onDevicePtOk = false
        }
    }

    /**
     * Melhor reconhecedor disponível: on-device (Android 13+) quando o
     * aparelho suporta — não apita, não depende de rede e responde rápido.
     * Se ele falhar (sem pacote de idioma etc.), cai para o padrão.
     */
    private fun createBestRecognizer(): SpeechRecognizer {
        usingOnDevice = false
        if (preferOnDevice && (!onDevicePtChecked || onDevicePtOk) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            try {
                if (SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
                    val rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                    rec.setRecognitionListener(this)
                    usingOnDevice = true
                    JarvisState.micEngine = "no aparelho"
                    JarvisState.addLog("Reconhecedor no aparelho")
                    return rec
                }
            } catch (_: Exception) { /* cai para o padrão abaixo */ }
        }
        JarvisState.micEngine = "Google (padrão)"
        JarvisState.addLog("Reconhecedor padrão (Google)")
        return SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(this@JarvisService)
        }
    }

    /** v13: troca o motor após falhas seguidas, nos dois sentidos. */
    private fun switchRecognizerEngine(reason: String) {
        preferOnDevice = !usingOnDevice
        engineFailures = 0
        consecutiveErrors = 0
        JarvisState.addLog(
            "Trocando reconhecedor ($reason): agora " +
                if (preferOnDevice) "no aparelho" else "padrão (Google)"
        )
        recreateRecognizer()
    }

    private fun stopListening() {
        main.removeCallbacks(restartRunnable)
        restartPending = false
        if (!listening) return
        listening = false
        beepGuard()
        try { recognizer?.cancel() } catch (_: Exception) {}
    }

    /** Um único reinício pendente por vez, com backoff — nada de loop apertado. */
    private fun restartListening(delayMs: Long) {
        listening = false
        main.removeCallbacks(restartRunnable)
        if (Prefs.buttonOnly(this) && !speaking && !thinking) {
            // Agenda o desligamento do mic ao fim da janela do toque.
            main.removeCallbacks(buttonWindowRunnable)
            val left = awakeUntil - System.currentTimeMillis()
            if (left > 0) main.postDelayed(buttonWindowRunnable, left + 500)
            if (left <= 0) return
        }
        if (running) {
            restartPending = true
            restartScheduledAt = System.currentTimeMillis()
            JarvisState.listenRelights++
            JarvisState.listenStatus = "Reconectando a escuta"
            JarvisState.recovering = true
            main.postDelayed(restartRunnable, delayMs.coerceAtMost(2_000L))
        }
        // Se algum estado bloqueou o agendamento, o watchdog (v13)
        // percebe e religa sozinho — nada fica morto em silêncio.
    }

    /** Escuta durante fala/pensamento só para ouvir o chamado "JARVIS". */
    private fun startBargeInListening() {
        if (!running || listening || restartPending) return
        if (!hasMicPermission()) return
        restartListening(350)
    }

    /** O que foi ouvido é só o eco da própria fala? */
    private fun isOwnEcho(heard: String): Boolean {
        val own = normalize(ownSpeechText)
        if (own.isBlank()) return false
        val h = normalize(heard)
        if (h.isBlank()) return false
        if (own.contains(h)) return true
        // v29: sobreposição de palavras — o reconhecedor ouve a
        // própria voz picotada e fora de ordem; 60%+ das palavras
        // ouvidas dentro da fala dele = eco, não comando.
        val ownWords = own.split(' ').toSet()
        val heardWords = h.split(' ').filter { it.length > 2 }
        if (heardWords.size < 2) return false
        val hits = heardWords.count { it in ownWords }
        return hits.toFloat() / heardWords.size >= 0.6f
    }

    /**
     * v13: chamar "JARVIS" cancela o que ele está fazendo agora —
     * fala (nuvem e aparelho), fila de fala e pensamento/resposta
     * anterior — e abre escuta imediata para o novo comando, sem
     * resumo nem explicação. Agentes em segundo plano (timer,
     * lembrete, pedido pra Gi) continuam rodando.
     */
    private fun interruptCurrent(openListen: Boolean = true) {
        taskGen.incrementAndGet()
        speechGen.incrementAndGet()
        CloudVoice.stopCurrent()
        try { tts?.stop() } catch (_: Exception) { }
        speaking = false
        thinking = false
        pendingUtterances = 0
        ownSpeechText = ""
        if (foregroundAgentId != 0) {
            JarvisState.finishAgent(foregroundAgentId, "cancelada")
            foregroundAgentId = 0
        }
        // v27: agentes em segundo plano NÃO são cancelados pelo
        // chamado; só a fala/pensamento de primeiro plano para e a
        // escuta abre pro novo comando. O resultado dos agentes é
        // entregue quando a conversa liberar (pendingAgentReply).
        foregroundCompoundId = 0
        awakeUntil = System.currentTimeMillis() + AWAKE_WINDOW_MS
        awakeHardCap = awakeUntil + AWAKE_HARD_EXTRA_MS
        JarvisState.addLog("Interrompido pelo chamado: focando no novo comando")
        updateMode()
        if (openListen && running) {
            listening = false
            try { recognizer?.cancel() } catch (_: Exception) { }
            restartListening(250)
        }
    }

    /** Só falar se a tarefa não foi cancelada pelo chamado. */
    private fun speakIfCurrent(
        gen: Int, agentId: Int, text: String, long: Boolean = false,
        reason: String = "chamado pelo nome/comando"
    ) {
        if (gen != taskGen.get()) {
            JarvisState.finishAgent(agentId, "cancelada")
            return
        }
        JarvisState.finishAgent(agentId, "concluída")
        speak(text, long, reason)
    }

    /**
     * v13: sessão limpa sob demanda ("Falar agora"/"Ligar plantão").
     * Destrava fala, pensamento e pausa de mídia, recria o reconhecedor
     * e volta a ouvir na hora. Sem permissão, avisa claro em vez de
     * fingir que ouviu.
     */
    private fun forceCleanListen(origin: String) {
        taskGen.incrementAndGet()
        speechGen.incrementAndGet()
        CloudVoice.stopCurrent()
        try { tts?.stop() } catch (_: Exception) { }
        if (foregroundAgentId != 0) {
            JarvisState.finishAgent(foregroundAgentId, "cancelada")
            foregroundAgentId = 0
        }
        speaking = false
        thinking = false
        pendingUtterances = 0
        mediaPaused = false
        mediaPausedSince = 0L
        mediaQuietSince = 0L
        JarvisState.mediaPlaying = false
        awakeUntil = System.currentTimeMillis() + AWAKE_WINDOW_MS
        awakeHardCap = awakeUntil + AWAKE_HARD_EXTRA_MS
        consecutiveErrors = 0
        engineFailures = 0
        watchdogAttempts = 0
        recreateRecognizer()
        main.removeCallbacks(buttonWindowRunnable)
        main.postDelayed(buttonWindowRunnable, AWAKE_WINDOW_MS + 500)
        JarvisState.addLog("$origin: sessão de escuta limpa")
        if (!hasMicPermission()) {
            JarvisState.micStatus = "sem permissão de microfone"
            JarvisState.lastError =
                "Microfone sem permissão — toque em PERMITIR MICROFONE no painel."
            updateMode()
            updateListenStatus()
            updateNotification("Microfone sem permissão, senhor. Abra o JARVIS e toque em permitir.")
            return
        }
        JarvisState.micStatus = "ok"
        JarvisState.lastError = ""
        updateMode()
        updateNotification(null)
        restartListening(200)
    }

    /**
     * v13: vigia do plantão. A cada poucos segundos confere se a
     * escuta deveria estar ligada; se não estiver (e não houver erro
     * fatal como falta de permissão), religa sozinho com backoff e
     * sem apito (anti-apito reaplicado no startListening). Também
     * destrava fala/pensamento/pausa presos e sessão de escuta morta.
     */
    private var lastInstantSpokenAt = 0L

    /**
     * v17: aviso instantâneo de notificação. Fala curto na hora,
     * sem interromper conversa/fala em andamento (espera terminar),
     * respeitando o não perturbe e o interruptor do painel.
     * Nunca lê o conteúdo no aviso e nunca responde sozinho.
     */
    private fun drainInstantNotifications() {
        if (!Prefs.notifyInstant(this)) {
            JarvisState.drainInstant()
            return
        }
        if (speaking || thinking || mediaPaused) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        if (nm.currentInterruptionFilter !=
            NotificationManager.INTERRUPTION_FILTER_ALL
        ) {
            // Não perturbe ligado: guarda silêncio (fica em
            // "ler notificações"), sem falar nada.
            JarvisState.drainInstant()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastInstantSpokenAt < 8_000L) return
        val items = JarvisState.drainInstant()
        if (items.isEmpty()) return
        lastInstantSpokenAt = now
        val (app, title) = items.first()
        val extra = if (items.size > 1) " E mais ${items.size - 1}." else ""
        val who = title.trim().takeIf {
            it.isNotBlank() && !it.equals(app, ignoreCase = true) &&
                it.length <= 40
        }
        speak(
            if (who != null) "Mensagem de $who no $app, senhor.$extra"
            else "Chegou notificação no $app, senhor.$extra",
            reason = "notificação instantânea (ligada por você)"
        )
    }

    /** v18 bateria inteligente: tela apagada há 30+ min e sentinela
     *  quieto = escuta leve (sessões longas, menos reinícios), sem
     *  perder a wake word. Acordou/falou/tela ligou, volta ao normal. */
    private fun updateLightListening() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val now = System.currentTimeMillis()
        if (pm.isInteractive) screenOffSince = 0L
        else if (screenOffSince == 0L) screenOffSince = now
        val shouldLight = Prefs.smartBattery(this) && !pm.isInteractive &&
            screenOffSince > 0 && now - screenOffSince > 30 * 60_000L &&
            now > awakeUntil && !speaking && !thinking && !mediaPaused &&
            !Prefs.buttonOnly(this)
        if (shouldLight != lightListening) {
            lightListening = shouldLight
            JarvisState.lightListening = shouldLight
            JarvisState.addLog(
                if (shouldLight) "Bateria inteligente: escuta leve"
                else "Bateria inteligente: escuta normal"
            )
        }
    }

    private fun watchdogTick() {
        if (!running) return
        updateLightListening()
        drainInstantNotifications()
        val now = System.currentTimeMillis()
        // Permissão voltou? Retoma sozinho. Sumiu? Avisa, sem morrer.
        if (!hasMicPermission()) {
            if (JarvisState.micPermissionOk) {
                JarvisState.addLog("Permissão de microfone sumiu")
                updateNotification("Microfone sem permissão, senhor. Abra o JARVIS e toque em permitir.")
            }
            listening = false
            updateListenStatus()
            return
        }
        if (!JarvisState.micPermissionOk) {
            JarvisState.micPermissionOk = true
            JarvisState.lastError = ""
            JarvisState.micStatus = "ok"
            JarvisState.addLog("Permissão de microfone concedida: retomando a escuta")
            updateNotification(null)
            if (!speaking && !thinking) restartListening(300)
        }
        // Fala presa (nuvem/TTS travado): encerra e volta a ouvir.
        if (speaking && speakingSince > 0 && now - speakingSince > 120_000L) {
            speechGen.incrementAndGet()
            try { tts?.stop() } catch (_: Exception) { }
            speaking = false
            pendingUtterances = 0
            JarvisState.addLog("Watchdog: fala presa encerrada")
        }
        // v32 CONTINUIDADE: pensamento demorado NUNCA é descartado
        // pelo watchdog — ele continua em segundo plano e a
        // resposta sai quando ficar pronta. Só registra e garante
        // a escuta de interrupção de pé.
        if (thinking && thinkingSince > 0 &&
            now - thinkingSince > THINKING_CAP_MS
        ) {
            JarvisState.addLog(
                "Watchdog: pensamento longo segue em segundo plano")
            thinkingSince = now
            if (!listening && !restartPending) restartListening(300)
        }
        // v27: plantão ligado = escuta sempre. Outro app tocando,
        // fala/pensamento e erros seguidos NUNCA são motivo pra
        // desistir de ouvir; só o modo botão fora da janela para.
        val shouldListen =
            !(Prefs.buttonOnly(this) && now > awakeUntil && !speaking && !thinking)
        if (!shouldListen) {
            watchdogAttempts = 0
            if (!speaking && !thinking) updateMode() else updateListenStatus()
            return
        }
        // v14: sessão "ouvindo" mas morta — sem ready/RMS/parcial.
        // Nasceu morta (6s sem sinal) ou morreu no meio (12s): mata,
        // religa em 300ms e troca de motor após repetições. Nunca
        // fica "ouvindo" de mentira no painel.
        val sessionAge = if (sessionStartedAt > 0) now - sessionStartedAt else 0L
        val noSignalFor = if (lastRecognizerEventAt > 0) now - lastRecognizerEventAt else 0L
        if (listening && ((sessionAge > SESSION_READY_CAP_MS && !sessionReady) ||
                (sessionReady && noSignalFor > LISTEN_SILENCE_CAP_MS))
        ) {
            deadSessions++
            JarvisState.addLog(
                "Watchdog: sessão de escuta morta (sem sinal há " +
                    "${noSignalFor / 1000}s), religando sozinho"
            )
            JarvisState.lastError = "A escuta travou e foi religada sozinha."
            listening = false
            if (deadSessions >= DEAD_SESSION_LIMIT) {
                deadSessions = 0
                switchRecognizerEngine("sessões mortas")
            } else {
                recreateRecognizer()
            }
            restartListening(300)
            return
        }
        if (!listening && restartPending &&
            now - restartScheduledAt > 4_000L
        ) {
            // Reinício agendado que nunca rodou: força agora.
            JarvisState.addLog("Watchdog: reinício preso, forçando a escuta")
            restartPending = false
            startListening()
        } else if (!listening && !restartPending) {
            watchdogAttempts++
            val backoff = minOf(400L * watchdogAttempts, 2_000L)
            JarvisState.addLog("Watchdog: escuta parada, religando (tentativa $watchdogAttempts)")
            updateListenStatus()
            restartListening(backoff)
        } else if (listening) {
            watchdogAttempts = 0
        }
        updateListenStatus()
    }

    /** Erro do reconhecedor em pt-BR simples, para o painel. */
    private fun recognizerErrorText(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "Microfone sem permissão — toque em PERMITIR MICROFONE no painel."
        SpeechRecognizer.ERROR_AUDIO -> "Erro de áudio do microfone; religando a escuta."
        SpeechRecognizer.ERROR_CLIENT -> "O reconhecedor travou; religando a escuta."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Reconhecedor ocupado; tentando de novo."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "Sem rede para reconhecer a voz agora; tentando de novo."
        SpeechRecognizer.ERROR_SERVER -> "Serviço de voz fora do ar agora; tentando de novo."
        12, 13 -> "Reconhecedor no aparelho sem idioma pt-BR; trocando o motor."
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "" // silêncio normal, não é erro para mostrar
        else -> "Erro no microfone (código $error); religando a escuta."
    }

    private fun recreateRecognizer() {
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        listening = false
    }

    // ---------- RecognitionListener ----------

    override fun onReadyForSpeech(params: Bundle?) {
        consecutiveErrors = 0
        engineFailures = 0
        deadSessions = 0
        sessionReady = true
        lastRecognizerEventAt = System.currentTimeMillis()
        JarvisState.lastError = ""
        updateListenStatus()
    }

    override fun onBeginningOfSpeech() {
        lastRecognizerEventAt = System.currentTimeMillis()
        // Sentinela estrito: antes do chamado, nada é mostrado.
        if (!speaking && !thinking &&
            System.currentTimeMillis() <= awakeUntil
        ) JarvisState.hearing = true
    }

    override fun onRmsChanged(rmsdB: Float) {
        // v14: RMS é sinal de vida da sessão mesmo no sentinela
        // (o nível continua escondido até o chamado, privacidade).
        lastRecognizerEventAt = System.currentTimeMillis()
        sessionReady = true
        deadSessions = 0
        // v32 MIC: nível real pra diagnóstico/calibração. Pico com
        // decaimento lento; ruído acompanha o fundo quieto.
        val nowRms = System.currentTimeMillis()
        micPeakRmsDb = maxOf(rmsdB, micPeakRmsDb - 0.05f)
        if (rmsdB >= micPeakRmsDb - 0.1f) micPeakAt = nowRms
        if (micNoiseRmsDb < -80f || rmsdB < micNoiseRmsDb + 1.5f) {
            micNoiseRmsDb = micNoiseRmsDb * 0.98f + rmsdB * 0.02f
        }
        if (calibratingMic && rmsdB > calibrationPeakDb) {
            calibrationPeakDb = rmsdB
        }
        detectClaps(rmsdB)
        // Sentinela estrito: nível do mic só aparece depois do chamado.
        if (System.currentTimeMillis() > awakeUntil && !speaking) {
            JarvisState.micLevel = 0f
            return
        }
        // rmsdB costuma vir entre -2 (silêncio) e ~10 (fala forte).
        val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        smoothedLevel = if (level > smoothedLevel) smoothedLevel * 0.35f + level * 0.65f else smoothedLevel * 0.75f + level * 0.25f
        JarvisState.micLevel = smoothedLevel
        JarvisState.micLevelAt = System.currentTimeMillis()
    }

    override fun onBufferReceived(buffer: ByteArray?) {}

    override fun onEndOfSpeech() {
        lastRecognizerEventAt = System.currentTimeMillis()
        JarvisState.hearing = false
    }

    override fun onError(error: Int) {
        listening = false
        lastRecognizerEventAt = System.currentTimeMillis()
        JarvisState.hearing = false
        // v32 CONTINUIDADE: queda do reconhecedor não apaga o que
        // já foi ouvido nem cancela pensamento em andamento. O
        // parcial acordado é salvo e juntado ao próximo resultado.
        if (System.currentTimeMillis() <= awakeUntil &&
            JarvisState.partialHeard.isNotBlank() &&
            !containsWakeWord(JarvisState.partialHeard)
        ) {
            salvagedPartial = JarvisState.partialHeard
        }
        if (System.currentTimeMillis() > awakeUntil) {
            JarvisState.partialHeard = ""
        }
        val text = recognizerErrorText(error)
        if (text.isNotBlank()) JarvisState.lastError = text
        if (speaking || thinking) {
            // Escuta de interrupção caiu (eco/ruído/mídia): religa
            // sempre, sem teto de tentativas — desistir aqui era
            // uma das rotas de "ele para toda hora" (v27).
            bargeErrors++
            restartListening(minOf(500L + bargeErrors * 100L, 2_000L))
            updateListenStatus()
            return
        }
        consecutiveErrors++
        val serious = error == SpeechRecognizer.ERROR_AUDIO ||
            error == SpeechRecognizer.ERROR_CLIENT ||
            error == SpeechRecognizer.ERROR_SERVER ||
            error == SpeechRecognizer.ERROR_NETWORK ||
            error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
            error == 12 || error == 13
        if (serious) {
            engineFailures++
            // v13: falhou N vezes seguidas neste motor -> troca para o
            // outro (on-device <-> padrão), nos dois sentidos, e
            // registra qual está em uso. Nenhum motor é banido.
            if (engineFailures >= ENGINE_FAIL_LIMIT ||
                ((error == 12 || error == 13) && usingOnDevice)
            ) {
                switchRecognizerEngine("falhas seguidas")
                restartListening(450)
                return
            }
        }
        when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                JarvisState.micPermissionOk = false
                JarvisState.micStatus = "sem permissão de microfone"
                JarvisState.addLog("Microfone sem permissão")
                updateListenStatus()
                updateNotification("Microfone sem permissão, senhor. Abra o JARVIS e toque em permitir.")
                if (!permissionErrorSpoken) {
                    permissionErrorSpoken = true
                    speak("Permissão do microfone negada, senhor. Abra o painel e toque em permitir.")
                }
                // Sem loop cego: o watchdog religa ao conceder.
            }
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                try { recognizer?.cancel() } catch (_: Exception) {}
                restartListening(700)
            }
            SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_CLIENT -> {
                JarvisState.micStatus = "reiniciando reconhecedor"
                updateListenStatus()
                recreateRecognizer()
                restartListening(900)
            }
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_SERVER -> {
                JarvisState.micStatus = "sem rede para reconhecer"
                updateListenStatus()
                // Sem rede: troca para o motor do aparelho se houver,
                // em vez de insistir no motor que precisa de internet.
                if (!usingOnDevice) switchRecognizerEngine("sem rede")
                restartListening(1_200)
            }
            else -> { // NO_MATCH / SPEECH_TIMEOUT: silêncio normal
                val awake = System.currentTimeMillis() <= awakeUntil
                if (consecutiveErrors > 8) {
                    recreateRecognizer()
                    consecutiveErrors = 0
                    restartListening(1_200)
                } else if (awake) {
                    // Acordado: volta quase na hora para não perder a
                    // continuação do comando falado devagar.
                    restartListening(200L + minOf(consecutiveErrors * 80L, 500L))
                } else {
                    // Sentinela: volta a ouvir quase na hora — wake
                    // word não pode ficar segundos surdo (v17: 180ms).
                    restartListening(60L + minOf(consecutiveErrors * 40L, 250L))
                }
            }
        }
    }

    // v29 velocidade: comando conhecido completo no parcial estável
    // executa sem esperar o silêncio final; o resultado final igual
    // é descartado pra não executar duas vezes.
    @Volatile private var fastPathText = ""
    @Volatile private var fastPathAt = 0L
    private var pendingFastText = ""
    private val fastPathRunnable = Runnable {
        val cmd = pendingFastText
        pendingFastText = ""
        if (cmd.isBlank() || speaking || thinking) return@Runnable
        fastPathText = cmd
        fastPathAt = System.currentTimeMillis()
        if (JarvisState.lastCommandAt == 0L) {
            JarvisState.lastCommandAt = fastPathAt
        }
        JarvisState.lastHeard = cmd
        JarvisState.addLog("Você: $cmd")
        queueUtterance(cmd)
    }
    private val fastPathCommands = setOf(
        "que horas sao", "que horas", "que dia e hoje", "revisao completa",
        "que versao voce esta", "status dos agentes", "quantos agentes",
        "liga a lanterna", "desliga a lanterna", "quanto ta a bateria",
        "como ta a bateria", "bateria", "resumo do dia", "resumo da manha"
    )

    override fun onPartialResults(partialResults: Bundle?) {
        lastRecognizerEventAt = System.currentTimeMillis()
        if (speaking || thinking) {
            // v32 CONTINUIDADE: parcial NUNCA cancela o pensamento
            // (era o amarelo cortando no meio: TV/eco/ambiente com
            // variante do nome matava a tarefa). Só o resultado
            // FINAL com o nome troca de tarefa.
            return
        }
        val texts = partialResults
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            .orEmpty()
        val now = System.currentTimeMillis()
        val awake = now <= awakeUntil
        val wakePartial = texts.any { containsWakeWord(it) && !isOwnEcho(it) }
        // v32 MIC: parcial com o nome ABRE a janela de conversa
        // na hora — de longe o resultado final às vezes vem sem o
        // nome (cortado/mastigado) e o comando se perdia. Janela
        // aberta não fala sozinha: só aceita o comando seguinte.
        if (wakePartial) {
            JarvisState.hearing = true
            if (!awake) {
                partialWakeAt = now
                lastWakeAt = now
                awakeUntil = now + AWAKE_WINDOW_MS
                awakeHardCap = awakeUntil + AWAKE_HARD_EXTRA_MS
            }
        }
        if (awake && texts.any { it.isNotBlank() && !isOwnEcho(it) }) {
            awakeUntil = minOf(now + AWAKE_WINDOW_MS, awakeHardCap)
        }
        if (awake || wakePartial) {
            JarvisState.partialHeard =
                texts.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (pendingUtterance.isNotBlank() &&
                texts.any { it.isNotBlank() && !containsWakeWord(it) }
            ) {
                main.removeCallbacks(utteranceFlush)
                main.postDelayed(utteranceFlush, 700L)
            }
            // Fast-path: comando conhecido completo e estável.
            val candidate = texts.map { stripWakeWord(it) }
                .firstOrNull { it in fastPathCommands }
            if (candidate != null && (awake || wakePartial)) {
                if (candidate != pendingFastText) {
                    pendingFastText = candidate
                    main.removeCallbacks(fastPathRunnable)
                    main.postDelayed(fastPathRunnable, 400L)
                }
            } else if (pendingFastText.isNotBlank()) {
                pendingFastText = ""
                main.removeCallbacks(fastPathRunnable)
            }
        } else {
            // Sentinela: conversa do ambiente é descartada na hora.
            JarvisState.partialHeard = ""
            JarvisState.hearing = false
        }
    }

    override fun onResults(results: Bundle?) {
        lastRecognizerEventAt = System.currentTimeMillis()
        engineFailures = 0
        listening = false
        JarvisState.hearing = false
        JarvisState.partialHeard = ""
        // v27: resultado com outro app tocando não mata a sessão:
        // sem o nome, é ambiente e a escuta religa no fim.
        if (speaking || thinking) {
            val texts = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                .orEmpty().filter { it.isNotBlank() }
            val called = texts.firstOrNull {
                containsWakeWord(it) && !isOwnEcho(it)
            }
            if (called != null) {
                val command = stripWakeWord(called)
                val interruptOnly = command.isBlank() ||
                    command in setOf("para", "cancela", "chega", "silencio", "espera")
                interruptCurrent(openListen = interruptOnly)
                if (!interruptOnly) {
                    JarvisState.lastHeard = called
                    JarvisState.addLog("Você: $called")
                    handleCommand(command)
                }
            } else {
                // Era só eco/ambiente: mantém escuta de interrupção.
                restartListening(600)
            }
            return
        }
        consecutiveErrors = 0
        JarvisState.micStatus = "ok"
        val texts = results
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            .orEmpty()
            .filter { it.isNotBlank() }
        // v28 CAPTAÇÃO: entre as alternativas, escolhe a melhor —
        // a que contém o chamado "JARVIS" ou um comando conhecido
        // (de longe a 1ª opção costuma vir errada e a certa está
        // na lista). Empate: a primeira do reconhecedor.
        val knownWords = listOf("artefam", "orcamento", "revisao",
            "versao", "agentes", "vivo", "palmas", "plantao",
            "resumo", "lanterna", "cotacao", "cancela", "bateria")
        fun altScore(text: String): Int {
            val n = normalize(text)
            var score = 0
            if (containsWakeWord(text)) score += 4
            if (knownWords.any { n.contains(it) }) score += 2
            return score
        }
        var heard = texts.maxByOrNull { altScore(it) }
            ?.takeIf { altScore(it) > 0 } ?: texts.firstOrNull()
        // v32: sessão anterior caiu no meio da frase — o pedaço
        // salvo entra na frente, sem recomeçar do zero.
        if (salvagedPartial.isNotBlank()) {
            val salvo = salvagedPartial
            salvagedPartial = ""
            if (heard != null && !normalize(heard).contains(
                    normalize(salvo).take(18)) &&
                System.currentTimeMillis() <= awakeUntil
            ) {
                heard = "$salvo $heard"
            }
        }
        if (heard != null) JarvisState.lastCaptureAt = System.currentTimeMillis()
        // v18: confiança do reconhecedor na alternativa escolhida
        // (base da calibração "só minha voz"; pode vir ausente).
        lastConfidence = try {
            val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
            val idx = if (heard != null) texts.indexOf(heard) else -1
            if (scores != null && idx in scores.indices) scores[idx] else -1f
        } catch (_: Exception) { -1f }
        if (heard != null) {
            handleHeard(heard)
        } else if (System.currentTimeMillis() <= awakeUntil &&
            pendingUtterance.isBlank()
        ) {
            // v28: acordado e não entendeu nada = pede pra repetir
            // curto, em vez de ficar quieto (relato do Lucas).
            askRepeatOnce()
        }
        if (running && !speaking && !thinking) restartListening(120)
    }

    override fun onEvent(eventType: Int, params: Bundle?) {}

    // ---------- Cérebro local + comandos ----------

    private fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale("pt", "BR")), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    // Grafias que o reconhecedor costuma devolver para "JARVIS", incluindo
    // qualquer palavra começando com jarv-/charv- (jarviss, jarvys...).
    // v28: variantes de longe/ruído que o reconhecedor devolve
    // pro nome dele (djavis, jarbis, garvis, já vis...). Sem
    // palavra comum da casa pra não disparar com TV/conversa.
    // v29 SENTINELA ESTRITO: só variantes próximas do nome. Os
    // prefixos abertos (jarv\\w*, charv\\w*, javis\\w*) disparavam
    // com TV/conversa ("falando sem eu chamar").
    private val wakeRegex = Regex(
        "\\b(jarvis|jarviss|jarviz|jarves|jervis|djavis|jarbis|" +
            "garvis|jarvins|jar vis|dja vis|jarvi|ja vis|javir|" +
            "jarvim|djarvis)\\b"
    )

    private fun containsWakeWord(text: String): Boolean =
        wakeRegex.containsMatchIn(normalize(text))

    private fun stripWakeWord(text: String): String =
        normalize(text).replace(wakeRegex, " ")
            .replace(Regex("\\s+"), " ").trim()

    private fun handleHeard(heard: String) {
        val now = System.currentTimeMillis()
        // v29: eco da própria voz nunca vira comando.
        if (isOwnEcho(heard)) return
        val called = containsWakeWord(heard)
        val awake = now <= awakeUntil
        if (!called && !awake) return // sentinela: ignora conversa alheia
        if (called) lastWakeAt = now
        // v18 calibração "só minha voz": guarda a confiança de 3
        // chamados do Lucas e ajusta a sensibilidade a partir dela.
        if (calibratingVoice && called) {
            calibrationSamples.add(if (lastConfidence >= 0) lastConfidence else 0.7f)
            awakeUntil = now + AWAKE_WINDOW_MS
            awakeHardCap = awakeUntil + AWAKE_HARD_EXTRA_MS
            if (calibrationSamples.size < 3) {
                speak("Ouvi, senhor. Chame JARVIS de novo.")
            } else {
                calibratingVoice = false
                val avg = calibrationSamples.average().toFloat()
                Prefs.setWakeThreshold(this, avg - 0.18f)
                Prefs.setOnlyMyVoice(this, true)
                calibrationSamples.clear()
                speak("Calibrado, senhor. Só minha voz ligado.")
            }
            return
        }
        // v32 MIC: calibração guiada medindo o nível real da voz
        // normal dele (sem gritar) e ajustando a sensibilidade.
        if (calibratingMic && called) {
            calibrationCalls++
            awakeUntil = now + AWAKE_WINDOW_MS
            awakeHardCap = awakeUntil + AWAKE_HARD_EXTRA_MS
            if (calibrationCalls < 3) {
                speak("Ouvi, senhor. Chame JARVIS de novo, voz normal.")
            } else {
                calibratingMic = false
                val pico = calibrationPeakDb
                Prefs.setMicCalibratedPeak(this, pico)
                // Voz quieta calibrada = limiar do só-minha-voz
                // desce junto, pra nunca exigir grito.
                if (pico < 2f) Prefs.setWakeThreshold(this, 0.3f)
                val nivel = when {
                    pico < -1f -> "bem baixo"
                    pico < 3f -> "baixo, mas dá pra trabalhar"
                    pico < 7f -> "bom"
                    else -> "forte"
                }
                speak(
                    "Calibrado, senhor. Sua voz normal chegou em " +
                        "nível $nivel aqui. Ajustei a escuta pra esse " +
                        "nível: não precisa gritar, é só chamar JARVIS " +
                        "em voz normal. Se estiver longe do celular, " +
                        "deixar ele com a tela pra cima ajuda muito.",
                    long = true
                )
            }
            return
        }
        // v18: chamado fraco demais no modo só minha voz é ignorado
        // (sensibilidade calibrada, não biometria — ver Prefs).
        if (called && !awake && Prefs.onlyMyVoice(this) &&
            lastConfidence >= 0 && lastConfidence < Prefs.wakeThreshold(this)
        ) {
            JarvisState.addLog("Chamado fraco ignorado (só minha voz)")
            return
        }

        val command = stripWakeWord(heard)
        // Fast-path já executou este comando pelo parcial.
        if (command == fastPathText && now - fastPathAt < 4_000L) return
        JarvisState.lastHeard = heard
        JarvisState.addLog("Você: $heard")
        if (JarvisState.lastCommandAt == 0L) JarvisState.lastCommandAt = now
        if (called) {
            awakeHardCap = now + AWAKE_WINDOW_MS + AWAKE_HARD_EXTRA_MS
            awakeUntil = now + AWAKE_WINDOW_MS
        } else {
            awakeUntil = minOf(now + AWAKE_WINDOW_MS, awakeHardCap)
        }
        updateMode()

        if (command.isBlank()) {
            // v26: chamou só o nome = saudação curta por horário,
            // com o hábito aprendido quando houver, no máximo uma
            // vez por período do dia. Sem encher: escuta continua
            // aberta para ele falar no tempo dele.
            updateMode()
            greetByHourOnce()
            return
        }
        queueUtterance(command)
    }

    private fun handleCommand(rawCommand: String) {
        // v28 CAPTAÇÃO: correção de comandos conhecidos que o
        // reconhecedor costuma ouvir errado (nome da empresa,
        // revisão, versão, agentes, Vivo).
        var command = rawCommand
            .replace(Regex("\\b(arte fam|artefa|artefaa|arte fan)\\b"), "artefam")
            .replace(Regex("\\b(revisao completa|revisao conpleta|revisao completa do jarvis)\\b"), "revisao completa")
            .replace(Regex("\\b(que versao voce esta|qual versao voce esta|em que versao estamos|que versao nos estamos)\\b"), "que versao voce esta")
            .replace(Regex("\\b(status dos agente|status de agentes|quantos agente trabalhando)\\b"), "status dos agentes")
            .replace(Regex("\\b(bloqueio da vivo|bloqueio vivo|liga o bloqueio)\\b"), "liga o bloqueio da vivo")
            .replace(Regex("\\b(orcamento artefam|orcamento da artefam)\\b"), "orcamento artefam")
        // v31: confirmação da resposta ditada vem ANTES do
        // "cancela" genérico. "envia" envia; "cancela" descarta.
        if (pendingReply != null) {
            val (msg, text) = pendingReply!!
            when (command) {
                "envia", "enviar", "manda", "pode enviar", "envia sim" -> {
                    pendingReply = null
                    val ok = Messages.sendReply(this, msg, text)
                    speak(
                        if (ok) "Enviado no ${msg.app}, senhor."
                        else "Não consegui enviar pela notificação, senhor. " +
                            "Diga abrir conversa que eu abro pra você."
                    )
                    return
                }
                "cancela", "cancelar", "nao envia", "descarta" -> {
                    pendingReply = null
                    speak("Resposta descartada, senhor. Nada foi enviado.")
                    return
                }
            }
        }
        // v33: restaurar backup só com o sim dele na hora.
        if (pendingRestore) {
            when (command) {
                "restaura", "restaurar", "sim", "pode", "confirmo",
                "pode restaurar", "restaura sim" -> {
                    pendingRestore = false
                    speak("Restaurando o backup, senhor.")
                    Thread {
                        val fala = try { Sync.restoreNow(this) }
                            catch (_: Exception) {
                                "Não consegui restaurar agora, senhor."
                            }
                        main.post { speak(fala, long = true) }
                    }.apply { isDaemon = true; start() }
                    return
                }
                "cancela", "cancelar", "nao", "nao restaura",
                "deixa pra la" -> {
                    pendingRestore = false
                    speak("Restauração cancelada, senhor. Nada mudou.")
                    return
                }
            }
        }
        // v31: autorização da ligação ("liga pra minha mãe" ->
        // ele confirma quem é -> Lucas autoriza -> liga).
        if (pendingCall != null) {
            val (name, number) = pendingCall!!
            when (command) {
                "liga", "pode ligar", "autorizo", "sim", "pode",
                "liga sim", "confirmo" -> {
                    pendingCall = null
                    val direct = PhoneControl.callNow(this, number)
                    if (direct) {
                        // Viva-voz logo que a chamada conecta.
                        main.postDelayed({
                            try {
                                val am = getSystemService(
                                    Context.AUDIO_SERVICE
                                ) as android.media.AudioManager
                                @Suppress("DEPRECATION")
                                am.isSpeakerphoneOn = true
                            } catch (_: Exception) { }
                        }, 2_500)
                        speak("Ligando pra $name, senhor.")
                    } else {
                        speak(
                            "Abri o telefone com o número de $name, " +
                                "senhor. Toque em ligar, e autorize " +
                                "o telefone quando eu pedir pra " +
                                "ligar direto da próxima vez.",
                            long = true
                        )
                        openPanelRequest("call")
                    }
                    return
                }
                "cancela", "cancelar", "nao liga", "desiste" -> {
                    pendingCall = null
                    speak("Ligação cancelada, senhor. Não liguei.")
                    return
                }
            }
        }
        // v33: fone como microfone — diagnóstico e troca por voz.
        if (command.contains("qual microfone") ||
            command.contains("que microfone") ||
            command.contains("microfone voce ta usando") ||
            command.contains("microfone voce esta usando")
        ) {
            HeadsetMic.refreshRoute(this)
            speak(HeadsetMic.statusSpeech(this), long = true)
            return
        }
        if (command.contains("microfone do fone") ||
            command.contains("usar o fone") ||
            command.contains("usa o fone")
        ) {
            Prefs.setHeadsetMic(this, true)
            HeadsetMic.refreshRoute(this)
            restartListening(300)
            speak(HeadsetMic.statusSpeech(this), long = true)
            return
        }
        if (command.contains("microfone do celular")) {
            Prefs.setHeadsetMic(this, false)
            HeadsetMic.releaseRoute(this)
            restartListening(300)
            speak(
                "Voltei pro microfone do celular, senhor. " +
                    "O fone fica só pra música.",
                long = true
            )
            return
        }
        // v33: sincronização e backup por voz.
        if (command.contains("restaurar backup") ||
            command.contains("restaura o backup") ||
            command.contains("voltar o backup")
        ) {
            if (!AgentServer.configured(this)) {
                speak(
                    "Sem servidor configurado não há backup, senhor. " +
                        "Conecte no servidor do notebook primeiro.",
                    long = true
                )
            } else {
                pendingRestore = true
                speak(
                    "Isso volta memória e ajustes pra última foto " +
                        "guardada no servidor, senhor. Diga restaura " +
                        "pra confirmar, ou cancela.",
                    long = true
                )
            }
            return
        }
        if (command.contains("fazer backup") ||
            command.contains("faz backup") ||
            command.contains("faz um backup") ||
            command == "backup"
        ) {
            speak("Fazendo backup no servidor, senhor.")
            Thread {
                val fala = try { Sync.backupNow(this) }
                    catch (_: Exception) {
                        "Não consegui fazer o backup agora, senhor."
                    }
                main.post { speak(fala, long = true) }
            }.apply { isDaemon = true; start() }
            return
        }
        if (command.contains("sincronizar") ||
            command.contains("sincroniza") ||
            command.contains("salvar ajustes") ||
            command.contains("salva meus ajustes")
        ) {
            Thread {
                val fala = try {
                    Sync.syncNow(this)
                        ?: "Ajustes sincronizados com o servidor, senhor."
                } catch (_: Exception) {
                    "Não alcancei o servidor pra sincronizar, senhor."
                }
                main.post { speak(fala, long = true) }
            }.apply { isDaemon = true; start() }
            return
        }
        // Apelido configurado por voz: "minha mãe é Maria".
        val aliasMatch = Regex(
            "^(minha mae|meu pai|minha namorada|meu namorado|" +
                "minha irma|meu irmao) e (.+)$"
        ).find(command)
        if (aliasMatch != null) {
            val alias = aliasMatch.groupValues[1]
            val who = aliasMatch.groupValues[2].trim()
            Prefs.setContactAlias(this, alias, who)
            speak(
                "Guardado, senhor: $alias é $who nos contatos. " +
                    "Diga liga pra $alias quando quiser.",
                long = true
            )
            return
        }
        val callMatch = Regex(
            "^(?:liga|ligar|telefona|telefonar) (?:pra|para) (.+)$"
        ).find(command)
        if (callMatch != null) {
            var who = callMatch.groupValues[1].trim()
            val aliasKey = who.removePrefix("a ").removePrefix("o ")
            val aliased = Prefs.contactAlias(this, aliasKey)
                ?: Prefs.contactAlias(this, who)
            if (aliased != null) who = aliased
            else if (aliasKey in setOf(
                    "minha mae", "meu pai", "minha namorada",
                    "meu namorado", "minha irma", "meu irmao"
                )
            ) {
                speak(
                    "Não presumo quem é, senhor. Qual o nome de " +
                        "$aliasKey nos contatos? Diga: $aliasKey é, " +
                        "e o nome dela ou dele.",
                    long = true
                )
                return
            }
            if (!PhoneControl.hasContactsPermission(this)) {
                openPanelRequest("call")
                speak(
                    "Pra eu achar $who nos contatos e ligar, " +
                        "autorize contatos e telefone na tela " +
                        "que abriu, senhor. É uma vez só.",
                    long = true
                )
                return
            }
            val found = PhoneControl.findContacts(this, who)
            when {
                found.isEmpty() -> speak(
                    "Não achei $who nos contatos, senhor.",
                    long = true
                )
                found.size > 1 &&
                    found[0].first.lowercase() != who -> speak(
                    "Achei mais de um, senhor: " +
                        found.take(4).joinToString(", ") { it.first } +
                        ". Diga liga pra, e o nome completo.",
                    long = true
                )
                else -> {
                    pendingCall = found[0]
                    speak(
                        "Posso ligar pra ${found[0].first} agora, " +
                            "senhor? Diga liga pra autorizar, ou " +
                            "cancela.",
                        long = true
                    )
                }
            }
            return
        }
        if (command in setOf("para", "cancela", "chega", "silencio", "espera")) {
            interruptCurrent(openListen = true)
            return
        }
        // v25 autoevolução: proposta esperando o sim dele. Mudança
        // grande só com aprovação; sem sim, nada muda.
        val pendingEvolution = Evolution.pendingProposal(this)
        if (pendingEvolution != null &&
            command in setOf(
                "sim", "aprova", "aprovado", "pode", "quero", "faz isso",
                "aprova a evolucao", "sim aprova"
            )
        ) {
            val (speech, forGi) = Evolution.applyApproved(this, pendingEvolution)
            if (forGi != null) {
                GiBridge.add(this, forGi)
                JarvisState.addLog("Upgrade aprovado na fila da Gi: $forGi")
            }
            speak(speech)
            return
        }
        if (pendingEvolution != null &&
            command in setOf("nao", "recusa", "nao aprova", "deixa pra la")
        ) {
            Evolution.clearPendingProposal(this)
            speak("Proposta descartada, senhor. Nada mudou.")
            return
        }
        // v13 proativo: "sim" ativa o alarme sugerido (ele confirma
        // na tela do despertador; nada é criado escondido).
        if (pendingWhatsAppText.isNotBlank() &&
            command in setOf("sim", "pode", "abre", "manda", "pode abrir", "quero")
        ) {
            val text = pendingWhatsAppText; pendingWhatsAppText = ""
            openWhatsAppText(text)
            return
        }
        if (pendingAlarmHour >= 0 &&
            command in setOf("sim", "pode", "ativa", "ativa sim", "quero", "pode ativar")
        ) {
            val h = pendingAlarmHour; val m = pendingAlarmMinute
            pendingAlarmHour = -1
            speak(PhoneControl.setAlarm(this, h, m))
            return
        }
        if (command.contains("desliga o proativo") ||
            command.contains("modo proativo desligado") ||
            command.contains("para de sugerir")
        ) {
            Prefs.setProactive(this, false)
            speak("Modo proativo desligado, senhor.")
            return
        }
        if (command.contains("liga o proativo") ||
            command.contains("modo proativo")
        ) {
            Prefs.setProactive(this, true)
            scheduleTaskReminders()
            speak("Proativo ligado, senhor.")
            return
        }
        // v25 autoevolução: aprende com o comando (frequência,
        // horário, preferência, correção, atalho ensinado) em
        // silêncio; só confirma curto quando aprendeu algo na hora.
        val learnedNote = Evolution.record(this, command)
        if (learnedNote != null) {
            speak(learnedNote)
            return
        }
        // Atalho aprendido vira o comando de verdade.
        command = Evolution.aliasAction(this, command) ?: command
        val now = System.currentTimeMillis()
        if (now <= awakeUntil) {
            awakeUntil = minOf(now + AWAKE_WINDOW_MS, awakeHardCap)
        }
        // v34: catalogo de vozes igual ao da Gi — lista, previa
        // sem trocar ("testa voz 4") e troca ("voz 4").
        if (Regex("\\b(quais|mostra|lista|catalogo|opcoes)\\b.*\\bvoz")
                .containsMatchIn(command) ||
            command == "vozes" || command == "mostra as vozes"
        ) {
            val itens = CloudVoice.CATALOG.mapIndexed { i, id ->
                "${i + 1} ${CloudVoice.labelFor(id)}"
            }.joinToString("; ")
            speak("Vozes, senhor: $itens. Fala testa voz e o " +
                "numero pra ouvir, ou voz e o numero pra trocar.",
                long = true)
            return
        }
        if (command.contains("voz") &&
            Regex("\\b(testa|testar|ouvir|previa)\\b")
                .containsMatchIn(command)
        ) {
            CloudVoice.profileFromCommand(command)?.let { previa ->
                val anterior = Prefs.selectedVoice(this)
                Prefs.setSelectedVoice(this, previa)
                speak("Pois nao, senhor. Esta e a " +
                    CloudVoice.labelFor(previa) +
                    ". Se quiser ficar com ela, fala: voz " +
                    (CloudVoice.CATALOG.indexOf(previa) + 1) + ".")
                Thread {
                    Thread.sleep(6000)
                    if (Prefs.selectedVoice(this) == previa) {
                        Prefs.setSelectedVoice(this, anterior)
                    }
                }.apply { isDaemon = true; start() }
                return
            }
        }
        // v30: perfis de voz por comando (sem seletor na tela).
        // Salva no aparelho e no servidor: vale celular + PC, e a
        // confirmação já sai na voz nova.
        CloudVoice.profileFromCommand(command)?.let { perfil ->
            Prefs.setSelectedVoice(this, perfil)
            Thread {
                AgentServer.setVoiceProfile(
                    this, CloudVoice.profileId(perfil))
            }.apply { isDaemon = true; start() }
            speak("Pronto, senhor. Agora falo na " +
                CloudVoice.labelFor(perfil) + ".")
            return
        }
        // v32: consumo real — "quanto você tá gastando de
        // memória", "consumo", "uso do sistema". Medido na hora,
        // falado curto e na linha de estado do painel.
        if (command == "consumo" ||
            command.contains("gastando de memoria") ||
            command.contains("gasta de memoria") ||
            command.contains("uso do sistema") ||
            command.contains("quanto voce usa") ||
            command.contains("quanto voce gasta") ||
            command.contains("quanto ta usando") ||
            command.contains("quanto esta usando") ||
            command.contains("consumo de memoria") ||
            command.contains("memoria voce usa") ||
            command.contains("memoria voce ta usando")
        ) {
            val (panel, speech) =
                PhoneControl.usageReport(this, batteryLevel())
            JarvisState.usageLine = panel
            JarvisState.usageAt = System.currentTimeMillis()
            speak(speech, long = true)
            return
        }
        // v32: Spotify curtidos + irmãos (pausar/próxima/anterior).
        if (command.contains("spotify") &&
            (command.contains("curtid") || command.contains("favorit") ||
                command.contains("liked") || command.contains("toca") ||
                command.contains("tocar") || command.contains("playlist"))
        ) {
            speak(PhoneControl.spotifyLiked(this), long = true)
            return
        }
        if (command.contains("curtidos") &&
            (command.contains("toca") || command.contains("tocar") ||
                command.contains("playlist"))
        ) {
            speak(PhoneControl.spotifyLiked(this), long = true)
            return
        }
        if (command in setOf(
                "pausa a musica", "pausar a musica", "pausa o spotify",
                "pausar o spotify", "pausa", "continuar a musica",
                "continua a musica", "volta a musica", "play"
            ) || command.contains("pausa a musica") ||
            command.contains("pausar a musica")
        ) {
            val key = if (command.contains("continu") ||
                command.contains("volta") || command == "play"
            ) android.view.KeyEvent.KEYCODE_MEDIA_PLAY
            else android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
            PhoneControl.mediaKey(this, key)
            speak(
                if (key == android.view.KeyEvent.KEYCODE_MEDIA_PLAY)
                    "Tocando, senhor." else "Pausado, senhor."
            )
            return
        }
        if (command.contains("proxima musica") ||
            command.contains("musica seguinte") ||
            command == "proxima" || command.contains("pula a musica") ||
            command.contains("pular a musica")
        ) {
            PhoneControl.mediaKey(
                this, android.view.KeyEvent.KEYCODE_MEDIA_NEXT)
            speak("Próxima, senhor.")
            return
        }
        if (command.contains("musica anterior") ||
            command.contains("volta a musica anterior") ||
            command == "anterior"
        ) {
            PhoneControl.mediaKey(
                this, android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            speak("Anterior, senhor.")
            return
        }
        // v27: agentes em paralelo, revisão completa e palmas.
        if (command.contains("cancela") && command.contains("agentes")) {
            cancelWorkAgents()
            return
        }
        if (command.contains("liga as palmas") ||
            command.contains("acordar com palmas") ||
            command.contains("palmas pra acordar")
        ) {
            Prefs.setClapWake(this, true)
            speak("Palmas ligadas, senhor. Duas palmas fortes me acordam, além do nome.")
            return
        }
        if (command.contains("desliga as palmas") ||
            command.contains("sem palmas")
        ) {
            Prefs.setClapWake(this, false)
            speak("Palmas desligadas, senhor. Só pelo nome.")
            return
        }
        if (command.contains("desliga a evolucao automatica") ||
            command.contains("desliga a autoevolucao") ||
            command.contains("para de se atualizar sozinho")
        ) {
            Prefs.setAutoEvolution(this, false)
            speak("Evolução automática desligada, senhor. Não instalo mais nada sozinho.")
            return
        }
        if (command.contains("liga a evolucao automatica") ||
            command.contains("liga a autoevolucao") ||
            command.contains("se atualiza sozinho")
        ) {
            Prefs.setAutoEvolution(this, true)
            speak("Evolução automática ligada, senhor. Eu mesmo baixo e instalo as próximas versões.")
            maybeAutoCheckUpdate()
            return
        }
        if (command.contains("escuta sempre ligada") ||
            command.contains("bateria sem restricao") ||
            command.contains("nao mata a escuta")
        ) {
            openPanelRequest("battery")
            speak("Autorize na tela que abriu, senhor, pra bateria não matar minha escuta.")
            return
        }
        if (command.contains("autorizar notificacoes") ||
            command.contains("autoriza as notificacoes")
        ) {
            openPanelRequest("notify")
            speak("Autorize o acesso a notificações na tela que abriu, senhor.")
            return
        }
        // v31: acesso às coisas dele, guiado e autorizado.
        if (command.contains("autorizar acessibilidade") ||
            command.contains("autoriza a acessibilidade") ||
            command.contains("liberar acessibilidade") ||
            command.contains("agir nos aplicativos") ||
            command.contains("agir nos apps")
        ) {
            openPanelRequest("accessibility")
            speak(
                "Abri a tela de acessibilidade, senhor. Toque em " +
                    "Aplicativos instalados, depois JARVIS, e ligue. " +
                    "É opcional: serve pra eu tocar e preencher " +
                    "dentro dos apps quando você mandar.",
                long = true
            )
            return
        }
        if (command.contains("liberar whatsapp") ||
            command.contains("libera o whatsapp") ||
            command.contains("acesso as mensagens") ||
            command.contains("acesso ao whatsapp") ||
            command.contains("autorizar mensagens")
        ) {
            if (PhoneControl.notificationAccessGranted(this)) {
                speak(
                    "Já tenho acesso às notificações, senhor. Diga " +
                        "mensagens pra saber quem chamou, ou ler " +
                        "mensagens pra eu ler o conteúdo.",
                    long = true
                )
            } else {
                openPanelRequest("notify")
                speak(
                    "Abri a tela de acesso a notificações, senhor. " +
                        "Ligue o JARVIS uma vez e eu passo a ver " +
                        "WhatsApp, Facebook, Messenger e Instagram " +
                        "pelos avisos, sem bot e sem risco de ban. " +
                        "Senha e código eu nunca leio.",
                    long = true
                )
            }
            return
        }
        val socialApp = listOf(
            "whatsapp", "messenger", "facebook", "instagram",
            "telegram", "discord"
        ).firstOrNull { command.contains(it) }
        if (command.contains("quem me chamou") ||
            command.contains("quem chamou") ||
            command == "mensagens" ||
            command.contains("mensagens novas") ||
            command.contains("tem mensagem")
        ) {
            if (!PhoneControl.notificationAccessGranted(this)) {
                speak(
                    "Ainda não tenho acesso às notificações, senhor. " +
                        "Diga liberar WhatsApp que eu abro a tela " +
                        "de autorização.",
                    long = true
                )
            } else {
                speak(Messages.summary(socialApp), long = true)
            }
            return
        }
        if (command.contains("ler mensagens") ||
            command.contains("le as mensagens") ||
            command.contains("ler a mensagem") ||
            command.contains("o que ele falou") ||
            command.contains("o que ela falou") ||
            command.contains("o que falaram")
        ) {
            if (!PhoneControl.notificationAccessGranted(this)) {
                speak(
                    "Sem acesso às notificações ainda, senhor. " +
                        "Diga liberar WhatsApp pra autorizar.",
                    long = true
                )
            } else {
                speak(Messages.readAloud(socialApp), long = true)
            }
            return
        }
        // Responder ditando: "responde dizendo X" / "responder
        // no whatsapp dizendo X". Só prepara; envia no "envia".
        val replyMatch = Regex(
            "^(?:responde|responder)(?: no | na | pelo | pela )?" +
                "(?:whatsapp|messenger|facebook|instagram|telegram)?" +
                "\\s*(?:dizendo|falando|assim)\\s+(.+)$"
        ).find(command)
        if (replyMatch != null) {
            val text = replyMatch.groupValues[1].trim()
            val msg = Messages.latestReplyable(socialApp)
            if (msg == null) {
                speak(
                    "Não achei conversa nova pra responder nas " +
                        "notificações, senhor.",
                    long = true
                )
            } else if (msg.replyAction == null) {
                speak(
                    "Essa conversa não deixa responder pelo aviso, " +
                        "senhor. Diga abrir conversa que eu abro " +
                        "no ${msg.app} pra você.",
                    long = true
                )
            } else {
                pendingReply = msg to text
                speak(
                    "Preparei pra ${msg.sender.ifBlank { "a conversa" }} " +
                        "no ${msg.app}: \"$text\". Diga envia pra " +
                        "mandar, ou cancela pra descartar.",
                    long = true
                )
            }
            return
        }
        if (command.contains("abrir conversa") ||
            command.contains("abre a conversa")
        ) {
            val msg = Messages.latestReplyable(socialApp)
            val ok = msg != null && Messages.openConversation(this, msg)
            speak(
                if (ok) "Conversa aberta no ${msg!!.app}, senhor."
                else "Não achei conversa pra abrir, senhor."
            )
            return
        }
        if (socialApp != null &&
            (command.contains("abrir") || command.contains("abre"))
        ) {
            val pkg = Messages.pkgForSpoken(socialApp)
            val ok = pkg != null && Messages.openApp(this, pkg)
            speak(
                if (ok) "${socialApp.replaceFirstChar { it.uppercase() }} " +
                    "aberto, senhor."
                else "Não consegui abrir esse aplicativo, senhor."
            )
            return
        }
        if (command.contains("o que tem na tela") ||
            command.contains("o que esta na tela") ||
            command.contains("le a tela") ||
            command.contains("ler a tela")
        ) {
            val svc = JarvisAccessibilityService.instance
            if (svc == null) {
                speak(
                    "Acessibilidade desligada, senhor. Diga " +
                        "autorizar acessibilidade pra ligar uma vez.",
                    long = true
                )
            } else {
                val texts = svc.screenTexts()
                speak(
                    if (texts.isEmpty()) "Não consegui ler a tela, senhor."
                    else "Na tela tem: " +
                        texts.take(12).joinToString("; ") + ".",
                    long = true
                )
            }
            return
        }
        val tapMatch = Regex("^(?:toca|tocar|aperta|apertar|clica|clicar)" +
            "(?: no| na| em)?\\s+(.+)$").find(command)
        if (tapMatch != null) {
            val svc = JarvisAccessibilityService.instance
            val label = tapMatch.groupValues[1].trim()
            if (svc == null) {
                speak(
                    "Pra tocar dentro dos apps preciso da " +
                        "acessibilidade, senhor. Diga autorizar " +
                        "acessibilidade.",
                    long = true
                )
            } else if (label.contains("enviar") ||
                label.contains("manda")
            ) {
                // Enviar por toque também exige o "envia" dele:
                // aqui ele já mandou tocar, então é a confirmação.
                speak(
                    if (svc.clickText(label)) "Toquei, senhor."
                    else "Não achei esse botão na tela, senhor."
                )
            } else {
                speak(
                    if (svc.clickText(label)) "Toquei em $label, senhor."
                    else "Não achei $label na tela, senhor."
                )
            }
            return
        }
        if (command.contains("meus arquivos") ||
            command.contains("abrir arquivos") ||
            command.contains("abre os arquivos") ||
            command.contains("meus downloads")
        ) {
            val opened = listOf(
                "com.sec.android.app.myfiles",
                "com.google.android.documentsui",
                "com.android.documentsui"
            ).any { Messages.openApp(this, it) }
            speak(
                if (opened) "Arquivos abertos, senhor."
                else "Não achei o gerenciador de arquivos, senhor."
            )
            return
        }
        if (command.contains("desliga o plantao") ||
            command.contains("desligar o plantao")
        ) {
            speak("Plantão desligado, senhor.")
            main.postDelayed({
                Prefs.setWasRunning(this, false)
                Prefs.setUserOff(this, true)
                stopSelf()
            }, 1_800)
            return
        }
        if (command.contains("bloqueio da vivo") ||
            command.contains("bloquear a vivo") ||
            command.contains("ligacoes da vivo") ||
            command.contains("ligacao da vivo")
        ) {
            vivoBlockCommand(command)
            return
        }
        if (command.contains("revisao completa") ||
            command.contains("jarvis doctor") ||
            command.contains("revisao do jarvis") ||
            command.contains("diagnostico completo")
        ) {
            revisaoCompleta()
            return
        }
        if (command.contains("status dos agentes") ||
            command.contains("quantos agentes trabalhando") ||
            command.contains("agentes trabalhando")
        ) {
            agentsStatusCommand()
            return
        }
        // Pedido com várias partes: coordenador quebra e roda os
        // especialistas ao mesmo tempo (celular e/ou servidor).
        if (Agents.isVersionQuestion(command)) {
            speak("Estamos na versão ${installedVersion()}, senhor.")
            return
        }
        val subtasks = Agents.split(command)
        if (subtasks.size >= 2) {
            runCompound(subtasks)
            return
        }
        when {
            // v25 autoevolução segura: aprende solo, propõe, e só
            // aplica mudança grande com o sim dele (Evolution.kt).
            command.contains("desliga a evolucao") ||
                command.contains("para de evoluir") ||
                command.contains("evolucao desligada") -> {
                Evolution.setEnabled(this, false)
                speak("Evolução desligada, senhor. Não aprendo nada novo.")
            }
            command.contains("liga a evolucao") ||
                command.contains("pode evoluir") ||
                command.contains("evolucao ligada") ||
                command == "modo evolucao" -> {
                Evolution.setEnabled(this, true)
                speak("Evolução ligada, senhor. Aprendo com o uso e proponho melhorias; nada muda sem seu sim.")
            }
            command.contains("o que voce aprendeu") ||
                command.contains("o que aprendeu") ||
                command.contains("seus aprendizados") ||
                command == "aprendizados" ->
                speak(Evolution.learnedSpeech(this), long = true)
            command.contains("evoluir agora") ||
                command.contains("evolui agora") ||
                command.contains("revisa o que aprendeu") ||
                command.contains("propoe uma melhoria") ||
                command.contains("sugere um upgrade") ||
                command.contains("sugere uma melhoria") ->
                speak(Evolution.evolveNowSpeech(this), long = true)
            command.contains("apaga o que aprendeu") ||
                command.contains("esquece o que aprendeu") ||
                command.contains("apaga os aprendizados") -> {
                Evolution.clearAll(this)
                speak("Aprendizados apagados, senhor. Começo do zero.")
            }
            command.contains("manda upgrade pra gi") ||
                command.contains("manda os upgrades pra gi") ||
                command.contains("envia upgrade pra gi") ||
                command.contains("manda upgrade para a gi") -> {
                // v25: ele pensa nos upgrades, guarda a fila e
                // prepara o envio pela ponte existente. Nada sai
                // sozinho: o Lucas confirma no compartilhar (ou vai
                // pelo endpoint que ele mesmo aprovou). Sem
                // credencial, sem publicar pedido.
                val prepared = Evolution.queueUpgradesForGi(this)
                if (prepared == 0) {
                    speak("Nenhum upgrade novo pra mandar, senhor. Diga status dos upgrades.")
                } else {
                    JarvisState.addLog("$prepared upgrade(s) preparados pra Gi")
                    speak("$prepared upgrade(s) preparado(s) pra Gi, senhor. É só confirmar o envio.")
                    sendGiRequests()
                }
            }
            command.contains("status dos upgrades") ||
                command.contains("meus upgrades") ||
                command.contains("propostas de upgrade") ->
                speak(Evolution.upgradeStatusSpeech(this), long = true)
            command.contains("evolucao") -> speak(
                if (Evolution.enabled(this))
                    "Evolução ligada, senhor: ${Evolution.learnedCount(this)} aprendizado(s). Diga o que você aprendeu ou evoluir agora."
                else "Evolução desligada, senhor. Diga liga a evolução."
            )
            command.contains("pare de ouvir") || command.contains("pode descansar") ||
                (command.contains("desliga") && command.contains("plantao")) -> {
                awakeUntil = 0
                speak("De plantão, senhor.")
            }
            command.contains("ignora outros apps") ||
                command.contains("ignorar outros apps") ||
                command.contains("nao escuta o video") ||
                command.contains("nao ouve o video") -> {
                Prefs.setIgnoreOtherApps(this, true)
                checkOtherAppAudio()
                speak("Ignorando outros aplicativos, senhor.")
            }
            command.contains("escuta mesmo com video") ||
                command.contains("ouve mesmo com video") ||
                command.contains("pode escutar tudo") -> {
                Prefs.setIgnoreOtherApps(this, false)
                resumeFromMediaPause()
                speak("Escutando tudo, senhor.")
            }
            command.contains("verificar atualizacao") ||
                command.contains("verifica atualizacao") ||
                command.contains("tem atualizacao") -> checkUpdate(announce = true)
            command.contains("baixar atualizacao") ||
                command.contains("atualizar o jarvis") ||
                command == "atualizar" -> downloadUpdate()
            command.contains("so no botao") || command.contains("microfone desligado") -> {
                Prefs.setListenMode(this, "botao")
                awakeUntil = System.currentTimeMillis() + AWAKE_WINDOW_MS
                main.removeCallbacks(buttonWindowRunnable)
                main.postDelayed(buttonWindowRunnable, AWAKE_WINDOW_MS + 500)
                speak("Microfone só no botão, senhor.")
            }
            command.contains("modo sentinela") || command.contains("escuta pelo nome") -> {
                Prefs.setListenMode(this, "sentinela")
                speak("Sentinela pelo nome, senhor.")
            }
            command.contains("quais aparelhos bluetooth") ||
                command.contains("aparelhos bluetooth") ||
                command == "bluetooth" -> bluetoothStatus()
            command.contains("conectar bluetooth") ||
                command.contains("liga o bluetooth") ||
                command.contains("ligar bluetooth") -> {
                if (!BluetoothHelper.isEnabled(this)) {
                    BluetoothHelper.requestEnable(this)
                    speak("Confirmando para ligar o Bluetooth, senhor.")
                } else {
                    BluetoothHelper.openSettings(this)
                    speak("Toque no aparelho, senhor.")
                }
            }
            command.contains("desconectar bluetooth") ||
                command.contains("desliga o bluetooth") -> {
                BluetoothHelper.openSettings(this)
                speak("Toque no aparelho, senhor.")
            }
            // Ponte com a Gi (v7): fila local de pedidos.
            giRequestText(command) != null -> {
                val text = giRequestText(command)!!
                if (text.isBlank()) {
                    speak("Pedir o quê para a Gi, senhor?")
                } else {
                    GiBridge.add(this, text)
                    JarvisState.finishAgent(
                        JarvisState.startAgent("Agente Gi: pedido: ${text.take(40)}"),
                        "concluída"
                    )
                    JarvisState.addLog("Pedido para a Gi guardado: $text")
                    speak("Guardado, senhor.")
                    maybeSendGiEndpoint()
                }
            }
            command == "envia pra gi" || command == "envia para a gi" ||
                command == "manda os pedidos pra gi" ||
                command == "enviar pedidos pra gi" -> sendGiRequests()
            command.contains("verifica") && command.contains("resposta") &&
                command.contains("gi") -> checkGiReplies()
            command.contains("resposta da gi") ||
                command.contains("a gi respondeu") -> {
                val answered = GiBridge.lastAnswered(this)
                val waiting = GiBridge.awaiting(this).size
                val pend = GiBridge.pending(this).size
                speak(
                    when {
                        answered != null -> "A Gi respondeu: ${answered.reply}"
                        waiting > 0 -> "Ainda sem resposta da Gi, senhor. " +
                            "$waiting pedido aguardando."
                        pend > 0 -> "$pend pedido ainda não enviado, senhor. " +
                            "Diga envia para a Gi."
                        else -> "Nenhum pedido para a Gi, senhor."
                    }
                )
            }
            command.contains("pedidos pra gi") || command.contains("pedidos para a gi") ||
                command.contains("fila da gi") -> {
                val list = GiBridge.queue(this)
                speak(
                    if (list.isEmpty()) "Fila da Gi vazia, senhor."
                    else "Fila da Gi: " + list.takeLast(3).joinToString("; ") {
                        "${it.text} (${it.status})"
                    } + ", senhor."
                )
            }
            command.contains("voz jarvis") || command.contains("voz do filme") ||
                command.contains("voz do homem de ferro") ||
                command.contains("voz natural") ||
                command.contains("tira a voz robotica") ||
                command.contains("sem voz de robo") -> {
                Prefs.setJarvisVoice(this, true)
                speak("Feito, senhor.")
            }
            command.contains("voz normal") -> {
                // v10: a voz natural fica sempre ativa, a pedido do Lucas.
                Prefs.setJarvisVoice(this, true)
                speak("A voz natural fica sempre ativa, senhor.")
            }
            command.contains("prepara") && command.contains("pix") -> preparePix(command)
            command.contains("abrir inter") || command.contains("abre o inter") -> openInter()
            // ----- Funções estilo Gi (v8, só somando) -----
            GiFunctions.pendingExercise(this) != null &&
                (command.startsWith("resposta ") || command.startsWith("minha resposta")) ->
                answerPunctuation(command)
            command.contains("pontuacao") || command.contains("exercicio de pontuar") ||
                command == "pontuar" -> startPunctuation()
            command.contains("resumo da manha") && !command.contains("desliga") && !command.contains("sem resumo") -> {
                val nums = parseNumbers(command)
                if (nums.isNotEmpty() && (command.contains("as ") || command.contains("para "))) {
                    val h = nums[0].toInt().coerceIn(0, 23)
                    val m = if (command.contains("e meia")) 30
                        else nums.getOrNull(1)?.toInt()?.coerceIn(0, 59) ?: 0
                    Prefs.setMorningTime(this, h, m)
                    Prefs.setMorningEnabled(this, true)
                    speak("Resumo da manhã às ${"%02d:%02d".format(h, m)}, senhor.")
                } else resumoManha()
            }
            command.contains("desliga o resumo da manha") ||
                command.contains("sem resumo da manha") -> {
                Prefs.setMorningEnabled(this, false)
                speak("Resumo da manhã desligado, senhor.")
            }
            command.contains("calibrar microfone") ||
                command.contains("calibra o microfone") ||
                command.contains("calibrar mic") ||
                command.contains("ajustar microfone") ||
                command.contains("microfone ta baixo") ||
                command.contains("nao ta me ouvindo") -> {
                calibratingMic = true
                calibrationCalls = 0
                calibrationPeakDb = -90f
                micPeakRmsDb = -90f
                awakeUntil = System.currentTimeMillis() + AWAKE_WINDOW_MS
                awakeHardCap = awakeUntil + AWAKE_HARD_EXTRA_MS
                speak(
                    "Vamos calibrar, senhor. Fique onde você costuma " +
                        "ficar e chame JARVIS três vezes, em voz " +
                        "normal, sem gritar.",
                    long = true
                )
            }
            command.contains("calibrar minha voz") ||
                command.contains("calibra minha voz") ||
                command.contains("calibrar a voz") -> {
                calibratingVoice = true
                calibrationSamples.clear()
                awakeUntil = System.currentTimeMillis() + AWAKE_WINDOW_MS
                awakeHardCap = awakeUntil + AWAKE_HARD_EXTRA_MS
                speak("Diga JARVIS três vezes, senhor, do seu jeito normal.")
            }
            command.contains("so minha voz") &&
                (command.contains("desliga") || command.contains("tira")) -> {
                Prefs.setOnlyMyVoice(this, false)
                speak("Só minha voz desligado, senhor.")
            }
            command.contains("so minha voz") ||
                command.contains("so a minha voz") -> {
                Prefs.setOnlyMyVoice(this, true)
                speak("Só minha voz ligado, senhor. Para calibrar, diga calibrar minha voz.")
            }
            command.contains("bateria inteligente") &&
                (command.contains("desliga") || command.contains("tira")) -> {
                Prefs.setSmartBattery(this, false)
                speak("Bateria inteligente desligada, senhor.")
            }
            command.contains("bateria inteligente") -> {
                Prefs.setSmartBattery(this, true)
                speak("Bateria inteligente ligada, senhor.")
            }
            command.contains("resumo do dia") || command.contains("resumo de hoje") ||
                command == "meu dia" -> resumoDoDia()
            command.startsWith("nova tarefa ") || command.startsWith("cria tarefa ") ||
                command.startsWith("adiciona tarefa ") || command.startsWith("tarefa ") ->
                addTaskCommand(command)
            command.contains("minhas tarefas") || command == "tarefas" ||
                command.contains("tarefas de hoje") || command.contains("compromissos") ->
                listTasks()
            command.startsWith("conclui") || command.startsWith("concluir") ||
                command.startsWith("termina a tarefa") || command.startsWith("feito") ->
                completeTaskCommand(command)
            command.contains("registra pix") || command.contains("registrar pix") ||
                command.contains("caiu um pix") || command.contains("recebi um pix") ||
                command.contains("recebi pix") -> registerPix(command)
            command.contains("registra aporte") || command.contains("registrar aporte") ||
                command.contains("investi") && command.contains("reais") ->
                registerAporte(command)
            command.contains("meu investimento") || command.contains("investimento do mes") ||
                command.contains("quanto investi") || command == "investimento" ->
                investmentSummary()
            // v24 modo finanças seguro: conceitos, cotação/tendência
            // passada/risco e simulação de aportes. Nunca prevê a
            // bolsa nem recomenda comprar/vender ativo (Finance.kt).
            Finance.isFinance(command) -> financeCommand(command)
            artefamQuoteCommand(command) -> Unit // v18 Artefam forte
            giShortcutText(command) != null -> {
                val text = giShortcutText(command)!!
                GiBridge.add(this, text)
                JarvisState.addLog("Atalho para a Gi guardado: $text")
                speak("Guardado, senhor.")
                maybeSendGiEndpoint()
            }
            command.startsWith("pesquisa ") || command.startsWith("pesquisar ") ||
                command.startsWith("busca ") || command.startsWith("buscar ") ||
                command.startsWith("procura ") -> webSearch(command)
            command.contains("briefing") -> briefing()
            phoneCommand(command) -> Unit // controle do celular (v10)
            command.contains("virus") ||
                command.contains("diagnostico de seguranca") ||
                command.contains("seguranca do celular") ||
                command.contains("verifica a seguranca") -> securityScan()
            command.contains("play protect") -> {
                SecurityCheck.openPlayProtect(this)
                speak("Play Protect aberto, senhor. Toque em verificar.")
            }
            command.contains("limpa o cache") ||
                command.contains("limpar cache") -> {
                val freed = SecurityCheck.clearOwnCache(this)
                speak("Cache do JARVIS limpo, senhor. $freed megabytes liberados.")
            }
            command.contains("diagnostico") -> diagnostico()
            command.contains("quantos agentes") ||
                command.contains("mostra os agentes") ||
                command.contains("mostrar os agentes") ||
                command.contains("quais agentes") ||
                command.contains("seus agentes") ||
                command == "agentes" -> {
                val runningNow = JarvisState.runningWorkAgents()
                speak(
                    JarvisState.namedAgentsSpeech() +
                        if (runningNow.isNotEmpty())
                            " Agora, ${runningNow.size} trabalhando: " +
                                runningNow.joinToString(", ") { it.name } + "."
                        else " Nenhum trabalhando neste instante, senhor. " +
                            "Pedido com várias partes roda em paralelo."
                )
            }
            command.contains("painel do pc") || command.contains("painel no pc") ||
            command.contains("abre o painel") || command.contains("abrir o painel") -> {
                // v29: abre o painel do notebook (reator + voz no PC).
                // No PC, arquivo 5; aqui, o mesmo painel no navegador.
                if (!AgentServer.configured(this)) {
                    speak("Servidor ainda não conectado, senhor. No notebook, rode o arquivo 5, abrir painel JARVIS.")
                } else {
                    try {
                        val url = Prefs.serverUrl(this).trimEnd('/') + "/painel"
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        speak("Painel aberto, senhor. No PC é o arquivo 5.")
                    } catch (_: Exception) {
                        speak("Não consegui abrir o painel, senhor. No notebook, rode o arquivo 5.")
                    }
                }
            }
            command.contains("servidor") -> {
                // v21: status do servidor do agente, curto e honesto.
                if (!AgentServer.configured(this)) {
                    speak("Servidor ainda não conectado, senhor. Cérebro na nuvem ativo. Toque longo no núcleo para conectar.")
                } else {
                    thread(name = "jarvis-server-health") {
                        val ok = AgentServer.health(this)
                        speak(if (ok) "Servidor do agente online, senhor."
                              else "Servidor não respondeu, senhor. Cérebro na nuvem assumiu.")
                    }
                }
            }
            command.contains("comandos") || command == "ajuda" ->
                speak("Senhor, eu sei: celular — lanterna, não perturbe, abrir aplicativo, volume e brilho. Dia a dia — resumo da manhã, clima, tarefas, timer e lembrete. Artefam — orçamento com medidas e clientes. Finanças — cotação e tendência passada de um ativo, conceitos e simulação de aportes, sem prever a bolsa. Evolução — aprendo seus hábitos sozinho: o que você aprendeu, evoluir agora, manda upgrade pra Gi, desliga a evolução. E também: verifica vírus, status dos agentes, cancela os agentes, revisão completa, baixar atualização, pede pra Gi e perguntas livres. É só chamar JARVIS e falar.", long = true)
            command.contains("ativar armadura") || command == "armadura" -> {
                Prefs.setArmor(this, true); JarvisState.armor = true
                speak("Armadura ativada, senhor.")
            }
            command.contains("desativar armadura") || command.contains("tirar armadura") -> {
                Prefs.setArmor(this, false); JarvisState.armor = false
                speak("Armadura desativada, senhor.")
            }
            command.contains("modo economico") || command == "economico" -> {
                Prefs.setEco(this, true); JarvisState.eco = true
                speak("Modo econômico, senhor.")
            }
            command.contains("tela normal") || command.contains("sair do economico") -> {
                Prefs.setEco(this, false); JarvisState.eco = false
                speak("Tela normal, senhor.")
            }
            command.startsWith("lembra que ") || command.startsWith("lembre que ") -> {
                val fact = command.removePrefix("lembra que ").removePrefix("lembre que ").trim()
                if (fact.isBlank()) speak("Lembrar o quê, senhor?")
                else { Prefs.addFact(this, fact); speak("Guardado, senhor.") }
            }
            command.contains("o que voce lembra") || command.contains("o que vc lembra") ||
                command == "memoria" -> {
                val facts = Prefs.facts(this)
                speak(
                    if (facts.isEmpty()) "Nada guardado ainda, senhor."
                    else "Lembro de: " + facts.takeLast(5).joinToString("; ") + ", senhor."
                )
            }
            command.startsWith("esquece ") || command.startsWith("esqueca ") -> {
                val term = command.removePrefix("esquece ").removePrefix("esqueca ")
                    .removePrefix("que ").trim()
                val removed = if (term.isBlank()) 0 else Prefs.forgetFacts(this, term)
                speak(if (removed > 0) "Esquecido, senhor." else "Não achei isso na memória, senhor.")
            }
            command.startsWith("anota que ") || command.startsWith("anote que ") ||
                command.startsWith("anota ") -> {
                val note = command.removePrefix("anota que ").removePrefix("anote que ")
                    .removePrefix("anota ").trim()
                if (note.isBlank()) speak("Anotar o quê, senhor?")
                else {
                    Prefs.addNote(this, note)
                    JarvisState.finishAgent(
                        JarvisState.startAgent("Agente Tarefas: anotação: ${note.take(40)}"),
                        "concluída"
                    )
                    speak("Anotado, senhor.")
                }
            }
            command.contains("minhas anotacoes") || command == "anotacoes" -> {
                val notes = Prefs.notes(this)
                speak(
                    if (notes.isEmpty()) "Nenhuma anotação, senhor."
                    else "Anotações: " + notes.takeLast(5).joinToString("; ") + ", senhor."
                )
            }
            command.contains("apaga as anotacoes") || command.contains("limpa as anotacoes") -> {
                Prefs.clearNotes(this); speak("Anotações apagadas, senhor.")
            }
            command.contains("whatsapp da artefam") || command.contains("abrir whatsapp") ||
                command.contains("orcamento no whatsapp") -> openArtefamWhatsApp()
            command.contains("artefam") && parseNumbers(command).size >= 2 -> artefamMath(command)
            command.contains("joga o dado") || command == "dado" ->
                speak("Deu ${(1..6).random()}, senhor.")
            command.contains("joga a moeda") || command == "moeda" ->
                speak(if ((0..1).random() == 0) "Cara, senhor." else "Coroa, senhor.")
            command.contains("sorteia") || command.contains("numero aleatorio") -> {
                val max = parseNumbers(command).firstOrNull()?.toInt()?.coerceIn(2, 100000) ?: 100
                speak("Sorteado: ${(1..max).random()}, senhor.")
            }
            tryLocalMath(command) -> Unit // conta/conversão resolvida localmente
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
                speak("JARVIS, sua IA própria, senhor. Funciono sozinho aqui no seu celular, com meus agentes.")
            command.contains("status") ->
                speak("Todos os sistemas online, senhor.")
            command.startsWith("timer") || command.contains("timer de") ||
                command.contains("me lembra em") || command.contains("lembrete em") ->
                handleTimer(command)
            else -> askBrain(command)
        }
    }


    // ---------- Agentes em paralelo, revisão e palmas (v27) ----------

    /**
     * Duas palmas fortes seguidas acordam (extra, além do nome).
     * Desligado por padrão (Prefs.clapWake): limiar alto, vale de
     * silêncio entre os picos e janela curta, pra barulho da casa
     * não disparar à toa. Só no plantão, sem falar/pensar, sem
     * outro app tocando. Só o aparelho do Lucas confirma se pega.
     */
    private fun detectClaps(rmsdB: Float) {
        if (!Prefs.clapWake(this) || !running || speaking || thinking ||
            mediaPaused
        ) return
        val now = System.currentTimeMillis()
        if (now <= awakeUntil) return // já acordado: palmas não fazem nada
        if (rmsdB < 3f) { clapValleySeen = true; return }
        if (rmsdB < 8.5f || !clapValleySeen) return
        clapValleySeen = false
        val sinceLast = now - lastClapAt
        lastClapAt = now
        if (sinceLast in 220..950 && now - lastClapWakeAt > 5_000) {
            lastClapWakeAt = now
            lastClapAt = 0L
            awakeUntil = now + AWAKE_WINDOW_MS
            awakeHardCap = awakeUntil + AWAKE_HARD_EXTRA_MS
            JarvisState.addLog("Acordado por duas palmas")
            updateMode()
            greetByHourOnce()
            restartListening(250)
        }
    }

    /** "Cancela os agentes": para fila e trabalho, timers ficam. */
    private fun cancelWorkAgents() {
        agentCancelGen.incrementAndGet()
        val count = JarvisState.cancelWorkAgents()
        pendingAgentReply = ""
        foregroundCompoundId = 0
        thinking = false
        thread(name = "jarvis-cancela-agentes") {
            AgentServer.cancelServerAgents(this)
        }
        speak(
            if (count > 0) "Agentes cancelados, senhor. Eram $count trabalhando ou na fila."
            else "Nenhum agente trabalhando pra cancelar, senhor."
        )
    }

    /** Status dos agentes: verdade do celular + do servidor, se der. */
    private fun agentsStatusCommand() {
        val local = JarvisState.agentsStatusSpeech()
        if (!AgentServer.configured(this)) {
            speak(local, long = true)
            return
        }
        thread(name = "jarvis-status-agentes") {
            val server = AgentServer.serverAgents(this)
            val extra = when {
                server == null -> " Servidor não respondeu agora."
                server.isEmpty() -> " No servidor, nenhum trabalhando."
                else -> " No servidor, ${server.size} trabalhando: " +
                    server.joinToString(", ") + "."
            }
            speak(local + extra, long = true)
        }
    }

    /** v27: bloqueio da Vivo por voz, com a verdade do papel. */
    private fun vivoBlockCommand(command: String) {
        when {
            command.contains("desliga") || command.contains("tira") -> {
                Prefs.setVivoBlock(this, false)
                speak("Bloqueio da Vivo desligado, senhor.")
            }
            command.contains("quantas") || command.contains("quantos") -> {
                val count = Prefs.vivoBlockedCount(this)
                val last = Prefs.vivoBlockedLastAt(this)
                val lastText = if (last > 0) " Última em " +
                    SimpleDateFormat("dd/MM HH:mm", Locale("pt", "BR"))
                        .format(Date(last)) +
                    " (${Prefs.vivoBlockedLastLabel(this)})."
                else ""
                speak(
                    "Desliguei $count ligação(ões) da Vivo ou telemarketing, senhor.$lastText",
                    long = true
                )
            }
            else -> {
                Prefs.setVivoBlock(this, true)
                speak(
                    if (hasCallScreeningRole())
                        "Bloqueio da Vivo ligado, senhor. Recuso em silêncio antes de tocar."
                    else {
                        openPanelRequest("vivo")
                        "Bloqueio da Vivo ligado, senhor. Autorize a triagem " +
                            "de chamadas na tela que abriu; sem isso o " +
                            "Android não me deixa recusar."
                    }
                )
            }
        }
    }

    /** Versão real instalada (PackageInfo), sem chute do cérebro. */
    private fun installedVersion(): String = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        "${info.versionName} (código ${info.longVersionCode})"
    } catch (_: Exception) {
        "desconhecida"
    }

    /** Abre o painel só pra disparar a tela de autorização do
     *  sistema (frente continua só o reator, sem botão). */
    private fun openPanelRequest(kind: String) {
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_REQUEST, kind)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
            )
        } catch (_: Exception) { }
    }

    private fun hasCallScreeningRole(): Boolean {
        return try {
            val rm = getSystemService(android.app.role.RoleManager::class.java)
            rm?.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING) == true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * "Revisão completa" — o nosso jarvis doctor: servidor, voz,
     * microfone/plantão, agentes e conexões, tudo honesto e curto.
     * Agenda/e-mail/WhatsApp ainda não conectados: fala que falta
     * conectar, nunca finge acesso.
     */
    private fun revisaoCompleta() {
        thread(name = "jarvis-revisao") {
            val serverPart = when {
                !AgentServer.configured(this) ->
                    "servidor ainda não conectado, cérebro na nuvem ativo"
                AgentServer.health(this) -> "servidor do notebook online, painel e voz no PC pelo arquivo 5"
                else -> "servidor não respondeu, cérebro na nuvem assumiu"
            }
            HeadsetMic.refreshRoute(this)
            val micPart = when {
                !hasMicPermission() -> "microfone sem permissão"
                running -> "plantão ouvindo pelo ${JarvisState.micDevice} (${JarvisState.listenStatus.lowercase(Locale("pt", "BR"))})"
                else -> "plantão desligado"
            }
            val runningAgents = JarvisState.runningWorkAgents().size
            val agentsPart = if (runningAgents > 0)
                "$runningAgents agente(s) trabalhando agora"
            else "nenhum agente trabalhando agora"
            val whatsPart = if (PhoneControl.notificationAccessGranted(this))
                "WhatsApp só pelos avisos de notificação"
            else "WhatsApp sem acesso"
            val clapPart = if (Prefs.clapWake(this)) "palmas ligadas"
                else "palmas desligadas"
            val evolutionPart = if (Prefs.autoEvolution(this)) {
                val last = Prefs.lastAutoUpdateCode(this)
                "evolução automática ligada" +
                    if (last > 0) ", última atualização sozinho foi pra versão $last" else ""
            } else "evolução automática desligada"
            val upMin = if (JarvisState.listenSince > 0)
                (System.currentTimeMillis() - JarvisState.listenSince) / 60_000L
            else 0L
            val vivoPart = when {
                !Prefs.vivoBlock(this) -> "bloqueio da Vivo desligado"
                !hasCallScreeningRole() ->
                    "bloqueio da Vivo esperando autorização no painel"
                else -> "bloqueio da Vivo ativo, " +
                    "${Prefs.vivoBlockedCount(this)} ligação(ões) recusada(s)"
            }
            val listenPart = "escuta de pé há $upMin minuto(s), " +
                "religou ${JarvisState.listenRelights} vez(es) sozinha"
            val voicePart = "voz ${JarvisState.voiceSource}" +
                if (CloudVoice.lastError.isNotBlank() &&
                    !JarvisState.voiceSource.contains("neural")
                ) " (última falha: ${CloudVoice.lastError})" else ""
            val micDiag = run {
                val pico = micPeakRmsDb
                val ruido = micNoiseRmsDb
                val nivel = when {
                    pico < -80f -> "ainda sem nível medido nesta sessão"
                    pico < -1f -> "microfone chegando bem baixo"
                    pico < 3f -> "microfone chegando baixo"
                    pico < 7f -> "microfone em nível bom"
                    else -> "microfone em nível forte"
                }
                val ambiente = when {
                    ruido > 3f -> "ambiente ruidoso"
                    ruido > 0f -> "ambiente com algum ruído"
                    else -> "ambiente quieto"
                }
                val calibrado = Prefs.micCalibratedPeak(this)
                "$nivel, $ambiente" + if (calibrado > -80f)
                    ", calibrado pra sua voz normal"
                else ", sem calibração ainda: diga calibrar microfone"
            }
            val capturePart = when {
                JarvisState.lastCaptureAt == 0L ->
                    "reconhecedor ${JarvisState.micEngine}, ainda não captei fala nesta sessão"
                System.currentTimeMillis() - JarvisState.lastCaptureAt < 5 * 60_000L ->
                    "reconhecedor ${JarvisState.micEngine}, captei sua fala agora há pouco, microfone chegando"
                else ->
                    "reconhecedor ${JarvisState.micEngine}, última captação faz mais de cinco minutos"
            }
            val speedPart = if (JarvisState.lastFirstWordMs > 0)
                "primeira palavra da última resposta em " +
                    "${"%.1f".format(JarvisState.lastFirstWordMs / 1000.0)} segundos; "
            else if (JarvisState.lastReplyMs > 0)
                "última resposta em ${"%.1f".format(JarvisState.lastReplyMs / 1000.0)} segundos; "
            else ""
            val reasonPart = "última fala porque: " +
                JarvisState.lastSpeechReason + "; sentinela estrito, " +
                "só falo chamado pelo nome ou aviso autorizado; " +
                "proativo " + (if (Prefs.proactive(this)) "ligado" else "desligado")
            speak(
                "Revisão completa da versão ${installedVersion()}, senhor: $serverPart; $voicePart; " +
                    "$micPart; $micDiag; $capturePart; $listenPart; ${speedPart}$reasonPart; $agentsPart; $vivoPart; $clapPart; $evolutionPart. " +
                    "Agenda e e-mail ainda não conectados, falta conectar. $whatsPart.",
                long = true
            )
        }
    }

    /**
     * Coordenador v27: subtarefas dos especialistas rodam AO MESMO
     * TEMPO no pool (teto Agents.MAX_PARALLEL, resto na fila), cada
     * uma com timeout; o que falhar vira falha curta e as outras
     * entregam. Uma resposta final só, sem narrar o processo.
     * Chamar "JARVIS" no meio não cancela: o resultado espera a
     * conversa liberar. Só "cancela os agentes" para o trabalho.
     */
    private fun runCompound(subtasks: List<Agents.Subtask>) {
        val compoundId = compoundSeq.incrementAndGet()
        val cancelGen = agentCancelGen.get()
        foregroundCompoundId = compoundId
        thinking = true
        thinkingSince = System.currentTimeMillis()
        JarvisState.mode = "PENSANDO"
        updateListenStatus()
        startBargeInListening()
        val ids = subtasks.map {
            JarvisState.startAgent("${it.agent}: ${it.label}", status = "na fila")
        }
        JarvisState.addLog(
            "Pedido composto: ${subtasks.size} agentes em paralelo (" +
                subtasks.joinToString(", ") { it.label } + ")"
        )
        thread(name = "jarvis-coordenador") {
            val futures = subtasks.mapIndexed { index, subtask ->
                agentPool.submit(Callable {
                    if (cancelGen != agentCancelGen.get()) {
                        JarvisState.finishAgent(ids[index], "cancelada")
                        return@Callable null
                    }
                    JarvisState.setAgentStatus(ids[index], "rodando")
                    try {
                        val result = subtaskText(subtask)
                        JarvisState.finishAgent(ids[index], "concluída")
                        result
                    } catch (_: Exception) {
                        JarvisState.finishAgent(ids[index], "falhou")
                        "${subtask.label} não consegui agora"
                    }
                })
            }
            val deadline = System.currentTimeMillis() + Agents.SUBTASK_TIMEOUT_MS
            val parts = futures.mapIndexed { index, future ->
                val remaining = deadline - System.currentTimeMillis()
                try {
                    if (remaining <= 0) throw TimeoutException()
                    future.get(remaining, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    future.cancel(true)
                    JarvisState.finishAgent(ids[index], "falhou")
                    "${subtasks[index].label} demorou demais"
                } catch (_: Exception) {
                    JarvisState.finishAgent(ids[index], "falhou")
                    "${subtasks[index].label} não consegui agora"
                }
            }
            if (cancelGen != agentCancelGen.get()) return@thread
            val reply = Agents.joinResults(parts.filterNotNull())
            main.post {
                if (foregroundCompoundId == compoundId) {
                    foregroundCompoundId = 0
                    thinking = false
                }
                if (speaking || thinking) {
                    // Ele chamou no meio e está em outro comando:
                    // agentes terminaram, resultado espera liberar.
                    pendingAgentReply = reply
                    schedulePendingAgentReply()
                } else {
                    speak(reply, long = true)
                }
            }
        }
    }

    private fun schedulePendingAgentReply() {
        main.postDelayed({
            if (pendingAgentReply.isBlank()) return@postDelayed
            if (speaking || thinking) {
                schedulePendingAgentReply()
            } else {
                val reply = pendingAgentReply
                pendingAgentReply = ""
                speak(reply, long = true)
            }
        }, 2_500)
    }

    /** Executa uma subtarefa e devolve o texto curto dela. */
    private fun subtaskText(subtask: Agents.Subtask): String {
        val command = subtask.command
        return when (subtask.kind) {
            Agents.Kind.CLIMA ->
                fetchWeather() ?: "clima não consegui ler agora"
            Agents.Kind.ARTEFAM -> {
                val parsed = ArtefamQuotes.parseMeasures(command)
                if (parsed == null) {
                    "orçamento Artefam faltaram as medidas"
                } else {
                    val (w, h, rest) = parsed
                    val area = w * h
                    val price = rest.firstOrNull { it > 0 }
                        ?: ArtefamQuotes.pricePerM2(this)
                    if (price > 0) {
                        "orçamento Artefam ${ArtefamQuotes.measure(w)} por " +
                            "${ArtefamQuotes.measure(h)}: ${ArtefamQuotes.measure(area)} " +
                            "metros quadrados, cerca de ${ArtefamQuotes.money(area * price)}"
                    } else {
                        "orçamento Artefam ${ArtefamQuotes.measure(w)} por " +
                            "${ArtefamQuotes.measure(h)}: ${ArtefamQuotes.measure(area)} " +
                            "metros quadrados, falta o preço do metro"
                    }
                }
            }
            Agents.Kind.FINANCAS -> Finance.answer(command)
            Agents.Kind.TAREFAS -> {
                val open = GiFunctions.openTasks(this)
                if (open.isEmpty()) "nenhuma tarefa aberta"
                else "tarefas: " + open.take(4).joinToString("; ") {
                    it.text + GiFunctions.dueText(it)
                }
            }
            Agents.Kind.RESUMO -> {
                val hora = SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())
                val parts = mutableListOf("são $hora")
                fetchWeather()?.let { parts.add(it.removeSuffix(".")) }
                val today = GiFunctions.todayTasks(this)
                parts.add(
                    if (today.isEmpty()) "nenhuma tarefa para hoje"
                    else "tarefas de hoje: " + today.take(3).joinToString("; ") { it.text }
                )
                parts.joinToString(", ")
            }
            Agents.Kind.BATERIA -> {
                val level = batteryLevel()
                if (level >= 0) "bateria em $level%" else "bateria não consegui ler"
            }
            Agents.Kind.HORAS -> "são " +
                SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())
            Agents.Kind.DATA -> "hoje é " +
                SimpleDateFormat("EEEE, d 'de' MMMM", Locale("pt", "BR")).format(Date())
            Agents.Kind.MEMORIA -> {
                val facts = Prefs.facts(this)
                if (facts.isEmpty()) "nada guardado na memória ainda"
                else "lembro de: " + facts.takeLast(4).joinToString("; ")
            }
            Agents.Kind.SEGURANCA ->
                SecurityCheck.scan(this)?.spoken ?: "segurança não consegui verificar agora"
            Agents.Kind.BUSCA, Agents.Kind.PERGUNTA -> {
                val question = command
                    .removePrefix("pesquisa ").removePrefix("busca ")
                    .removePrefix("procura ").trim()
                val ctx = "hora " +
                    SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())
                Brain.ask(question, Prefs.facts(this), ctx, appContext = this)
                    ?: "essa parte não consegui responder agora"
            }
        }
    }

    // ---------- Atualização dentro do app (v6) ----------

    private fun maybeAutoCheckUpdate() {
        if (!Prefs.updateAutoCheck(this)) return
        val last = Prefs.updateLastCheck(this)
        if (System.currentTimeMillis() - last < UPDATE_CHECK_MS) return // v31: a cada 15 min
        checkUpdate(announce = false)
    }

    private fun checkUpdate(announce: Boolean) {
        Updater.check(this) { result ->
            main.post {
                when (result) {
                    is Updater.CheckResult.Available -> {
                        JarvisState.addLog(
                            "Atualização ${result.info.versionName} disponível"
                        )
                        notifyUpdateAvailable(result.info)
                        // v28 AUTOEVOLUÇÃO: baixa, confere e instala
                        // SOZINHO em momento ocioso — nada de link
                        // manual pro Lucas (pedido dele). Se o
                        // Android exigir confirmação, o receptor
                        // avisa honesto e abre a tela uma vez.
                        if (Prefs.autoEvolution(this) &&
                            result.info.apkUrl.isNotBlank() &&
                            !Updater.downloading
                        ) {
                            JarvisState.addLog("Autoevolução: instalando sozinho")
                            startAutoInstall()
                        } else if (Prefs.updateAutoDownload(this) &&
                            result.info.apkUrl.isNotBlank() &&
                            Prefs.updateDownloadedCode(this) != result.info.versionCode &&
                            !Updater.downloading
                        ) {
                            JarvisState.addLog("Baixando atualização sozinho")
                            startUpdateDownload(auto = true)
                        } else {
                            speak(
                                "Versão ${result.info.versionName} disponível, senhor." +
                                    if (result.info.apkUrl.isBlank())
                                        " Peça o link à Gi."
                                    else " Diga baixar atualização."
                            )
                        }
                    }
                    is Updater.CheckResult.UpToDate ->
                        if (announce) speak("Já está atualizado, senhor.")
                    is Updater.CheckResult.Failed ->
                        if (announce) speak("Não consegui verificar agora, senhor.")
                }
            }
        }
    }

    private fun downloadUpdate() {
        if (Prefs.updateApkUrl(this).isBlank()) {
            // Sem link no update.json: verifica de novo antes de desistir.
            Updater.check(this) { result ->
                main.post {
                    if (result is Updater.CheckResult.Available &&
                        result.info.apkUrl.isNotBlank()
                    ) {
                        startUpdateDownload()
                    } else {
                        speak("Sem link de download ainda, senhor. Peça à Gi.")
                    }
                }
            }
            return
        }
        startUpdateDownload()
    }

    private fun startUpdateDownload(auto: Boolean = false) {
        // v20: baixar é processo — silêncio; só fala o resultado final.
        Updater.downloadAndInstall(this) { ok, message ->
            main.post {
                if (ok) {
                    JarvisState.addLog("Atualização baixada")
                    Prefs.setUpdateDownloadedCode(
                        this, Prefs.updateAvailableCode(this)
                    )
                    speak("Atualização baixada, senhor. Toque para instalar.")
                } else {
                    speak("Falha no download, senhor.")
                    JarvisState.addLog("Download da atualização falhou: $message")
                }
            }
        }
    }

    /** Momento seguro pra instalar sozinho: nada falando,
     *  pensando ou conversa aberta agora há pouco. */
    private fun updateIdle(): Boolean =
        !speaking && !thinking &&
            System.currentTimeMillis() > awakeUntil &&
            JarvisState.runningWorkAgents().isEmpty()

    private var autoInstallAttempts = 0
    private fun startAutoInstall() {
        if (!packageManager.canRequestPackageInstalls()) {
            // Autorização única: guia ele uma vez só; depois disso
            // nunca mais link manual.
            JarvisState.addLog("Autoevolução esperando autorização única de instalar")
            speak(
                "Senhor, pra eu me atualizar sozinho daqui pra frente, " +
                    "autorize uma vez só na tela que vou abrir. Depois nunca mais link manual."
            )
            openPanelRequest("install")
            return
        }
        if (!updateIdle()) {
            // Não instala no meio de conversa: tenta de novo em 1 min.
            if (++autoInstallAttempts <= 30) {
                main.postDelayed({ startAutoInstall() }, 60_000L)
            }
            return
        }
        autoInstallAttempts = 0
        Updater.downloadAndAutoInstall(this, idleCheck = { updateIdle() }) { ok, message ->
            main.post {
                if (ok) {
                    JarvisState.addLog("Autoatualização em andamento")
                } else {
                    JarvisState.addLog("Autoatualização não rolou: $message")
                    speak("Não consegui me atualizar sozinho, senhor. $message.")
                }
            }
        }
    }

    private fun notifyUpdateAvailable(info: Updater.UpdateInfo) {
        try {
            val channel = NotificationChannel(
                "jarvis_atualizacao", "Atualizações do JARVIS",
                NotificationManager.IMPORTANCE_DEFAULT
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
            val openIntent = PendingIntent.getActivity(
                this, 10, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )
            val downloadIntent = PendingIntent.getService(
                this, 11,
                Intent(this, JarvisService::class.java)
                    .setAction(ACTION_UPDATE_DOWNLOAD),
                PendingIntent.FLAG_IMMUTABLE
            )
            val builder = Notification.Builder(this, "jarvis_atualizacao")
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("JARVIS ${info.versionName} disponível")
                .setContentText(
                    if (info.notes.isNotBlank()) info.notes
                    else "Toque para abrir o painel, senhor."
                )
                .setContentIntent(openIntent)
                .setAutoCancel(true)
            if (info.apkUrl.isNotBlank()) {
                builder.addAction(
                    Notification.Action.Builder(
                        null as android.graphics.drawable.Icon?,
                        "Baixar e instalar", downloadIntent
                    ).build()
                )
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(2, builder.build())
        } catch (_: Exception) { /* notificação é bônus, não trava nada */ }
    }

    private fun bluetoothStatus() {
        BluetoothHelper.refreshConnected(this)
        if (!BluetoothHelper.hasPermission(this)) {
            speak("Falta permissão de Bluetooth no painel, senhor.")
            return
        }
        if (!BluetoothHelper.isEnabled(this)) {
            speak("Bluetooth desligado, senhor.")
            return
        }
        val devices = BluetoothHelper.pairedDevices(this)
        if (devices.isEmpty()) {
            speak("Nenhum aparelho pareado, senhor.")
            return
        }
        val connected = devices.filter { it.connected }
        speak(
            if (connected.isNotEmpty())
                "Conectado: " + connected.joinToString(", ") { it.name } + ", senhor."
            else "Pareados: " + devices.take(5).joinToString(", ") { it.name } +
                ". Nenhum conectado, senhor."
        )
    }

    // ---------- Voz JARVIS / Prepara o Pix (v8) ----------

    /**
     * Escolhe a voz pt-BR mais natural/humanizada do aparelho (v9).
     * Vozes de rede/neural do motor de TTS soam muito menos robóticas que
     * as compactas embutidas, então elas ganham; depois vêm qualidade alta,
     * latência baixa e nome masculino (o JARVIS do filme é um mordomo).
     * Se nada disso existir, mantém a voz padrão do aparelho.
     */
    /**
     * Aplica a voz JARVIS natural (v10, sempre ativa): tom quase natural,
     * ritmo calmo e a voz pt-BR mais humanizada do aparelho. Chamado na
     * inicialização do TTS, a cada início do plantão e a cada fala, para
     * nunca depender de o Lucas ativar nem voltar sozinho para a voz
     * robótica. Publica em JarvisState qual voz está em uso, para o
     * painel mostrar — inclusive quando o aparelho só tem voz compacta.
     */
    private fun applyJarvisVoice() {
        Prefs.jarvisVoice(this) // força ligada, mesmo se estava desligada
        if (!ttsReady) {
            JarvisState.voiceNote =
                "A voz natural fica sempre ativa. Ligando o motor de voz…"
            return
        }
        tts?.setPitch(0.96f) // v29: quase natural
        // v15: bem mais lento e natural — o Lucas achou rápido demais.
        tts?.setSpeechRate(0.94f)
        pickJarvisVoice()
    }

    /**
     * Escolhe a voz pt-BR mais natural/humanizada do aparelho (v9).
     * Vozes de rede/neural do motor de TTS soam muito menos robóticas que
     * as compactas embutidas, então elas ganham; depois vêm qualidade alta,
     * latência baixa e nome masculino (o JARVIS do filme é um mordomo).
     * Se nada disso existir, mantém a voz padrão e avisa no painel.
     */
    private fun pickJarvisVoice() {
        try {
            val voices = tts?.voices
            val pt = voices?.filter { it.locale?.language == "pt" }.orEmpty()
            if (pt.isEmpty()) {
                JarvisState.voiceName = tts?.voice?.name ?: "voz padrão do aparelho"
                JarvisState.voiceCompact = true
                JarvisState.voiceNote =
                    "Não achei uma voz em português neste aparelho, então " +
                    "ele usa a voz padrão, que pode soar robótica. Toque em " +
                    "BAIXAR VOZ DE ALTA QUALIDADE e baixe a voz em " +
                    "português (Brasil) para melhorar."
                return
            }
            fun score(v: android.speech.tts.Voice): Int {
                var points = 0
                val name = v.name.lowercase()
                // pt-BR exato vale mais que pt-PT genérico.
                if (v.locale?.country.equals("BR", ignoreCase = true)) points += 40
                // Voz de rede/neural: a mais humanizada que o aparelho tem.
                if (v.isNetworkConnectionRequired) points += 60
                if (v.features?.contains(
                        TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS
                    ) == true
                ) points += 30
                // Qualidade e latência declaradas pelo motor.
                points += v.quality / 10
                points -= v.latency / 50
                // Mordomo: nome masculino quando o motor declara.
                if (name.contains("male") || name.contains("homem") ||
                    name.contains("masculin") || name.contains("-m-") ||
                    name.endsWith("-m")
                ) points += 25
                if (name.contains("female") || name.contains("mulher") ||
                    name.contains("feminin")
                ) points -= 15
                // Nomes de vozes compactas/robóticas conhecidas perdem.
                if (name.contains("compact") || name.contains("robot") ||
                    name.contains("espeak") || name.contains("pico")
                ) points -= 50
                return points
            }
            val chosen = pt.maxByOrNull { score(it) } ?: return
            if (tts?.voice?.name != chosen.name) tts?.voice = chosen
            val chosenName = chosen.name.lowercase()
            val compact = chosenName.contains("compact") ||
                chosenName.contains("robot") || chosenName.contains("espeak") ||
                chosenName.contains("pico") ||
                (!chosen.isNetworkConnectionRequired &&
                    chosen.quality <= android.speech.tts.Voice.QUALITY_LOW)
            JarvisState.voiceName = chosen.name
            JarvisState.voiceCompact = compact
            JarvisState.voiceNote = if (compact) {
                "Só tem voz simples neste aparelho, por isso ela ainda pode " +
                "soar um pouco robótica. Toque em BAIXAR VOZ DE ALTA " +
                "QUALIDADE e baixe a voz em português (Brasil): é isso que " +
                "deixa a voz de gente."
            } else {
                "Voz natural sempre ativa, com a voz mais humanizada " +
                "deste aparelho."
            }
            if (lastVoiceName != chosen.name) {
                lastVoiceName = chosen.name
                JarvisState.addLog("Voz natural sempre ativa: ${chosen.name}")
            }
        } catch (_: Exception) { /* mantém a voz padrão */ }
    }

    /** Quebra a resposta em frases para falar com pausas naturais (v9). */
    private fun splitForSpeech(text: String): List<String> {
        val clean = text.trim().replace(Regex("\\s+"), " ")
        if (clean.length <= 110) return listOf(clean) // v29: menos junções
        val sentences = clean.split(Regex("(?<=[.!?…])\\s+"))
            .map { it.trim() }.filter { it.isNotBlank() }
        if (sentences.size <= 1) return listOf(clean)
        // Junta frases curtinhas com a seguinte para não picotar a fala.
        val chunks = mutableListOf<String>()
        var current = ""
        for (sentence in sentences) {
            current = if (current.isBlank()) sentence else "$current $sentence"
            if (current.length >= 70) {
                chunks.add(current)
                current = ""
            }
        }
        if (current.isNotBlank()) chunks.add(current)
        return chunks.ifEmpty { listOf(clean) }
    }

    /** Pausa depois de cada frase: respiro de gente, não de robô (v9). */
    private fun pauseAfter(chunk: String): Long = when {
        // v29: pausas de gente (550-850ms soava robô pausando).
        chunk.endsWith("?") || chunk.endsWith("!") -> 450L
        chunk.endsWith("…") || chunk.endsWith("...") -> 550L
        else -> 320L
    }

    /**
     * Prepara o Pix: guarda valor/destinatário/chave, copia a chave e abre
     * o Inter. NUNCA executa o Pix nem guarda senha — quem confirma é o
     * Lucas, com biometria/responsável, dentro do banco.
     */
    private fun preparePix(command: String) {
        val amount = parseNumbers(command).firstOrNull()
        val key = Regex("""chave\s+(\S+)""").find(command)?.groupValues?.get(1).orEmpty()
        val who = Regex("""(?:pra|para)\s+([a-z ]+?)(?:\s+chave|$)""")
            .find(command)?.groupValues?.get(1)?.trim().orEmpty()
        if (key.isNotBlank()) {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(
                    android.content.ClipData.newPlainText("chave Pix", key)
                )
            } catch (_: Exception) { }
        }
        JarvisState.addLog(
            "Pix preparado: ${amount ?: "?"} para ${who.ifBlank { "?" }}" +
                if (key.isNotBlank()) " (chave copiada)" else ""
        )
        speak(
            "Pix preparado, senhor" +
                (if (amount != null) ": ${GiFunctions.moneyText(amount)}" else "") +
                (if (who.isNotBlank()) " para $who" else "") +
                (if (key.isNotBlank()) ". Chave copiada, é só colar" else "") +
                ". Abrindo o Inter para o senhor conferir e confirmar."
        )
        openInter()
    }

    private fun openInter() {
        try {
            val launch = packageManager.getLaunchIntentForPackage("br.com.intermedium")
            if (launch != null) {
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.bancointer.com.br"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        } catch (_: Exception) {
            speak("Não consegui abrir o Inter, senhor.")
        }
    }

    // ---------- Funções estilo Gi (v8) ----------

    private fun addTaskCommand(command: String) {
        var text = command
            .removePrefix("nova tarefa ").removePrefix("cria tarefa ")
            .removePrefix("adiciona tarefa ").removePrefix("tarefa ")
            .trim()
        val (clean, dueAt) = GiFunctions.extractDue(text)
        text = clean
        if (text.isBlank()) {
            speak("Qual tarefa, senhor? Diga nova tarefa e o que é.")
            return
        }
        val task = GiFunctions.addTask(this, text, dueAt)
        scheduleTaskReminder(task)
        speak("Guardada, senhor.")
    }

    private fun listTasks() {
        val open = GiFunctions.openTasks(this)
        speak(
            if (open.isEmpty()) "Nenhuma tarefa aberta, senhor."
            else "Tarefas: " + open.take(5).joinToString("; ") {
                it.text + GiFunctions.dueText(it)
            } + ", senhor."
        )
    }

    private fun completeTaskCommand(command: String) {
        val term = command
            .removePrefix("conclui a tarefa ").removePrefix("conclui tarefa ")
            .removePrefix("concluir a tarefa ").removePrefix("concluir ")
            .removePrefix("conclui ").removePrefix("termina a tarefa ")
            .removePrefix("feito ").removePrefix("feito")
            .trim()
        val done = GiFunctions.completeTask(this, term)
        if (done != null) {
            cancelTaskReminder(done)
            speak("Feito, senhor.")
        } else {
            speak("Não achei essa tarefa aberta, senhor.")
        }
    }

    private fun scheduleTaskReminders() {
        GiFunctions.openTasks(this).forEach { scheduleTaskReminder(it) }
    }

    private fun scheduleTaskReminder(task: GiFunctions.Task) {
        if (task.dueAt <= System.currentTimeMillis()) return
        val label = "Tarefa: ${task.text}"
        val runnable = Runnable {
            timerRunnables.remove(label)
            JarvisState.removeProtocol(label)
            if (running) speak("Senhor, tarefa agora: ${task.text}.", reason = "lembrete de tarefa que você pediu")
        }
        timerRunnables[label]?.let { main.removeCallbacks(it) }
        timerRunnables[label] = runnable
        JarvisState.removeProtocol(label)
        JarvisState.addProtocol(label, task.dueAt)
        main.postDelayed(runnable, task.dueAt - System.currentTimeMillis())
        // v13 proativo: lembrete 30 min antes, agendado sozinho
        // (interno e reversível; desligável no painel).
        val earlyLabel = "Lembrete antecipado: ${task.text}"
        val earlyAt = task.dueAt - 30 * 60_000L
        timerRunnables[earlyLabel]?.let { main.removeCallbacks(it) }
        if (Prefs.proactive(this) && earlyAt > System.currentTimeMillis()) {
            val early = Runnable {
                timerRunnables.remove(earlyLabel)
                JarvisState.removeProtocol(earlyLabel)
                if (running && Prefs.proactive(this)) {
                    speak("Senhor, em 30 minutos: ${task.text}.", reason = "lembrete antecipado (proativo ligado por você)")
                }
            }
            timerRunnables[earlyLabel] = early
            JarvisState.removeProtocol(earlyLabel)
            JarvisState.addProtocol(earlyLabel, earlyAt)
            main.postDelayed(early, earlyAt - System.currentTimeMillis())
        }
    }

    /**
     * v13: decisões úteis com limites, só a partir do que o Lucas
     * anotou no app. Automático só no reversível (lembrete interno);
     * alarme é sugestão com pergunta curta. Sem gastar, sem mensagem
     * a terceiros, sem mexer em conta, sem agenda do celular sem
     * autorização. Silêncio proativo de madrugada (23h-7h) e quando
     * outro app está tocando/falando/pensando.
     */
    private fun proactiveCheck() {
        if (!running) return
        // v18: resumo da manhã no horário que ele escolheu (opcional).
        if (Prefs.morningEnabled(this) && !speaking && !thinking && !mediaPaused) {
            val cal = Calendar.getInstance()
            val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
            val dueMin = Prefs.morningHour(this) * 60 + Prefs.morningMinute(this)
            val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            if (nowMin in dueMin..(dueMin + 10) &&
                Prefs.morningSpokenDay(this) != day
            ) {
                Prefs.setMorningSpokenDay(this, day)
                resumoManha()
                return
            }
        }
        if (!Prefs.proactive(this)) return
        if (speaking || thinking || mediaPaused) return
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (hour >= 23 || hour < 7) return
        val now = System.currentTimeMillis()
        val notified = Prefs.proactiveNotified(this)
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        // Compromisso em até 1h: avisa e sugere alarme (pergunta).
        for (task in GiFunctions.openTasks(this)) {
            if (task.dueAt in (now + 1)..(now + 60 * 60_000L)) {
                val key = "compromisso-${task.id}-$day"
                if (key !in notified) {
                    Prefs.markProactiveNotified(this, key)
                    val cal = Calendar.getInstance()
                        .apply { timeInMillis = task.dueAt }
                    pendingAlarmHour = cal.get(Calendar.HOUR_OF_DAY)
                    pendingAlarmMinute = cal.get(Calendar.MINUTE)
                    pendingAlarmLabel = task.text
                    JarvisState.finishAgent(
                        JarvisState.startAgent("Agente Tarefas: compromisso ${task.text.take(30)}"),
                        "concluída"
                    )
                    speak(
                        "Senhor, compromisso às " +
                            SimpleDateFormat("HH:mm", Locale("pt", "BR"))
                                .format(Date(task.dueAt)) +
                            ": ${task.text}. Já deixei lembrete 30 minutos " +
                            "antes. Quer que eu ative um alarme também?",
                        reason = "proativo (ligado por você)"
                    )
                    return
                }
            }
            // Tarefa vencida há mais de 30 min e ainda aberta.
            if (task.dueAt in 1 until (now - 30 * 60_000L)) {
                val key = "vencida-${task.id}-$day"
                if (key !in notified) {
                    Prefs.markProactiveNotified(this, key)
                    speak("Senhor, tarefa vencendo: ${task.text}. Quer concluir ou remarcar?", reason = "proativo (ligado por você)")
                    return
                }
            }
        }
        // Bateria baixa (uma vez até recarregar).
        val level = batteryLevel()
        if (level in 1..20) {
            if ("bateria-baixa" !in notified) {
                Prefs.markProactiveNotified(this, "bateria-baixa")
                speak("Senhor, bateria em $level%. Melhor colocar para carregar.", reason = "proativo (ligado por você)")
                return
            }
        } else if (level > 30) {
            Prefs.clearProactiveNotified(this, "bateria-baixa")
        }
        // Pedido pra Gi parado há mais de 2h.
        val stale = GiBridge.pending(this)
            .firstOrNull { now - it.createdAt > 2 * 60 * 60_000L }
        if (stale != null) {
            val key = "gi-parado-${stale.id}-$day"
            if (key !in notified) {
                Prefs.markProactiveNotified(this, key)
                speak("Senhor, tem pedido pra Gi parado: ${stale.text}. Diga envia pra Gi quando quiser.", reason = "proativo (ligado por você)")
            }
            return
        }
        // v25 autoevolução: sugestão pelo hábito aprendido, no
        // máximo uma por dia por categoria. Só sugere, não executa.
        Evolution.habitSuggestion(this)?.let { speak(it, reason = "proativo (ligado por você)") }
    }

    private fun cancelTaskReminder(task: GiFunctions.Task) {
        val label = "Tarefa: ${task.text}"
        timerRunnables.remove(label)?.let { main.removeCallbacks(it) }
        JarvisState.removeProtocol(label)
    }


    /** v18: resumo da manhã falado, ~30 segundos. */
    private fun resumoManha() {
        val gen = taskGen.get()
        val agentId = JarvisState.startAgent("Agente Tarefas: resumo da manhã")
        foregroundAgentId = agentId
        thinking = true; thinkingSince = System.currentTimeMillis()
        JarvisState.mode = "PENSANDO"
        startBargeInListening()
        thread(name = "jarvis-manha") {
            val hora = SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())
            val parts = mutableListOf("${greeting()}, senhor. São $hora.")
            fetchWeather()?.let { parts.add(it) }
            val today = GiFunctions.todayTasks(this)
            parts.add(
                if (today.isEmpty()) "Nenhuma tarefa para hoje."
                else "Hoje: " + today.take(3).joinToString("; ") {
                    it.text + GiFunctions.dueText(it)
                } + "."
            )
            val pend = GiBridge.pending(this).size + GiBridge.awaiting(this).size
            if (pend > 0) parts.add("$pend pedido(s) aguardando na fila da Gi.")
            val level = batteryLevel()
            if (level in 0..30) parts.add("Bateria em $level%, melhor carregar.")
            if (Prefs.updateAvailableCode(this) > Updater.currentVersionCode(this)) {
                parts.add("Tem atualização nova do JARVIS.")
            }
            speakIfCurrent(gen, agentId, parts.joinToString(" "), long = true, reason = "resumo da manhã (ligado por você)")
        }
    }

    /** Abre o WhatsApp com o texto pronto; quem envia é o Lucas. */
    private fun openWhatsAppText(text: String) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            speakQuiet("WhatsApp aberto com o texto, senhor. Confira e envie.")
        } catch (_: Exception) {
            try {
                startActivity(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
                speakQuiet("Texto pronto para compartilhar, senhor.")
            } catch (_: Exception) {
                speak("Não consegui abrir o WhatsApp, senhor.")
            }
        }
    }

    /**
     * v18 Artefam forte. True se era comando Artefam:
     * - "preço do metro artefam 900" salva o preço por m²
     * - "orçamento artefam painel 2,20 por 2,52 para William"
     * - "artefam cozinha 3 por 2 a 900 o metro"
     * - "clientes artefam" / "manda o orçamento no whatsapp"
     */
    private fun artefamQuoteCommand(command: String): Boolean {
        val nums = parseNumbers(command)
        when {
            command.contains("clientes artefam") ||
                command.contains("orcamentos artefam") ||
                command.contains("meus orcamentos") -> {
                val list = ArtefamQuotes.quotes(this)
                speak(
                    if (list.isEmpty()) "Nenhum orçamento guardado ainda, senhor."
                    else "Últimos orçamentos: " +
                        list.takeLast(3).joinToString("; ") {
                            ArtefamQuotes.summaryLine(it)
                        } + ", senhor."
                )
                return true
            }
            (command.contains("manda") || command.contains("envia") ||
                command.contains("abre")) && command.contains("orcamento") &&
                command.contains("whatsapp") -> {
                val text = ArtefamQuotes.lastText(this)
                if (text.isBlank()) speak("Nenhum orçamento pronto ainda, senhor.")
                else openWhatsAppText(text)
                return true
            }
            (command.contains("preco do metro") ||
                command.contains("metro da artefam") ||
                command.contains("metro quadrado")) && nums.isNotEmpty() -> {
                val price = nums.last()
                ArtefamQuotes.setPricePerM2(this, price)
                speak("Preço salvo: ${ArtefamQuotes.money(price)} o metro quadrado, senhor.")
                return true
            }
            (command.contains("artefam") || command.contains("orcamento")) &&
                ArtefamQuotes.parseMeasures(command) != null -> {
                val (w, h, rest) = ArtefamQuotes.parseMeasures(command)!!
                // Preço falado no comando ("a 900 o metro") ou o salvo.
                var price = ArtefamQuotes.pricePerM2(this)
                val spokenPrice = rest.firstOrNull { it >= 50 }
                    ?: nums.lastOrNull { it >= 50 && command.contains("metro") }
                if (spokenPrice != null) {
                    price = spokenPrice
                    ArtefamQuotes.setPricePerM2(this, price)
                }
                if (price <= 0) {
                    speak(
                        "Área de ${ArtefamQuotes.measure(w * h)} metros quadrados, senhor. " +
                            "Me diga o preço do metro uma vez: preço do metro Artefam 900."
                    )
                    return true
                }
                // Cliente depois de "para/pro/pra"; item = palavra conhecida.
                val client = listOf(" para ", " pro ", " pra ")
                    .firstNotNullOfOrNull { marker ->
                        val idx = command.lastIndexOf(marker)
                        if (idx >= 0) command.substring(idx + marker.length)
                            .trim().split(" ").take(2).joinToString(" ")
                            .replaceFirstChar { it.uppercase() }
                        else null
                    } ?: ""
                val item = listOf(
                    "painel", "cozinha", "guarda roupa", "guarda-roupa",
                    "quarto", "banheiro", "escritorio", "closet", "mesa",
                    "gabinete", "armario", "movel"
                ).firstOrNull { command.contains(it) }
                    ?.replaceFirstChar { it.uppercase() } ?: "Móvel sob medida"
                val quote = ArtefamQuotes.Quote(
                    client, item, w, h, price, w * h * price,
                    System.currentTimeMillis()
                )
                ArtefamQuotes.addQuote(this, quote)
                JarvisState.finishAgent(
                    JarvisState.startAgent("Agente Artefam: orçamento $item"),
                    "concluída"
                )
                pendingWhatsAppText = ArtefamQuotes.whatsappText(quote)
                speak(
                    "$item de ${ArtefamQuotes.measure(w)} por " +
                        "${ArtefamQuotes.measure(h)}: " +
                        "${ArtefamQuotes.money(quote.total)}, senhor. " +
                        "Texto pronto. Abro o WhatsApp?"
                )
                return true
            }
        }
        return false
    }

    /** Resumo do dia estilo Gi: curto, tudo que importa de uma vez. */
    private fun resumoDoDia() {
        val gen = taskGen.get()
        val agentId = JarvisState.startAgent("Agente Tarefas: resumo do dia")
        foregroundAgentId = agentId
        thinking = true; thinkingSince = System.currentTimeMillis()
        JarvisState.mode = "PENSANDO"
        startBargeInListening()
        thread(name = "jarvis-resumo") {
            val hora = SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())
            val parts = mutableListOf("${greeting()}, senhor. São $hora.")
            fetchWeather()?.let { parts.add(it) }
            val level = batteryLevel()
            if (level >= 0) parts.add("Bateria em $level%.")
            val protocols = synchronized(JarvisState.protocols) {
                JarvisState.protocols.toList()
            }
            if (protocols.isNotEmpty()) {
                parts.add("Protocolos ativos: ${protocols.size}.")
            }
            val today = GiFunctions.todayTasks(this)
            parts.add(
                if (today.isEmpty()) "Nenhuma tarefa para hoje."
                else "Tarefas de hoje: " + today.take(4).joinToString("; ") {
                    it.text + GiFunctions.dueText(it)
                } + "."
            )
            val pend = GiBridge.pending(this).size
            val waiting = GiBridge.awaiting(this).size
            if (pend + waiting > 0) {
                parts.add("Pedidos para a Gi: $pend pendente, $waiting aguardando resposta.")
            }
            val notes = Prefs.notes(this)
            if (notes.isNotEmpty()) {
                parts.add("Última anotação: ${notes.last()}.")
            }
            speakIfCurrent(gen, agentId, parts.joinToString(" "), long = true)
        }
    }

    private fun registerPix(command: String) {
        val amount = parseNumbers(command).firstOrNull()
        if (amount == null || amount <= 0) {
            speak("De quanto foi o Pix, senhor? Diga registra Pix de 50 reais.")
            return
        }
        val entry = GiFunctions.addMoney(this, "pix", amount)
        val (_, tenMonth, _) = GiFunctions.monthTotals(this)
        speak(
            "Pix de ${GiFunctions.moneyText(amount)} registrado, senhor. " +
                "Dez por cento para a LIG: ${GiFunctions.moneyText(entry.tenPercent)}. " +
                "No mês, os dez por cento somam ${GiFunctions.moneyText(tenMonth)}."
        )
    }

    private fun registerAporte(command: String) {
        val amount = parseNumbers(command).firstOrNull()
        if (amount == null || amount <= 0) {
            speak("De quanto foi o aporte, senhor?")
            return
        }
        GiFunctions.addMoney(this, "aporte", amount)
        val (_, _, aportes) = GiFunctions.monthTotals(this)
        speak(
            "Aporte de ${GiFunctions.moneyText(amount)} registrado, senhor. " +
                "Total do mês: ${GiFunctions.moneyText(aportes)}."
        )
    }

    private fun investmentSummary() {
        val (pix, ten, aportes) = GiFunctions.monthTotals(this)
        speak(
            if (pix == 0.0 && aportes == 0.0)
                "Nada registrado esse mês, senhor. Diga registra Pix ou registra aporte."
            else "Esse mês: Pix recebidos ${GiFunctions.moneyText(pix)}, " +
                "dez por cento para a LIG ${GiFunctions.moneyText(ten)}, " +
                "aportes ${GiFunctions.moneyText(aportes)}, senhor."
        )
    }

    /**
     * v24 modo finanças: silêncio enquanto busca (cotação/Selic),
     * só a resposta final curta. Chamado de novo cancela a busca.
     */
    private fun financeCommand(command: String) {
        val gen = taskGen.get()
        val agentId = JarvisState.startAgent("Agente Tarefas: finanças")
        foregroundAgentId = agentId
        thinking = true; thinkingSince = System.currentTimeMillis()
        JarvisState.mode = "PENSANDO"
        updateListenStatus()
        startBargeInListening()
        thread(name = "jarvis-financas") {
            val reply = try {
                Finance.answer(command)
            } catch (_: Exception) {
                "Não consegui ler isso agora, senhor. Sem número inventado."
            }
            speakIfCurrent(gen, agentId, reply, long = true)
        }
    }

    private fun startPunctuation() {
        val exercise = GiFunctions.nextExercise(this)
        GiFunctions.setPendingExercise(this, exercise)
        speak(
            "Pontue esta frase, senhor: ${exercise.spoken}. " +
                "Responda começando com: resposta, e a frase pontuada."
        )
    }

    private fun answerPunctuation(command: String) {
        val exercise = GiFunctions.pendingExercise(this)
        if (exercise == null) {
            speak("Nenhum exercício aberto, senhor. Diga prática de pontuação.")
            return
        }
        val answer = command.removePrefix("minha resposta")
            .removePrefix("resposta").trim().removePrefix(":").trim()
        GiFunctions.setPendingExercise(this, null)
        // A resposta chega normalizada (sem acento); a correção confere
        // palavras, dois-pontos, vírgulas e ponto final do que foi ouvido.
        speak(GiFunctions.correctAnswer(exercise, answer))
    }

    /**
     * Atalhos prontos estilo Gi: entram na fila existente da ponte (v7),
     * sem mudar a ponte. Null se não for um atalho.
     */
    private fun giShortcutText(command: String): String? = when {
        command.contains("orcamento artefam") || command.contains("orcamento da artefam") ->
            "montar um orçamento da Artefam: " +
                command.replace("orcamento artefam", "").replace("orcamento da artefam", "")
                    .trim().ifBlank { "me pergunte as medidas e o móvel" }
        command.contains("post artefam") || command.contains("post da artefam") ||
            command.contains("postar na artefam") ->
            "preparar o próximo post do Instagram da Artefam para minha aprovação"
        command.contains("resumo gmail") || command.contains("resumo do gmail") ||
            command.contains("meus emails") ->
            "resumo do meu Gmail de hoje, sem vagas de emprego"
        command.contains("interessados marketplace") ||
            command.contains("interessados do marketplace") ->
            "verificar interessados novos nos anúncios da Artefam no Marketplace"
        else -> null
    }

    /**
     * Busca rápida: abre a busca no navegador com a pergunta.
     * Limite honesto: quem responde é o navegador, não o JARVIS.
     */
    private fun webSearch(command: String) {
        val query = command
            .removePrefix("pesquisa ").removePrefix("pesquisar ")
            .removePrefix("busca ").removePrefix("buscar ")
            .removePrefix("procura ").trim()
        if (query.isBlank()) {
            speak("Pesquisar o quê, senhor?")
            return
        }
        try {
            val url = "https://www.google.com/search?q=" +
                Uri.encode(query)
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            speakQuiet("Busca aberta, senhor.")
        } catch (_: Exception) {
            speak("Não consegui abrir a busca, senhor.")
        }
    }

    // ---------- Briefing / diagnóstico / clima ----------

    // ---------- Ponte com a Gi (v7) ----------

    /**
     * Extrai o pedido de "pede pra Gi ...", "manda pra Gi ...",
     * "pergunta pra Gi ...", "fala pra Gi ..." (comando já normalizado,
     * sem acento). Devolve null se não for um pedido para a Gi.
     */
    private fun giRequestText(command: String): String? {
        val prefixes = listOf(
            "pede pra gi", "pede para a gi", "pede para gi",
            "manda pra gi", "manda para a gi", "manda para gi",
            "pergunta pra gi", "pergunta para a gi",
            "fala pra gi", "fala para a gi",
            "pedido pra gi", "pedido para a gi"
        )
        for (prefix in prefixes) {
            if (command == prefix) return ""
            if (command.startsWith("$prefix ")) {
                return command.removePrefix(prefix).trim()
                    .removePrefix("que ").trim()
            }
        }
        return null
    }

    /** Abre o painel já na tela de compartilhar os pedidos pendentes. */
    private fun sendGiRequests() {
        val pend = GiBridge.pending(this)
        if (pend.isEmpty()) {
            speak("Nenhum pedido pendente para a Gi, senhor.")
            return
        }
        if (GiBridge.endpointEnabled(this) &&
            GiBridge.endpointUrl(this).startsWith("https://")
        ) {
            maybeSendGiEndpoint(announce = true)
            return
        }
        // v20: a tela de compartilhar abre sozinha; sem narrar.
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_SHARE_GI, true)
        startActivity(intent)
    }

    private fun maybeSendGiEndpoint(announce: Boolean = false) {
        if (!GiBridge.endpointEnabled(this) ||
            !GiBridge.endpointUrl(this).startsWith("https://")
        ) return
        GiBridge.sendPendingToEndpoint(this) { sent, error ->
            main.post {
                JarvisState.giStatus = when {
                    error != null -> "envio automático falhou: $error"
                    sent > 0 -> "$sent pedido(s) enviado(s) à Gi"
                    else -> "nada pendente para a Gi"
                }
                if (announce) {
                    speak(
                        if (error != null) "Não consegui enviar à Gi agora, senhor."
                        else "Enviado à Gi, senhor."
                    )
                }
            }
        }
    }

    private fun checkGiReplies() {
        if (!GiBridge.endpointEnabled(this) ||
            !GiBridge.endpointUrl(this).startsWith("https://")
        ) {
            val answered = GiBridge.lastAnswered(this)
            speak(
                if (answered != null) "A Gi respondeu: ${answered.reply}"
                else "Envio automático desligado, senhor. " +
                    "Cole a resposta da Gi no painel."
            )
            return
        }
        // v20: verificando em silêncio; só fala a resposta final.
        GiBridge.checkEndpointReplies(this) { answered, error ->
            main.post {
                val last = GiBridge.lastAnswered(this)
                speak(
                    when {
                        error != null -> "Não consegui verificar agora, senhor."
                        answered > 0 && last != null ->
                            "A Gi respondeu: ${last.reply}"
                        else -> "Ainda sem resposta da Gi, senhor."
                    }
                )
            }
        }
    }

    private fun greetByHourOnce() {
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val period = when {
            hour < 6 -> "madrugada"; hour < 12 -> "manha"
            hour < 18 -> "tarde"; else -> "noite"
        }
        val key = "greet_${cal.get(Calendar.DAY_OF_YEAR)}_$period"
        val p = getSharedPreferences("jarvis", MODE_PRIVATE)
        if (p.getBoolean(key, false)) return
        p.edit().putBoolean(key, true).apply()
        val habit = Evolution.habitSuggestion(this)
        speak(
            if (habit != null) "${greeting()}, senhor. $habit"
            else "${greeting()}, senhor. Pode falar, estou ouvindo."
        )
    }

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
        val gen = taskGen.get()
        val agentId = JarvisState.startAgent("Agente Tarefas: briefing")
        foregroundAgentId = agentId
        thinking = true; thinkingSince = System.currentTimeMillis()
        JarvisState.mode = "PENSANDO"
        startBargeInListening()
        thread(name = "jarvis-briefing") {
            val hora = SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date())
            val data = SimpleDateFormat("EEEE, d 'de' MMMM", Locale("pt", "BR")).format(Date())
            val level = batteryLevel()
            val weather = fetchWeather()
            val parts = mutableListOf("${greeting()}, senhor. São $hora de $data.")
            if (weather != null) parts.add(weather)
            if (level >= 0) parts.add("Bateria em $level%.")
            speakIfCurrent(gen, agentId, parts.joinToString(" "), long = true)
        }
    }


    /**
     * Controle do celular por voz (v10). True se o comando era disso.
     * Limites honestos em PhoneControl: nada contorna segurança, ligar e
     * mandar mensagem sempre param na tela de confirmação do Lucas.
     */
    private fun phoneCommand(command: String): Boolean {
        val nums = parseNumbers(command)
        when {
            // Lanterna
            command.contains("lanterna") -> {
                speakQuiet(
                    when {
                        command.contains("desliga") || command.contains("apaga") ->
                            PhoneControl.setTorch(this, false)
                        command.contains("liga") || command.contains("acende") ->
                            PhoneControl.setTorch(this, true)
                        else -> PhoneControl.toggleTorch(this)
                    }
                )
            }
            // Não perturbe
            command.contains("nao perturbe") -> {
                speakQuiet(
                    PhoneControl.setDnd(
                        this,
                        !(command.contains("desliga") ||
                            command.contains("desativa") ||
                            command.contains("tira"))
                    )
                )
            }
            // Volume
            command.contains("volume") || command == "mais alto" ||
                command == "mais baixo" -> {
                val percent = if (command.contains("por cento") ||
                    command.contains("%")
                ) nums.firstOrNull()?.toInt() else null
                speakQuiet(
                    PhoneControl.volume(
                        this,
                        when {
                            command.contains("maximo") -> "max"
                            command.contains("mudo") ||
                                command.contains("silencia") -> "mute"
                            command.contains("abaixa") ||
                                command.contains("diminui") ||
                                command.contains("mais baixo") -> "down"
                            else -> "up"
                        },
                        percent
                    )
                )
            }
            // Brilho
            command.contains("brilho") -> {
                val percent = if (command.contains("por cento"))
                    nums.firstOrNull()?.toInt() else null
                speakQuiet(
                    PhoneControl.brightness(
                        this,
                        when {
                            command.contains("aumenta") ||
                                command.contains("sobe") -> true
                            command.contains("abaixa") ||
                                command.contains("diminui") -> false
                            else -> null
                        },
                        percent
                    )
                )
            }
            // Wi-Fi / modo avião: Android não deixa direto, abre a tela
            command.contains("wi fi") || command.contains("wifi") ->
                speakQuiet(PhoneControl.openWifi(this))
            command.contains("modo aviao") ->
                speakQuiet(PhoneControl.openAirplane(this))
            // WhatsApp/SMS com confirmação (nunca envia sozinho)
            (command.contains("manda") || command.contains("envia") ||
                command.contains("mensagem")) &&
                command.contains("whatsapp") -> {
                val (who, message) = parseMessageTarget(command, "whatsapp")
                speak(PhoneControl.whatsapp(this, who, message))
            }
            (command.contains("manda") || command.contains("envia") ||
                command.contains("mensagem")) &&
                (command.contains("sms") || command.contains("mensagem de texto")) -> {
                val (who, message) = parseMessageTarget(command, "sms")
                speak(PhoneControl.sms(this, who, message))
            }
            // Ligar para contato (abre o discador, ele confirma)
            command.startsWith("liga para ") || command.startsWith("ligar para ") ||
                command.startsWith("liga pra ") || command.startsWith("ligar pra ") ||
                command == "telefone" || command == "discador" -> {
                val who = command.removePrefix("liga para ")
                    .removePrefix("ligar para ").removePrefix("liga pra ")
                    .removePrefix("ligar pra ").trim()
                speak(PhoneControl.dial(this, who))
            }
            // Alarme / despertador
            command.contains("alarme") || command.contains("despertador") -> {
                if (nums.isEmpty()) {
                    speakQuiet(PhoneControl.openAlarms(this))
                } else {
                    val hour = nums[0].toInt()
                    val minute = when {
                        command.contains("e meia") -> 30
                        nums.size > 1 -> nums[1].toInt()
                        else -> 0
                    }
                    speakQuiet(PhoneControl.setAlarm(this, hour, minute))
                }
            }
            // Câmera / foto
            command.contains("camera") || command.contains("tira uma foto") ||
                command.contains("tirar foto") ->
                speakQuiet(PhoneControl.openCamera(this))
            // Localização
            command.contains("onde eu estou") || command.contains("minha localizacao") ||
                command == "localizacao" ->
                speak(PhoneControl.whereAmI(this))
            // Armazenamento (+ bateria)
            command.contains("armazenamento") || command.contains("espaco livre") ||
                command.contains("memoria do celular") -> {
                val level = batteryLevel()
                speak(
                    "Bateria em $level%. ${PhoneControl.storageText()}, senhor."
                )
            }
            // Notificações (só se ele autorizou)
            command.contains("avisa") && command.contains("notificac") ||
                command.contains("notificac") && command.contains("na hora") -> {
                val on = !command.contains("desliga") &&
                    !command.contains("para de avisar") &&
                    !command.contains("nao avisa")
                Prefs.setNotifyInstant(this, on)
                speak(
                    if (on) {
                        if (PhoneControl.notificationAccessGranted(this))
                            "Aviso de notificação na hora ligado, senhor."
                        else "Ligado, senhor. Só falta autorizar o acesso " +
                            "a notificações: diga libera as notificações."
                    } else "Aviso de notificação desligado, senhor."
                )
            }
            command.contains("notificac") -> {
                when {
                    command.contains("permit") || command.contains("autoriz") ||
                        command.contains("libera") ->
                        speak(PhoneControl.openNotificationAccess(this))
                    !PhoneControl.notificationAccessGranted(this) ->
                        speak(
                            "Ainda não tenho acesso às suas notificações, " +
                                "senhor. Se quiser, diga: libera as " +
                                "notificações. Aí o senhor confirma na tela."
                        )
                    else -> {
                        val list = synchronized(JarvisState.notifications) {
                            JarvisState.notifications.toList()
                        }
                        speak(
                            if (list.isEmpty()) {
                                "Nenhuma notificação nova, senhor."
                            } else {
                                "Suas notificações: " +
                                    list.take(5).joinToString(". ") +
                                    ", senhor."
                            }
                        )
                    }
                }
            }
            // Abrir aplicativo pelo nome ("abre o YouTube")
            command.startsWith("abre ") || command.startsWith("abrir ") ||
                command.startsWith("abre o ") || command.startsWith("abre a ") -> {
                val app = command.removePrefix("abre ").removePrefix("abrir ")
                    .trim()
                if (app.contains("artefam")) return false // fluxo Artefam
                speakQuiet(PhoneControl.openApp(this, app))
            }
            else -> return false
        }
        return true
    }

    /** "manda whatsapp para fulano falando oi" -> (fulano, oi). */
    private fun parseMessageTarget(
        command: String, channel: String
    ): Pair<String, String> {
        var rest = command
            .replace("manda", " ").replace("envia", " ")
            .replace("mensagem de texto", " ").replace("mensagem", " ")
            .replace(channel, " ")
            .replace(Regex("\\s+"), " ").trim()
        rest = rest.removePrefix("para ").removePrefix("pra ").trim()
        val splitAt = listOf(" falando ", " dizendo ", " escrito ")
            .map { rest.indexOf(it) }.filter { it >= 0 }.minOrNull()
        return if (splitAt != null) {
            val who = rest.substring(0, splitAt).trim()
            val message = rest.substring(splitAt)
                .replaceFirst(Regex("^ (falando|dizendo|escrito) "), "")
                .trim()
            who to message
        } else {
            rest to ""
        }
    }

    /** v12: diagnóstico de segurança honesto (não é antivírus). */
    private fun securityScan() {
        val gen = taskGen.get()
        val agentId = JarvisState.startAgent("Agente Segurança: diagnóstico")
        foregroundAgentId = agentId
        thinking = true; thinkingSince = System.currentTimeMillis()
        JarvisState.mode = "PENSANDO"
        startBargeInListening()
        thread(name = "jarvis-seguranca") {
            val report = try {
                SecurityCheck.scan(this)
            } catch (_: Exception) {
                null
            }
            speakIfCurrent(
                gen, agentId,
                report?.spoken ?: "Não consegui verificar agora, senhor."
            )
        }
    }

    private fun diagnostico() {
        val level = batteryLevel()
        val mic = if (SpeechRecognizer.isRecognitionAvailable(this)) "microfone ok (${JarvisState.micEngine})" else "microfone indisponível"
        val bateria = if (level >= 0) "bateria $level%" else "bateria ilegível"
        val midia = if (mediaPaused) ", outro app tocando e a sentinela continua ouvindo" else ""
        speak("Diagnóstico concluído: $mic, cérebro online, $bateria$midia, voz natural sempre ativa (${JarvisState.voiceName}), $recognizerRestarts reinícios de escuta, senhor.", long = true)
    }

    private fun clima() {
        val gen = taskGen.get()
        val agentId = JarvisState.startAgent("Agente Voz: clima")
        foregroundAgentId = agentId
        thinking = true; thinkingSince = System.currentTimeMillis()
        JarvisState.mode = "PENSANDO"
        startBargeInListening()
        thread(name = "jarvis-clima") {
            val weather = fetchWeather()
            speakIfCurrent(gen, agentId, weather ?: "Não consegui ler o clima agora, senhor.")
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
            timerAgentIds.remove(protocolLabel)?.let {
                JarvisState.finishAgent(it, "concluída")
            }
            JarvisState.removeProtocol(protocolLabel)
            if (running) {
                speak(
                    if (isReminder) "Senhor, lembrete: $reminderText."
                    else "Senhor, o timer de $label acabou.",
                    reason = if (isReminder) "lembrete que você pediu"
                        else "timer que você pediu"
                )
            }
        }
        timerRunnables[protocolLabel]?.let { main.removeCallbacks(it) }
        timerAgentIds.remove(protocolLabel)?.let {
            JarvisState.finishAgent(it, "cancelada")
        }
        timerAgentIds[protocolLabel] = JarvisState.startAgent(protocolLabel, kind = "timer")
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
        timerAgentIds.values.forEach { JarvisState.finishAgent(it, "cancelada") }
        timerAgentIds.clear()
        JarvisState.clearProtocols()
        speak("Timers cancelados, senhor.")
    }

    // ---------- Artefam / contas locais ----------

    private fun parseNumbers(command: String): List<Double> =
        Regex("\\d+(?:[.,]\\d+)?").findAll(command)
            .mapNotNull { it.value.replace(',', '.').toDoubleOrNull() }
            .toList()

    private fun fmt(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString()
        else String.format(Locale("pt", "BR"), "%.2f", value)

    /** Área e preço de marcenaria: "artefam 2 por 3 a 500 o metro" etc. */
    private fun artefamMath(command: String) {
        val nums = parseNumbers(command)
        if (nums.size < 2) {
            speak("Me passe as medidas, senhor.")
            return
        }
        // Medidas em cm viram metros quando são grandes (> 20).
        fun meters(v: Double) = if (v > 20) v / 100.0 else v
        val area = meters(nums[0]) * meters(nums[1])
        val pricePerM2 = nums.getOrNull(2)
        if (pricePerM2 != null && pricePerM2 > 0) {
            val total = area * pricePerM2
            speak(
                "Área de ${fmt(area)} metros quadrados. " +
                    "A ${fmt(pricePerM2)} reais o metro, sai ${fmt(total)} reais, senhor."
            )
        } else {
            speak("Área de ${fmt(area)} metros quadrados, senhor.")
        }
    }

    private fun openArtefamWhatsApp() {
        try {
            val intent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://wa.me/5511961829897")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            speak("WhatsApp da Artefam aberto, senhor.")
        } catch (_: Exception) {
            speak("Não consegui abrir o WhatsApp, senhor.")
        }
    }

    /** Contas e conversões simples, sem internet. True se resolveu. */
    private fun tryLocalMath(command: String): Boolean {
        val nums = parseNumbers(command)
        // Conversões
        if (nums.size == 1) {
            val v = nums[0]
            val result: String? = when {
                command.contains("cm em metro") || command.contains("centimetros em metros") ->
                    "${fmt(v)} centímetros são ${fmt(v / 100)} metros, senhor."
                command.contains("metros em cm") || command.contains("metro em centimetro") ->
                    "${fmt(v)} metros são ${fmt(v * 100)} centímetros, senhor."
                command.contains("mm em cm") || command.contains("milimetros em centimetros") ->
                    "${fmt(v)} milímetros são ${fmt(v / 10)} centímetros, senhor."
                command.contains("polegadas em cm") || command.contains("polegada em cm") ->
                    "${fmt(v)} polegadas são ${fmt(v * 2.54)} centímetros, senhor."
                command.contains("km em milhas") ->
                    "${fmt(v)} quilômetros são ${fmt(v * 0.621)} milhas, senhor."
                command.contains("por cento de") -> null
                else -> null
            }
            if (result != null) { speak(result); return true }
        }
        // Porcentagem: "10 por cento de 200"
        if (nums.size == 2 && command.contains("por cento de")) {
            speak("${fmt(nums[0])}% de ${fmt(nums[1])} é ${fmt(nums[0] / 100 * nums[1])}, senhor.")
            return true
        }
        // Aritmética: "quanto e 12 vezes 8", "12 mais 8", "100 dividido por 4"
        if (nums.size == 2) {
            val (a, b) = nums[0] to nums[1]
            val result: Double? = when {
                command.contains(" vezes ") || command.contains(" multiplicado ") -> a * b
                command.contains(" dividido ") || command.contains(" dividido por ") ->
                    if (b != 0.0) a / b else null
                command.contains(" mais ") -> a + b
                command.contains(" menos ") -> a - b
                else -> null
            }
            if (result != null) {
                speak("${fmt(result)}, senhor.")
                return true
            }
        }
        return false
    }

    /**
     * v29 STREAMING DE FALA: pedaços da resposta chegam do cérebro
     * em fluxo e são falados em ordem; a primeira frase começa
     * enquanto o resto ainda gera, e a próxima é pré-buscada
     * enquanto a atual toca. Interromper pelo nome mata a fila.
     */
    private inner class StreamSpeech(private val taskGenAtStart: Int) {
        private val queue = java.util.concurrent.LinkedBlockingQueue<String>()
        @Volatile private var started = false
        @Volatile private var gen = -1
        private val spokenText = StringBuilder()

        fun add(chunk: String) {
            if (taskGenAtStart != taskGen.get()) return
            val clean = chunk.trim()
            if (clean.isBlank()) return
            synchronized(spokenText) {
                if (spokenText.isNotEmpty()) spokenText.append(" ")
                spokenText.append(clean)
                ownSpeechText = spokenText.toString()
                JarvisState.lastReply = spokenText.toString()
            }
            queue.put(clean)
            if (!started) {
                started = true
                start()
            }
        }

        fun finish() {
            if (started) queue.put("")
        }

        private fun start() {
            JarvisState.lastSpeechReason = "chamado pelo nome/comando"
            JarvisState.lastSpeechAt = System.currentTimeMillis()
            val selected = Prefs.selectedVoice(this@JarvisService)
            main.post {
                gen = speechGen.incrementAndGet()
                speaking = true
                speakingSince = System.currentTimeMillis()
                thinking = false
                ownAudioGraceUntil =
                    System.currentTimeMillis() + OWN_AUDIO_GRACE_MS
                JarvisState.mode = "FALANDO"
                JarvisState.voiceName = CloudVoice.labelFor(selected)
                JarvisState.voiceSource = "buscando a voz do filme..."
                updateListenStatus()
                bargeErrors = 0
                startBargeInListening()
            }
            Thread {
                // Espera a geração ser registrada na thread principal.
                var waited = 0
                while (gen < 0 && waited < 200) {
                    Thread.sleep(5); waited++
                }
                val myGen = gen
                var first = true
                var pendingFetch:
                    java.util.concurrent.FutureTask<CloudVoice.Fetched?>? = null
                var pendingChunk: String? = null
                while (true) {
                    if (myGen != speechGen.get() ||
                        taskGenAtStart != taskGen.get()
                    ) return@Thread
                    val chunk: String
                    val fetched: CloudVoice.Fetched?
                    if (pendingChunk != null) {
                        chunk = pendingChunk!!
                        fetched = try { pendingFetch?.get() }
                            catch (_: Exception) { null }
                        pendingChunk = null; pendingFetch = null
                    } else {
                        chunk = queue.take()
                        if (chunk.isEmpty()) break
                        fetched = if (selected.startsWith("device:")) null
                            else try {
                                CloudVoice.fetchWithSource(
                                    this@JarvisService, selected, chunk)
                            } catch (_: Exception) { null }
                    }
                    if (chunk.isEmpty()) break
                    if (myGen != speechGen.get()) return@Thread
                    // Pré-busca o próximo pedaço já na fila.
                    val next = queue.poll()
                    if (next != null && next.isNotEmpty() &&
                        !selected.startsWith("device:")
                    ) {
                        pendingChunk = next
                        pendingFetch =
                            java.util.concurrent.FutureTask<CloudVoice.Fetched?> {
                                try {
                                    CloudVoice.fetchWithSource(
                                        this@JarvisService, selected, next)
                                } catch (_: Exception) { null }
                            }
                        Thread(pendingFetch).apply { isDaemon = true; start() }
                    } else if (next != null && next.isEmpty()) {
                        pendingChunk = ""
                    }
                    if (first && JarvisState.lastCommandAt > 0) {
                        JarvisState.lastFirstWordMs =
                            System.currentTimeMillis() - JarvisState.lastCommandAt
                        JarvisState.lastReplyMs = JarvisState.lastFirstWordMs
                        JarvisState.lastCommandAt = 0L
                    }
                    first = false
                    if (fetched != null) {
                        JarvisState.voiceSource = fetched.source
                        try {
                            CloudVoice.playBlocking(
                                fetched.file,
                                (16_000L + chunk.length * 180L)
                                    .coerceAtMost(55_000L),
                                1f
                            )
                        } catch (_: Exception) { }
                    } else {
                        JarvisState.voiceSource =
                            "aparelho — nuvem falhou" +
                                if (CloudVoice.lastError.isNotBlank())
                                    " (${CloudVoice.lastError})" else ""
                        speakDeviceBlocking(chunk)
                    }
                    if (pendingChunk == "") break
                }
                if (myGen != speechGen.get()) return@Thread
                main.post {
                    if (myGen != speechGen.get()) return@post
                    pendingUtterances = 1
                    onSpeechFinished("jarvis-$myGen-cloud")
                }
            }.apply { isDaemon = true; start() }
        }

        private fun speakDeviceBlocking(chunk: String) {
            if (!ttsReady) return
            main.post { applyJarvisVoice() }
            val params = Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM,
                    AudioManager.STREAM_MUSIC)
            }
            tts?.speak(chunk, TextToSpeech.QUEUE_ADD, params,
                "jarvis-stream-${System.nanoTime()}")
            var waited = 0
            while (tts?.isSpeaking == true && waited < 60_000) {
                Thread.sleep(80); waited += 80
            }
        }
    }

    private fun askBrain(question: String) {
        val gen = taskGen.get()
        val agentId = JarvisState.startAgent("Agente Voz: cérebro próprio: ${question.take(40)}")
        foregroundAgentId = agentId
        thinking = true; thinkingSince = System.currentTimeMillis()
        JarvisState.mode = "PENSANDO"
        startBargeInListening()
        thread(name = "jarvis-brain") {
            val ctxParts = mutableListOf<String>()
            ctxParts.add("hora " + SimpleDateFormat("HH:mm", Locale("pt", "BR")).format(Date()))
            val lvl = batteryLevel(); if (lvl >= 0) ctxParts.add("bateria $lvl%")
            val openT = GiFunctions.openTasks(this)
            if (openT.isNotEmpty()) ctxParts.add("tarefas abertas: " +
                openT.take(4).joinToString("; ") { it.text })
            val notes = Prefs.notes(this)
            if (notes.isNotEmpty()) ctxParts.add("anotações recentes: " +
                notes.takeLast(3).joinToString("; "))
            val evolutionCtx = Evolution.contextLine(this)
            if (evolutionCtx.isNotBlank()) ctxParts.add(evolutionCtx)
            val pendGi = GiBridge.pending(this).size
            if (pendGi > 0) ctxParts.add("$pendGi pedido(s) pendente(s) para a Gi")
            val longAnswer = listOf(
                "explica", "explique", "resumo", "resuma", "detalha", "lista"
            ).any { question.contains(it) }
            // v29: cérebro em fluxo — a voz começa na primeira
            // frase enquanto o resto gera (resposta imediata).
            var stream: StreamSpeech? = null
            val answer = Brain.askStream(
                question, Prefs.facts(this), ctxParts.joinToString(". "),
                longAnswer, appContext = this
            ) { chunk ->
                if (stream == null) stream = StreamSpeech(gen)
                stream?.add(chunk)
            }
            if (stream != null) {
                stream?.finish()
                JarvisState.brainStatus = "online"
                JarvisState.finishAgent(agentId, "concluída")
                if (foregroundAgentId == agentId) foregroundAgentId = 0
            } else if (answer != null) {
                JarvisState.brainStatus = "online"
                speakIfCurrent(gen, agentId, answer)
            } else {
                // v16: nunca "cérebro ocupado" repetido. Uma frase curta
                // uma vez; se falhar de novo em seguida, silêncio e segue
                // ouvindo. Comandos locais não dependem do cérebro.
                JarvisState.brainStatus = "sem resposta agora (comandos locais ok)"
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastBrainFailSpokenAt > 90_000L) {
                    lastBrainFailSpokenAt = nowMs
                    speakIfCurrent(gen, agentId, "Não consegui agora, senhor.")
                } else {
                    JarvisState.finishAgent(agentId, "sem resposta")
                    thinking = false
                    updateMode()
                    if (running) restartListening(350)
                }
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
