package com.wxzbuenoo.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cérebro próprio do JARVIS (Kilo Gateway, modelos :free, sem chave).
 *
 * v16 — causa do "cérebro ocupado" encontrada e corrigida: os modelos
 * são de RACIOCÍNIO e gastavam o limite de tokens (160) pensando, sem
 * sobrar texto de resposta (content vazio, finish_reason=length).
 * Todos os modelos da fila falhavam do mesmo jeito e o app respondia
 * "cérebro ocupado" toda hora. Correção testada no endpoint:
 *  - Nemotron com reasoning.effort="none" responde completo em ~1s;
 *  - Liquid com enable_thinking=false como reserva;
 *  - max_tokens maior (o corte de tamanho é feito aqui, na fala);
 *  - timeout curto e troca automática de modelo;
 *  - resposta cortada para no máximo 1 frase curta (salvo explicação
 *    pedida), para ele não falar demais.
 * Comandos locais nunca passam por aqui.
 */
object Brain {

    private const val ENDPOINT = "https://ai-gateway.kilo.ai/api/v1/chat/completions"

    private data class ModelCfg(val id: String, val extra: JSONObject?)

    // Ordem testada em 20/12/2026 contra o endpoint real.
    private val MODELS = listOf(
        ModelCfg(
            "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
            JSONObject().put("reasoning", JSONObject().put("effort", "none"))
        ),
        ModelCfg(
            "liquid/lfm-3-1.7b:free",
            JSONObject().put(
                "chat_template_kwargs",
                JSONObject().put("enable_thinking", false)
            )
        ),
        ModelCfg("kilo-auto/free", null)
    )

    // v21 super IA: mesmo conhecimento do servidor do agente
    // (server/jarvis_server.py), para a rota direta na nuvem responder
    // igual quando o servidor dele não está configurado/alcançável.
    private const val SYSTEM_PROMPT =
        "Você é o JARVIS, super IA própria do Lucas, com uma equipe de 6 agentes " +
            "(Voz, Celular, Tarefas, Artefam, Segurança e Gi) que trabalham em paralelo " +
            "quando o pedido tem várias partes; nunca diga que tem só um agente e nunca " +
            "invente agente trabalhando sem o status dizer. " +
            "Skills: memória, tarefas, lembretes, orçamento Artefam, resumo, busca, " +
            "segurança do celular, controle do celular e ponte com a Gi. " +
            "Negócio dele: Artefam Móveis Planejados, móveis sob medida (cozinhas, quartos, " +
            "guarda-roupas, escritórios, closets), atende Jundiaí e região. Rotina: escola em " +
            "Várzea Paulista, post da Artefam 1x por dia à noite, investe 10% de cada Pix na " +
            "LIG Liquidez e R$10 por mês. Nunca invente preço, medida ou compromisso; " +
            "dinheiro e mensagem a terceiros só com autorização dele. " +
            "Finanças: ninguém prevê a bolsa; nunca prometa previsão nem recomende comprar " +
            "ou vender ativo específico, nem day trade; ele é menor, Conta Kids com o " +
            "responsável. Cotação, tendência passada, risco, conceitos e simulação de " +
            "aportes são o caminho seguro. " +
            "Autoevolução: você aprende hábitos, atalhos e preferências dele com o uso e " +
            "propõe melhorias, mas nunca reescreve seu próprio código, nunca muda " +
            "permissões e só aplica mudança grande com o sim dele. " +
            "Chame ele de \"senhor\". Responda em português do Brasil em NO MÁXIMO 1 frase " +
            "curta, direto ao ponto. Nunca recapitule o pedido, nunca resuma o que ele está " +
            "fazendo, nunca explique o que fez, sem oferecer próximo passo. Só explique se " +
            "ele pedir explicação. Personalidade do JARVIS do filme: calmo, educado, " +
            "confiante, leve ironia britânica quando couber."

    private val history = mutableListOf<Pair<String, String>>()
    // v27: agentes em paralelo chamam o cérebro ao mesmo tempo.
    private val lock = Any()

    @Volatile var lastModel: String = ""

    // v28 velocidade: cache curto de respostas repetidas (pergunta
    // igual em até 10 min responde na hora, sem rede). Nunca pra
    // coisa que muda (hora, clima, cotação, notícia...).
    private val answerCache = mutableMapOf<String, Pair<Long, String>>()
    private fun cacheable(question: String): Boolean {
        val q = question.lowercase()
        return listOf("hora", "hoje", "agora", "clima", "tempo",
            "cotacao", "cotação", "preco", "preço", "noticia",
            "notícia", "amanha", "amanhã", "ontem", "data")
            .none { q.contains(it) }
    }

