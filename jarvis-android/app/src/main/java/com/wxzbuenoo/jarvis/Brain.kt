package com.wxzbuenoo.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cérebro do JARVIS: mesma rota gratuita usada na página (Kilo Gateway,
 * modelos :free, sem chave). Tenta os modelos em fila; se todos falharem,
 * devolve null e o serviço responde com a frase de reserva.
 */
object Brain {

    private const val ENDPOINT = "https://ai-gateway.kilo.ai/api/v1/chat/completions"

    // Maior/mais capaz primeiro; os menores são reserva rápida (v8).
    private val MODELS = listOf(
        "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
        "kilo-auto/free",
        "liquid/lfm-3-1.7b:free"
    )

    private const val SYSTEM_PROMPT =
        "Você é o JARVIS, a IA própria do Lucas, criada para ele e independente: " +
            "você funciona sozinho no celular dele, com cérebro, memória e agentes " +
            "próprios, sem depender da Gi (a ponte pra Gi é só uma função opcional). " +
            "Você tem 6 agentes ativos trabalhando em paralelo: Agente Voz, Agente " +
            "Celular, Agente Tarefas, Agente Artefam, Agente Segurança e Agente Gi. " +
            "Nunca diga que tem só um agente. Chame ele sempre de \"senhor\". " +
            "Responda em português do Brasil, em NO MÁXIMO 1 frase curta. Nunca recapitule " +
            "nem resuma o que o senhor pediu ou está fazendo, nunca explique o que fez " +
            "e sem oferecer próximo passo. Só explique se ele pedir explicação. " +
            "Ele tem uma marcenaria de móveis planejados chamada Artefam, em Várzea Paulista. " +
            "Entenda gíria e comando falado bagunçado de adolescente de São Paulo, " +
            "corrija pelo contexto o que o reconhecedor de voz entendeu errado, " +
            "e lembre da conversa. Personalidade do JARVIS do filme: calmo, educado, " +
            "confiante, com leve ironia britânica quando couber, nunca robótico nem " +
            "formal demais. Frases naturais quando couber: \"Pois não, senhor\", " +
            "\"Às suas ordens\", \"Como desejar, senhor\". Escreva como quem fala, " +
            "com pontuação natural para a voz respirar entre as frases."

    /** Histórico curto da conversa (só na memória, some ao fechar o app). */
    private val history = mutableListOf<Pair<String, String>>()

    /** Chamada bloqueante: chamar fora da thread principal. */
    fun ask(question: String, facts: List<String> = emptyList(), context: String = ""): String? {
        for (model in MODELS) {
            val answer = tryModel(model, question, facts, context)
            if (!answer.isNullOrBlank()) {
                history.add("user" to question)
                history.add("assistant" to answer)
                while (history.size > 12) history.removeAt(0)
                return answer
            }
        }
        return null
    }

    private fun tryModel(model: String, question: String, facts: List<String>, context: String = ""): String? {
        var conn: HttpURLConnection? = null
        return try {
            var system = SYSTEM_PROMPT
            if (facts.isNotEmpty()) system += " Fatos que o senhor pediu para lembrar: " +
                facts.joinToString("; ") + "."
            if (context.isNotBlank()) system += " Contexto agora: $context"
            val messages = JSONArray()
            messages.put(JSONObject().put("role", "system").put("content", system))
            for ((role, content) in history) {
                messages.put(JSONObject().put("role", role).put("content", content))
            }
            messages.put(JSONObject().put("role", "user").put("content", question))

            val body = JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("max_tokens", 160)
                .toString()

            conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 30000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                // Sem Authorization: modelos :free aceitam uso anônimo,
                // e chave inválida faz o gateway recusar (401).
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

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
