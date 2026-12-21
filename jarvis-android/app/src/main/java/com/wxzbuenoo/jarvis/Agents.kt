package com.wxzbuenoo.jarvis

/**
 * Coordenador de agentes (v27) — pedido do Lucas: vários agentes
 * trabalhando AO MESMO TEMPO, igual ao El Gato fez com a IA dele,
 * pra o trabalho não ficar todo em cima de um só e demorar.
 *
 * Aqui mora só a parte pura e testável: quebrar um pedido composto
 * ("vê o clima, calcula orçamento Artefam 2 20 por 2 52 e me fala
 * uma cotação da Petrobras") em subtarefas de especialistas e
 * juntar os resultados numa resposta curta só. Quem executa em
 * paralelo (pool de threads, fila, timeout, cancelamento) é o
 * JarvisService no celular e o jarvis_server.py no notebook — os
 * dois com o mesmo comportamento, pra funcionar com ou sem servidor.
 *
 * Regras de segurança da quebra:
 * - Só quebra com 2+ partes reconhecíveis de especialistas.
 * - Frase comum com "e" não quebra ("lembra que gosto de futebol
 *   e pizza" continua um fato só; idem anotação, tarefa nova,
 *   pedido pra Gi, Pix e timer — esses nunca são compostos aqui).
 * - Ação no aparelho (lanterna, abrir app, volume...) não entra em
 *   paralelo: se aparecer, o pedido inteiro segue a rota normal.
 */
object Agents {

    enum class Kind {
        CLIMA, ARTEFAM, FINANCAS, TAREFAS, RESUMO, BATERIA, HORAS,
        DATA, MEMORIA, SEGURANCA, BUSCA, PERGUNTA
    }

    data class Subtask(val kind: Kind, val agent: String, val label: String, val command: String)

    /** Teto de agentes rodando ao mesmo tempo (o resto espera na fila). */
    const val MAX_PARALLEL = 5

    /** Timeout de cada subtarefa: estourou, entrega parcial honesto. */
    const val SUBTASK_TIMEOUT_MS = 30_000L

    private fun agentOf(kind: Kind): String = when (kind) {
        Kind.CLIMA -> "Agente Voz"
        Kind.ARTEFAM -> "Agente Artefam"
        Kind.FINANCAS -> "Agente Tarefas"
        Kind.TAREFAS, Kind.RESUMO, Kind.MEMORIA -> "Agente Tarefas"
        Kind.BATERIA, Kind.HORAS, Kind.DATA -> "Agente Celular"
        Kind.SEGURANCA -> "Agente Segurança"
        Kind.BUSCA, Kind.PERGUNTA -> "Agente Voz"
    }

    private fun labelOf(kind: Kind): String = when (kind) {
        Kind.CLIMA -> "clima"
        Kind.ARTEFAM -> "orçamento Artefam"
        Kind.FINANCAS -> "finanças"
        Kind.TAREFAS -> "tarefas"
        Kind.RESUMO -> "resumo"
        Kind.BATERIA -> "bateria"
        Kind.HORAS -> "hora"
        Kind.DATA -> "data"
        Kind.MEMORIA -> "memória"
        Kind.SEGURANCA -> "segurança"
        Kind.BUSCA -> "busca"
        Kind.PERGUNTA -> "pergunta"
    }

    private val financeWords = listOf(
        "cotacao", "tendencia", "ibovespa", "bolsa", "selic", "petrobras",
        "vale", "itau", "bradesco", "magalu", "ambev", "weg", "nubank",
        "bitcoin", "ethereum", "dolar", "acao", "acoes", "dividendo",
        "tesouro", "cdi", "fundo imobiliario", "simula", "quanto rende",
        "vai subir", "vai descer", "vai cair", "devo comprar", "devo vender"
    )

    private val phoneActionWords = listOf(
        "lanterna", "abre o", "abrir o", "abre a", "abrir a", "volume",
        "brilho", "nao perturbe", "tira foto", "camera", "liga para",
        "ligar para", "whatsapp", "bluetooth", "wifi", "wi fi"
    )

    /** Classifica um pedaço do pedido. Null = não é subtarefa clara. */
    fun classify(segment: String): Kind? {
        val s = " $segment "
        return when {
            s.contains(" clima ") || segment.contains("tempo la fora") ||
                segment.contains("vai chover") -> Kind.CLIMA
            (segment.contains("artefam") || segment.contains("orcamento")) &&
                segment.any { it.isDigit() } -> Kind.ARTEFAM
            financeWords.any { segment.contains(it) } -> Kind.FINANCAS
            segment.contains("minhas tarefas") || segment.trim() == "tarefas" ||
                segment.contains("compromissos") -> Kind.TAREFAS
            segment.contains("resumo") -> Kind.RESUMO
            segment.contains("bateria") -> Kind.BATERIA
            segment.contains("que horas") || segment.trim() == "horas" -> Kind.HORAS
            segment.contains("que dia") || segment.contains("data de hoje") -> Kind.DATA
            segment.contains("o que voce lembra") || segment.trim() == "memoria" ->
                Kind.MEMORIA
            segment.contains("virus") || segment.contains("seguranca do celular") ||
                segment.contains("diagnostico de seguranca") -> Kind.SEGURANCA
            segment.startsWith("pesquisa ") || segment.startsWith("busca ") ||
                segment.startsWith("procura ") -> Kind.BUSCA
            segment.startsWith("quem ") || segment.startsWith("o que ") ||
                segment.startsWith("qual ") || segment.startsWith("como ") ||
                segment.startsWith("onde ") || segment.startsWith("quando ") ||
                segment.startsWith("por que ") || segment.contains("me fala ") ||
                segment.contains("me conta ") -> Kind.PERGUNTA
            else -> null
        }
    }