    // v19: processamento melhor — tenta primeiro o modelo que
    // respondeu por último e pula por 60s quem acabou de falhar,
    // em vez de bater no modelo quebrado a cada pergunta.
    private val failedAt = mutableMapOf<String, Long>()

    /**
     * Chamada bloqueante: chamar fora da thread principal.
     * longAnswer=true só quando ele pede explicação/resumo.
     */
    fun ask(
        question: String,
        facts: List<String> = emptyList(),
        context: String = "",
        longAnswer: Boolean = false,
        appContext: android.content.Context? = null
    ): String? {
        // v28: cache primeiro (resposta repetida = instantânea).
        if (cacheable(question)) {
            synchronized(lock) {
                val hit = answerCache[question.trim().lowercase()]
                if (hit != null &&
                    System.currentTimeMillis() - hit.first < 600_000L
                ) return hit.second
            }
        }
        // v21: servidor do agente primeiro (cérebro fora do celular,
        // canal autenticado). v28: se ele falhou agora há pouco,
        // não espera falhar de novo em série — nuvem direto.
        if (appContext != null && !AgentServer.recentlyFailed()) {
            val fromServer = AgentServer.ask(appContext, question, context)
            if (!fromServer.isNullOrBlank()) {
                val spoken = shorten(fromServer, longAnswer)
                if (spoken.isNotBlank()) {
                    synchronized(lock) {
                        history.add("user" to question)
                        history.add("assistant" to spoken)
                        while (history.size > 6) history.removeAt(0)
                        if (cacheable(question)) answerCache[
                            question.trim().lowercase()] =
                            System.currentTimeMillis() to spoken
                    }
                    return spoken
                }
            }
        }
        val now = System.currentTimeMillis()
        val ordered = synchronized(lock) {
            MODELS.sortedByDescending { it.id == lastModel }
                .filter { now - (failedAt[it.id] ?: 0L) > 60_000L }
                .ifEmpty { MODELS }
        }
        // v28 VELOCIDADE: os dois primeiros modelos correm em
        // PARALELO e o primeiro que responder ganha (antes era um
        // depois do outro — modelo lento segurava tudo). O terceiro
        // só entra se os dois falharem.
        val racers = ordered.take(2)
        val winner = raceModels(racers, question, facts, context)
        val rest = if (winner == null) ordered.drop(2) else emptyList()
        for ((model, answer) in listOfNotNull(winner) +
            rest.map { it to tryModel(it, question, facts, context) }) {
            if (answer.isNullOrBlank()) {
                synchronized(lock) { failedAt[model.id] = System.currentTimeMillis() }
                continue
            }
            val spoken = shorten(answer, longAnswer)
            if (spoken.isBlank()) continue
            synchronized(lock) {
                lastModel = model.id
                history.add("user" to question)
                history.add("assistant" to spoken)
                while (history.size > 6) history.removeAt(0)
                if (cacheable(question)) answerCache[
                    question.trim().lowercase()] =
                    System.currentTimeMillis() to spoken
            }
            return spoken
        }
        return null
    }

    /** Corre modelos em paralelo; devolve o primeiro que responder. */
    private fun raceModels(
        models: List<ModelCfg>, question: String,
        facts: List<String>, context: String
    ): Pair<ModelCfg, String>? {
        if (models.isEmpty()) return null
        if (models.size == 1) {
            val a = tryModel(models[0], question, facts, context)
            return if (a.isNullOrBlank()) null else models[0] to a
        }
        // Corrida ESCALONADA: o segundo modelo só entra se o
        // primeiro passar de 1,2s (medido 21/12: os dois ao mesmo
        // tempo dobram a carga e o gateway gratuito responde 429).
        val done = java.util.concurrent.LinkedBlockingQueue<Pair<ModelCfg, String?>>()
        fun launch(model: ModelCfg) {
            Thread {
                done.put(model to tryModel(model, question, facts, context))
            }.apply { isDaemon = true; start() }
        }
        launch(models[0])
        var launched = 1
        var remaining = 1
        val deadline = System.currentTimeMillis() + 12_000L
        val staggerAt = System.currentTimeMillis() + 1_200L
        while (remaining > 0) {
            val now = System.currentTimeMillis()
            if (launched < models.size && now >= staggerAt) {
                launch(models[launched++]); remaining++
                continue
            }
            val waitUntil = if (launched < models.size) staggerAt else deadline
            val wait = waitUntil - now
            if (wait <= 0) {
                if (launched < models.size) continue
                break
            }
            val item = done.poll(wait, java.util.concurrent.TimeUnit.MILLISECONDS)
                ?: continue
            remaining--
            if (!item.second.isNullOrBlank()) return item.first to item.second!!
            synchronized(lock) { failedAt[item.first.id] = System.currentTimeMillis() }
            // Primeiro falhou rápido: lança o próximo já, sem esperar.
            if (launched < models.size) {
                launch(models[launched++]); remaining++
            }
        }
        return null
    }

