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
    /** v33: qual microfone tá em uso (celular ou fone). */
    @Volatile var micDevice: String = "microfone do celular"

    // ---------- Recuperação automática da escuta (v13) ----------
    /** Estado simples em pt-BR para o painel: Ouvindo / Pausado porque
     *  outro app toca / Microfone sem permissão / Reiniciando escuta... */
    @Volatile var listenStatus: String = "Desligado"
    /** Último erro do microfone em linguagem simples ("" = nenhum). */
    @Volatile var lastError: String = ""
    /** False quando a permissão de microfone está faltando. */
    @Volatile var micPermissionOk: Boolean = true
    /** True enquanto o watchdog está tentando religar a escuta. */
    @Volatile var recovering: Boolean = false
    /** v27: desde quando a escuta está de pé e quantas vezes religou. */
    @Volatile var listenSince: Long = 0L
    @Volatile var listenRelights: Int = 0
    /** v28: tempo da última resposta (fim da fala dele -> JARVIS
     *  começando a falar), pra revisão completa mostrar a melhora. */
    @Volatile var lastReplyMs: Long = 0L
    @Volatile var lastCommandAt: Long = 0L
    /** v29: tempo até a PRIMEIRA palavra falada (streaming) e o
     *  motivo da última fala, pra revisão completa diagnosticar
     *  "falou sem eu chamar": chamado pelo nome, timer/lembrete,
     *  notificação, resumo da manhã, proativo, evolução. */
    @Volatile var lastFirstWordMs: Long = 0L
    @Volatile var lastSpeechReason: String = "ainda não falou nesta sessão"
    @Volatile var lastSpeechAt: Long = 0L
    /** v28: última captação de verdade (texto ouvido) e quando. */
    @Volatile var lastCaptureAt: Long = 0L

    // ---------- Voz JARVIS natural, sempre ativa (v10) ----------
    /** Nome da voz do TTS escolhida e em uso agora. */
    @Volatile var voiceName: String = "ainda não escolhida (ligue o plantão)"
    /** Explicação simples da qualidade da voz, para o painel. */
    @Volatile var voiceNote: String = "A voz natural fica sempre ativa."
    /** True se o aparelho só tem voz compacta/robótica em português. */
    @Volatile var voiceCompact: Boolean = false
    @Volatile var voiceSource: String = "nuvem neural (padrão)"
    /** v18: escuta leve da bateria inteligente ativa agora. */
    @Volatile var lightListening: Boolean = false

    /** v32: consumo medido na hora (comando "quanto você tá
     *  gastando de memória"), linha curta pro painel. */
    @Volatile var usageLine: String = ""
    @Volatile var usageAt: Long = 0L

    /** v25: autoevolução — uma linha curta para o painel limpo. */
    @Volatile var evolutionLine: String = "Evolução ligada · aprendendo com você"

    // ---------- Atualização dentro do app (v6) ----------
    @Volatile var updateStatus: String = "não verificado ainda"
    /** Nome da versão nova disponível, ou "" se nenhuma. */
    @Volatile var updateAvailable: String = ""
    /** Progresso do download 0..100, ou -1 sem download em andamento. */
    @Volatile var updateProgress: Int = -1

    /** Muda a cada alteração da fila de pedidos para a Gi (v7). */
    @Volatile var giQueueVersion: Int = 0
    @Volatile var giStatus: String = "fila local pronta; envio automático desligado"

    // ---------- Notificações (v10, só com autorização do Lucas) ----------
    @Volatile var notificationsAllowed: Boolean = false
    /** v31: acessibilidade opcional ligada pelo Lucas. */
    @Volatile var accessibilityOn: Boolean = false
    val notifications: MutableList<String> =
        Collections.synchronizedList(mutableListOf())

    /** v17: fila de avisos instantâneos (app, título) para o serviço
     *  falar na hora. Só nome do app/quem mandou — nunca o conteúdo,
     *  nunca responder sozinho. */
    val instantQueue: MutableList<Pair<String, String>> =
        Collections.synchronizedList(mutableListOf())

    fun queueInstant(app: String, title: String) {
        synchronized(instantQueue) {
            if (instantQueue.any { it.first == app && it.second == title }) return
            instantQueue.add(app to title)
            while (instantQueue.size > 6) instantQueue.removeAt(0)
        }
    }

    fun drainInstant(): List<Pair<String, String>> =
        synchronized(instantQueue) {
            val out = instantQueue.toList(); instantQueue.clear(); out
        }

    fun addNotification(entry: String) {
        synchronized(notifications) {
            if (notifications.firstOrNull() == entry) return
            notifications.add(0, entry)
            while (notifications.size > 10) notifications.removeAt(notifications.size - 1)
        }
    }

    // ---------- Agentes nomeados, sempre ativos (v15) ----------
    /** Os agentes próprios do JARVIS: todos ativos por padrão, em
     *  paralelo. A ponte pra Gi é só o Agente Gi — uma função opcional
     *  entre outras, não o centro: o JARVIS é a IA própria do Lucas. */
    data class NamedAgent(val name: String, val role: String)
    val namedAgents: List<NamedAgent> = listOf(
        NamedAgent("Agente Voz", "escuta, fala e conversa"),
        NamedAgent("Agente Celular", "lanterna, apps, volume e o aparelho"),
        NamedAgent("Agente Tarefas", "tarefas, timers, lembretes e resumo"),
        NamedAgent("Agente Artefam", "medidas, contas e orçamentos"),
        NamedAgent("Agente Segurança", "diagnóstico e apps suspeitos"),
        NamedAgent("Agente Gi", "ponte opcional com a Gi, só quando pedir")
    )
    fun namedAgentsLine(): String =
        namedAgents.joinToString(" · ") { it.name.removePrefix("Agente ") }
    fun namedAgentsSpeech(): String =
        "Tenho ${namedAgents.size} agentes na equipe, senhor: " +
            namedAgents.joinToString(", ") { it.name } + "."

    // ---------- Agentes / tarefas em paralelo (v13, de verdade na v27) ----------
    /**
     * Uma tarefa de um agente interno, com estado de verdade:
     * "na fila" -> "rodando" -> "concluída"/"falhou"/"cancelada".
     * kind "trabalho" é o que o coordenador v27 roda em paralelo e o
     * que "cancela os agentes" cancela; "timer" é protocolo/lembrete
     * e NÃO morre no cancelamento de agentes.
     */
    data class AgentTask(
        val id: Int, val name: String, var status: String,
        val startedAt: Long, var endedAt: Long = 0L,
        val kind: String = "trabalho"
    )
    val agents: MutableList<AgentTask> =
        Collections.synchronizedList(mutableListOf())
    private var nextAgentId = 1

    @Synchronized
    fun startAgent(
        name: String, status: String = "rodando", kind: String = "trabalho"
    ): Int {
        val id = nextAgentId++
        synchronized(agents) {
            agents.add(0, AgentTask(id, name, status, System.currentTimeMillis(), kind = kind))
            // Mantém as recentes; concluídas antigas saem da lista.
            while (agents.size > 16) agents.removeAt(agents.size - 1)
        }
        return id
    }

    fun setAgentStatus(id: Int, status: String) {
        synchronized(agents) {
            agents.firstOrNull { it.id == id }?.let {
                if (it.status == "na fila" || it.status == "rodando") {
                    it.status = status
                }
            }
        }
    }

    fun finishAgent(id: Int, status: String = "concluída") {
        synchronized(agents) {
            agents.firstOrNull { it.id == id }?.let {
                if (it.status == "rodando" || it.status == "na fila") {
                    it.status = status
                    it.endedAt = System.currentTimeMillis()
                }
            }
        }
    }

    fun agentsSnapshot(): List<AgentTask> =
        synchronized(agents) { agents.toList() }

    /** Agentes de trabalho rodando agora (verdade, sem inventar). */
    fun runningWorkAgents(): List<AgentTask> = agentsSnapshot()
        .filter { it.kind == "trabalho" && it.status == "rodando" }

    fun queuedWorkAgents(): List<AgentTask> = agentsSnapshot()
        .filter { it.kind == "trabalho" && it.status == "na fila" }

    /** Cancela só o trabalho em fila/rodando. Devolve quantos eram. */
    fun cancelWorkAgents(): Int {
        var count = 0
        synchronized(agents) {
            agents.forEach {
                if (it.kind == "trabalho" &&
                    (it.status == "rodando" || it.status == "na fila")
                ) {
                    it.status = "cancelada"
                    it.endedAt = System.currentTimeMillis()
                    count++
                }
            }
        }
        return count
    }

    /** Uma linha simples pro painel limpo: quantos e quais. */
    fun agentsLine(): String {
        val running = runningWorkAgents()
        val queued = queuedWorkAgents()
        if (running.isEmpty() && queued.isEmpty()) return ""
        val names = running.joinToString(" · ") {
            it.name.substringBefore(":").removePrefix("Agente ")
        }
        val base = if (running.size == 1) "1 agente trabalhando: $names"
            else "${running.size} agentes trabalhando: $names"
        return if (queued.isEmpty()) base
            else "$base · ${queued.size} na fila"
    }

    /** Status falado, só com a verdade do registro. */
    fun agentsStatusSpeech(): String {
        val running = runningWorkAgents()
        val queued = queuedWorkAgents()
        val recent = agentsSnapshot()
            .filter { it.kind == "trabalho" && it.endedAt > 0 }
            .take(3)
        val parts = mutableListOf<String>()
        parts.add(
            if (running.isEmpty()) "Nenhum agente trabalhando agora, senhor"
            else "${running.size} agente(s) trabalhando agora: " +
                running.joinToString(", ") { it.name }
        )
        if (queued.isNotEmpty()) {
            parts.add("${queued.size} na fila: " +
                queued.joinToString(", ") { it.name })
        }
        if (recent.isNotEmpty()) {
            parts.add("últimas: " + recent.joinToString(", ") {
                "${it.name} (${it.status})"
            })
        }
        return parts.joinToString(". ") + "."
    }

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