    /**
     * Quebra o pedido composto em subtarefas, ou devolve lista vazia
     * se não for composto de verdade (aí segue a rota normal de um
     * comando só). O comando já vem normalizado (sem acento).
     */
    fun split(command: String): List<Subtask> {
        val cmd = command.trim()
        if (cmd.isBlank()) return emptyList()
        // Nunca compostos: guardar fato/anotação/tarefa, pedir pra Gi,
        // Pix, timer/lembrete e ação no aparelho seguem rota normal.
        val neverCompound = listOf(
            "lembra que", "lembre que", "anota", "anote", "nova tarefa",
            "cria tarefa", "adiciona tarefa", "pede pra gi", "pede para a gi",
            "prepara o pix", "preparar pix", "timer", "me lembra em",
            "lembrete em", "cancela", "status dos agentes",
            "quantos agentes", "manda upgrade", "evolucao", "versao"
        )
        if (neverCompound.any { cmd.startsWith(it) || cmd.contains(it) }) {
            return emptyList()
        }
        if (phoneActionWords.any { cmd.contains(it) }) return emptyList()

        // 1) Quebra pelos conectores falados.
        var segments = cmd.split(
            Regex("\\s+(?:e|depois|tambem|ai)\\s+")
        ).map { it.trim() }.filter { it.isNotBlank() }

        // 2) Dentro de cada pedaço, 2+ âncoras de especialista sem
        // conector falado ("ve o clima calcula orcamento artefam
        // 2 20 por 2 52") também quebram, no começo de cada âncora
        // (o verbo antes da âncora fica com a parte anterior).
        val anchors = listOf(
            "clima", "orcamento artefam", "artefam", "cotacao",
            "tendencia", "minhas tarefas", "resumo", "bateria",
            "que horas", "seguranca do celular"
        )
        segments = segments.flatMap { seg ->
            val rawStarts = anchors.flatMap { a ->
                Regex("\\b${Regex.escape(a)}\\b").findAll(seg)
                    .map { it.range.first to it.range.last }
            }.filter { it.first > 0 }.sortedBy { it.first }
            // Âncoras sobrepostas ("orcamento artefam" + "artefam"):
            // fica só a primeira, mais longa.
            val deduped = mutableListOf<Int>()
            var coveredUntil = -1
            for ((start, end) in rawStarts) {
                if (start > coveredUntil) {
                    deduped.add(start)
                    coveredUntil = end
                }
            }
            val starts = deduped.filter { start ->
                // Só corta onde a âncora muda o especialista, e nunca
                // separando a introdução da pergunta ("me fala uma
                // cotacao...") do assunto dela.
                val left = classify(seg.substring(0, start))
                val right = classify(seg.substring(start))
                left != null && right != null && left != right &&
                    left != Kind.PERGUNTA
            }
            if (starts.isEmpty()) listOf(seg)
            else {
                val cuts = listOf(0) + starts
                cuts.mapIndexed { i, start ->
                    val end = if (i + 1 < cuts.size) cuts[i + 1] else seg.length
                    seg.substring(start, end).trim()
                }.filter { it.isNotBlank() }
            }
        }
        if (segments.size < 2) return emptyList()

        // Pedaço sem especialista cola no anterior (ex.: "2 52" solto
        // depois do "e" continua parte do orçamento).
        val merged = mutableListOf<String>()
        for (seg in segments) {
            if (classify(seg) == null && merged.isNotEmpty()) {
                merged[merged.lastIndex] = merged.last() + " e " + seg
            } else {
                merged.add(seg)
            }
        }
        val subtasks = merged.mapNotNull { seg ->
            val kind = classify(seg) ?: return@mapNotNull null
            Subtask(kind, agentOf(kind), labelOf(kind), seg)
        }
        // Composto de verdade: 2+ subtarefas e nenhuma sobra perdida.
        if (subtasks.size < 2 || subtasks.size != merged.size) return emptyList()
        return subtasks.take(8)
    }

    /** Pergunta de versão: rota local, nunca o cérebro (ele chutou
     *  "V6" confundindo com os 6 agentes). */
    fun isVersionQuestion(command: String): Boolean {
        val c = command.trim()
        return c.contains("que versao") || c.contains("qual sua versao") ||
            c.contains("qual a versao") || c.contains("em que versao") ||
            c.contains("versao voce esta") || c.contains("versao estamos") ||
            c == "versao" || c.contains("sua versao")
    }

    /**
     * Junta os resultados numa resposta curta só, sem narrar o
     * processo. Parte que falhou entra como falha curta e honesta;
     * as outras entregam do mesmo jeito.
     */
    fun joinResults(parts: List<String>): String {
        val clean = parts.map { part ->
            part.replace(Regex("\\s+"), " ").trim()
                .removeSuffix(", senhor.").removeSuffix(" senhor.")
                .removeSuffix(".").trim()
        }.filter { it.isNotBlank() }
        if (clean.isEmpty()) return "Não consegui agora, senhor."
        val joined = clean.joinToString("; ")
        val capitalized = joined.replaceFirstChar { it.uppercase() }
        return "$capitalized, senhor."
    }
}
