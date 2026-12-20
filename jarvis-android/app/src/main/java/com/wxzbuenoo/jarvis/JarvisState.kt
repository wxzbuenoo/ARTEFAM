package com.wxzbuenoo.jarvis

import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

/**
 * Estado compartilhado entre o serviço (plantão) e o painel de controle.
 * O serviço publica aqui; a tela lê em polling curto. Simples e sem broadcast.
 */
object JarvisState {

    data class Protocol(val label: String, val endsAt: Long)

    @Volatile var mode: String = "DESLIGADO" // DESLIGADO | SENTINELA | ACORDADO | FALANDO | PENSANDO | IGNORANDO
    /** True quando outro app está tocando e a escuta está pausada (v5). */
    @Volatile var mediaPlaying: Boolean = false
    @Volatile var lastHeard: String = "—"
    @Volatile var lastReply: String = "—"
    @Volatile var micStatus: String = "ok"
    @Volatile var brainStatus: String = "online (Kilo :free)"
    @Volatile var armor: Boolean = false
    @Volatile var eco: Boolean = false

    /** Nível do microfone 0..1 (onRmsChanged), para o medidor do painel. */
    @Volatile var micLevel: Float = 0f
    @Volatile var micLevelAt: Long = 0L
    /** True enquanto ele está captando fala (onBeginningOfSpeech). */
    @Volatile var hearing: Boolean = false
    /** Texto parcial sendo ouvido agora (só quando acordado/chamado). */
    @Volatile var partialHeard: String = ""
    /** Motor de reconhecimento em uso: "no aparelho" ou "Google". */
    @Volatile var micEngine: String = "—"

    // ---------- Atualização dentro do app (v6) ----------
    @Volatile var updateStatus: String = "não verificado ainda"
    /** Nome da versão nova disponível, ou "" se nenhuma. */
    @Volatile var updateAvailable: String = ""
    /** Progresso do download 0..100, ou -1 sem download em andamento. */
    @Volatile var updateProgress: Int = -1

    /** Muda a cada alteração da fila de pedidos para a Gi (v7). */
    @Volatile var giQueueVersion: Int = 0
    @Volatile var giStatus: String = "fila local pronta; envio automático desligado"

    val log: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val protocols: MutableList<Protocol> = Collections.synchronizedList(mutableListOf())

    fun addLog(entry: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale("pt", "BR")).format(Date())
        synchronized(log) {
            log.add(0, "$time  $entry")
            while (log.size > 14) log.removeAt(log.size - 1)
        }
    }

    fun addProtocol(label: String, endsAt: Long) {
        synchronized(protocols) { protocols.add(Protocol(label, endsAt)) }
    }

    fun removeProtocol(label: String) {
        synchronized(protocols) { protocols.removeAll { it.label == label } }
    }

    fun clearProtocols() {
        synchronized(protocols) { protocols.clear() }
    }
}