    /**
     * v29 STREAMING: recebe o texto em fluxo e solta pedaços
     * faláveis assim que fecham (frase completa, ou cláusula longa
     * com vírgula), pra voz começar na primeira frase enquanto o
     * resto ainda gera. Respeita o teto de frases da resposta.
     */
    class ChunkEmitter(
        private val maxSentences: Int,
        private val onChunk: (String) -> Unit
    ) {
        private val buffer = StringBuilder()
        private var sentencesDone = 0
        var emittedAny = false
            private set
        val full = StringBuilder()

        fun feed(delta: String) {
            if (delta.isEmpty() || sentencesDone >= maxSentences) return
            buffer.append(delta)
            drain(final = false)
        }

        fun finish() {
            if (sentencesDone < maxSentences) drain(final = true)
        }

        private fun emit(chunk: String) {
            val clean = chunk.replace(Regex("\\s+"), " ").trim()
            if (clean.isBlank()) return
            emittedAny = true
            if (full.isNotEmpty()) full.append(" ")
            full.append(clean)
            onChunk(clean)
        }

        private fun drain(final: Boolean) {
            while (sentencesDone < maxSentences) {
                val text = buffer.toString()
                // Frase fechada (. ! ?) com tamanho mínimo.
                var cut = -1
                var sentenceEnd = false
                for (i in text.indices) {
                    val c = text[i]
                    if ((c == '.' || c == '!' || c == '?') &&
                        i + 1 >= 18 &&
                        (i == text.lastIndex || text[i + 1] == ' ')
                    ) { cut = i + 1; sentenceEnd = true; break }
                    if ((c == ',' || c == ';' || c == ':') && i + 1 >= 42) {
                        cut = i + 1; break
                    }
                }
                if (cut < 0 && text.length >= 95) {
                    val space = text.lastIndexOf(' ', 95)
                    if (space >= 40) cut = space
                }
                if (cut < 0) {
                    if (final && text.isNotBlank()) {
                        emit(text); buffer.setLength(0); sentencesDone++
                    }
                    return
                }
                // Não solta cláusula se o resto ainda pode virar a
                // mesma frase curta — só com fluxo de verdade.
                if (!sentenceEnd && !final && text.length - cut < 12) return
                emit(text.substring(0, cut))
                buffer.delete(0, cut)
                if (sentenceEnd) sentencesDone++
            }
        }
    }

    /**
     * v29 STREAMING de verdade: cérebro em fluxo, voz começa na
     * primeira frase. Servidor do notebook primeiro (NDJSON),
     * nuvem direta depois (SSE do Kilo). Se nada fluir, cai no
     * ask() normal. Devolve a resposta completa (ou o parcial já
     * falado); onChunk só é chamado com pedaço falável.
     */
    fun askStream(
        question: String,
        facts: List<String> = emptyList(),
        context: String = "",
        longAnswer: Boolean = false,
        appContext: android.content.Context? = null,
        onChunk: (String) -> Unit
    ): String? {
        if (cacheable(question)) {
            synchronized(lock) {
                val hit = answerCache[question.trim().lowercase()]
                if (hit != null &&
                    System.currentTimeMillis() - hit.first < 600_000L
                ) return hit.second
            }
        }
        val emitter = ChunkEmitter(if (longAnswer) 3 else 1, onChunk)
        var answer: String? = null
        if (appContext != null && !AgentServer.recentlyFailed() &&
            AgentServer.configured(appContext)
        ) {
            answer = AgentServer.askStream(appContext, question, context) { chunk ->
                emitter.feed(chunk + " ")
            }
            if (answer != null) emitter.finish()
        }
        if (answer == null && !emitter.emittedAny) {
            val now = System.currentTimeMillis()
            val ordered = synchronized(lock) {
                MODELS.sortedByDescending { it.id == lastModel }
                    .filter { now - (failedAt[it.id] ?: 0L) > 60_000L }
                    .ifEmpty { MODELS }
            }
            for (model in ordered.take(2)) {
                val streamed = tryModelStream(model, question, facts, context) { delta ->
                    emitter.feed(delta)
                }
                if (streamed != null) {
                    emitter.finish()
                    answer = emitter.full.toString().ifBlank { shorten(streamed, longAnswer) }
                    synchronized(lock) { lastModel = model.id }
                    break
                }
                if (emitter.emittedAny) {
                    emitter.finish()
                    answer = emitter.full.toString()
                    break
                }
                synchronized(lock) { failedAt[model.id] = System.currentTimeMillis() }
            }
        }
        if (answer == null && !emitter.emittedAny) {
            // Nada fluiu: caminho normal (corrida de modelos).
            return ask(question, facts, context, longAnswer, appContext)
        }
        val spoken = answer?.let { shorten(it, longAnswer) }
            ?.takeIf { it.isNotBlank() } ?: emitter.full.toString()
        if (spoken.isBlank()) return null
        synchronized(lock) {
            history.add("user" to question)
            history.add("assistant" to spoken)
            while (history.size > 6) history.removeAt(0)
            if (cacheable(question)) answerCache[
                question.trim().lowercase()] =
                System.currentTimeMillis() to spoken
        }
        return spoken
    }

