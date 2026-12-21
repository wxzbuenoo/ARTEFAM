package com.wxzbuenoo.jarvis

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cliente do servidor do agente JARVIS (super IA, v21).
 *
 * Arquitetura nova: o cérebro/memória/ferramentas moram FORA do celular,
 * no servidor do agente (server/jarvis_server.py, roda no PC de casa ou
 * onde o Lucas quiser). O app é boca/ouvido fino: wake word, escuta,
 * voz neural, painel limpo e comandos locais do celular.
 *
 * Canal autenticado: endereço + token que só o Lucas sabe, guardados
 * só no aparelho (nunca no repositório, nunca no APK). Sem servidor
 * configurado, o app usa o cérebro na nuvem direto (Brain.kt) com o
 * mesmo conhecimento — nada quebra e nenhum pedido é publicado.
 */
object AgentServer {

    fun configured(ctx: Context): Boolean =
        Prefs.serverUrl(ctx).isNotBlank() && Prefs.serverToken(ctx).isNotBlank()

    /** Pergunta ao servidor do agente. Bloqueante: fora da thread principal. */
    fun ask(ctx: Context, text: String, context: String): String? {
        if (!configured(ctx)) return null
        var conn: HttpURLConnection? = null
        return try {
            val base = Prefs.serverUrl(ctx).trimEnd('/')
            conn = (URL("$base/ask").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4_000
                readTimeout = 25_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer " + Prefs.serverToken(ctx))
            }
            val body = JSONObject()
                .put("text", text)
                .put("context", context)
                .put("source", "jarvis-android")
                .toString()
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null
            val resp = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
            JSONObject(resp).optString("reply").trim().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * v27: agentes trabalhando no servidor agora (nomes), ou null se
     * o servidor não responder. Bloqueante: fora da thread principal.
     */
    fun serverAgents(ctx: Context): List<String>? {
        if (!configured(ctx)) return null
        var conn: HttpURLConnection? = null
        return try {
            val base = Prefs.serverUrl(ctx).trimEnd('/')
            conn = (URL("$base/agents").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3_000
                readTimeout = 5_000
                setRequestProperty("Authorization", "Bearer " + Prefs.serverToken(ctx))
            }
            if (conn.responseCode !in 200..299) return null
            val resp = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
            val arr = JSONObject(resp).optJSONArray("running") ?: return emptyList()
            List(arr.length()) { i ->
                val o = arr.optJSONObject(i)
                o?.optString("agent").orEmpty() +
                    if (o != null && o.optString("label").isNotBlank())
                        ": " + o.optString("label") else ""
            }.filter { it.isNotBlank() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** v27: cancela os agentes no servidor também. Bloqueante. */
    fun cancelServerAgents(ctx: Context): Boolean {
        if (!configured(ctx)) return false
        var conn: HttpURLConnection? = null
        return try {
            val base = Prefs.serverUrl(ctx).trimEnd('/')
            conn = (URL("$base/cancel-agents").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 3_000
                readTimeout = 5_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer " + Prefs.serverToken(ctx))
            }
            conn.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
            conn.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    /** O servidor está de pé? Bloqueante: fora da thread principal. */
    fun health(ctx: Context): Boolean {
        if (Prefs.serverUrl(ctx).isBlank()) return false
        var conn: HttpURLConnection? = null
        return try {
            val base = Prefs.serverUrl(ctx).trimEnd('/')
            conn = (URL("$base/health").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3_000
                readTimeout = 5_000
            }
            conn.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }
}
