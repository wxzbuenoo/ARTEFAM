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
        // v21: servidor do agente primeiro (cérebro fora do celular,
        // canal autenticado). Sem servidor ou sem resposta, cai para
        // a rota direta na nuvem abaixo — nunca fica mudo por isso.
        if (appContext != null) {
            val fromServer = AgentServer.ask(appContext, question, context)
            if (!fromServer.isNullOrBlank()) {
                val spoken = shorten(fromServer, longAnswer)
                if (spoken.isNotBlank()) {
                    synchronized(lock) {
                        history.add("user" to question)
                        history.add("assistant" to spoken)
                        while (history.size > 6) history.removeAt(0)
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
        for (model in ordered) {
            val answer = tryModel(model, question, facts, context)
            if (answer.isNullOrBlank()) {
                synchronized(lock) { failedAt[model.id] = System.currentTimeMillis() }
            }
            if (!answer.isNullOrBlank()) {
                val spoken = shorten(answer, longAnswer)
                if (spoken.isBlank()) continue
                synchronized(lock) {
                    lastModel = model.id
                    history.add("user" to question)
                    history.add("assistant" to spoken)
                    while (history.size > 6) history.removeAt(0)
                }
                return spoken
            }
        }
        return null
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
                .put("max_tokens", 320)
            model.extra?.let { extra ->
                val keys = extra.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    body.put(k, extra.opt(k))
                }
            }

            conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5_000
                readTimeout = 15_000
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
        } finally {
            conn?.disconnect()
        }
    }
}