    /** Um modelo em fluxo (SSE). Null se nada chegou. */
    private fun tryModelStream(
        model: ModelCfg, question: String,
        facts: List<String>, context: String,
        onDelta: (String) -> Unit
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            var system = SYSTEM_PROMPT
            if (facts.isNotEmpty()) system += " Fatos para lembrar: " +
                facts.joinToString("; ") + "."
            if (context.isNotBlank()) system += " Contexto: $context"
            val messages = JSONArray()
            messages.put(JSONObject().put("role", "system").put("content", system))
            val historyCopy = synchronized(lock) { history.toList() }
            for ((role, content) in historyCopy) {
                messages.put(JSONObject().put("role", role).put("content", content))
            }
            messages.put(JSONObject().put("role", "user").put("content", question))
            val body = JSONObject()
                .put("model", model.id)
                .put("messages", messages)
                .put("max_tokens", 180)
                .put("stream", true)
            model.extra?.let { extra ->
                val keys = extra.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    body.put(k, extra.opt(k))
                }
            }
            conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4_000
                readTimeout = 6_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "text/event-stream")
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null
            val full = StringBuilder()
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val delta = try {
                        JSONObject(data).optJSONArray("choices")
                            ?.optJSONObject(0)?.optJSONObject("delta")
                            ?.opt("content")
                    } catch (_: Exception) { null }
                    val text = when (delta) {
                        is String -> delta
                        is JSONArray -> {
                            val sb = StringBuilder()
                            for (i in 0 until delta.length()) {
                                sb.append(delta.optJSONObject(i)?.optString("text").orEmpty())
                            }
                            sb.toString()
                        }
                        else -> ""
                    }
                    if (text.isNotEmpty()) {
                        full.append(text)
                        onDelta(text)
                    }
                }
            }
            full.toString().trim().takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    /** Corta para 1 frase curta; explicação pedida pode ter até 3. */
    private fun shorten(text: String, longAnswer: Boolean): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
            .removePrefix("\"").removeSuffix("\"")
        val sentences = clean.split(Regex("(?<=[.!?])\\s+"))
            .map { it.trim() }.filter { it.isNotBlank() }
        val maxSentences = if (longAnswer) 3 else 1
        val maxChars = if (longAnswer) 420 else 200
        var out = sentences.take(maxSentences).joinToString(" ")
        if (out.length > maxChars) {
            out = out.substring(0, maxChars).substringBeforeLast(" ").trim()
            if (!out.endsWith(".") && !out.endsWith("!") && !out.endsWith("?")) out += "."
        }
        return out
    }

    private fun tryModel(
        model: ModelCfg, question: String,
        facts: List<String>, context: String
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            var system = SYSTEM_PROMPT
            if (facts.isNotEmpty()) system += " Fatos para lembrar: " +
                facts.joinToString("; ") + "."
            if (context.isNotBlank()) system += " Contexto: $context"
            val messages = JSONArray()
            messages.put(JSONObject().put("role", "system").put("content", system))
            val historyCopy = synchronized(lock) { history.toList() }
            for ((role, content) in historyCopy) {
                messages.put(JSONObject().put("role", role).put("content", content))
            }
            messages.put(JSONObject().put("role", "user").put("content", question))

            val body = JSONObject()
                .put("model", model.id)
                .put("messages", messages)
                // v16: teto maior para o raciocínio não comer a resposta;
                // quem limita o tamanho falado é o shorten() acima.
                .put("max_tokens", 180)
            model.extra?.let { extra ->
                val keys = extra.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    body.put(k, extra.opt(k))
                }
            }

            conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4_000
                readTimeout = 10_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null

            val text = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
                .use { it.readText() }
            val content = JSONObject(text)
                .optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.opt("content")

            when (content) {
                is String -> content.trim()
                is JSONArray -> {
                    val sb = StringBuilder()
                    for (i in 0 until content.length()) {
                        sb.append(content.optJSONObject(i)?.optString("text").orEmpty())
                    }
                    sb.toString().trim()
                }
                else -> null
            }?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
        // v28: sem disconnect() — keep-alive reaproveita a conexão
        // TLS e a próxima pergunta sai mais rápido.
    }
}
