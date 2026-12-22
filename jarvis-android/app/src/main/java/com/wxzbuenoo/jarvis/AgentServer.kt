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

    /** v28 velocidade: memória curta do servidor pra não esperar
     *  falha em série — falhou agora há pouco, nuvem vai direto. */
    @Volatile var lastOkAt: Long = 0L
    @Volatile var lastFailAt: Long = 0L
    @Volatile var lastMs: Long = 0L

    fun recentlyFailed(): Boolean =
        lastFailAt > lastOkAt && System.currentTimeMillis() - lastFailAt < 60_000L

    fun configured(ctx: Context): Boolean =
        Prefs.serverUrl(ctx).isNotBlank() && Prefs.serverToken(ctx).isNotBlank()

    /** Pergunta ao servidor do agente. Bloqueante: fora da thread principal. */
    fun ask(ctx: Context, text: String, context: String): String? {
        if (!configured(ctx)) return null
        val startedAt = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        val result = try {
            val base = Prefs.serverUrl(ctx).trimEnd('/')
            conn = (URL("$base/ask").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2_500
                readTimeout = 12_000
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
            if (conn.responseCode !in 200..299) null
            else {
                val resp = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
                JSONObject(resp).optString("reply").trim().takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
        // v28: sem disconnect() — conexão reaproveitada (keep-alive)
        // deixa a próxima pergunta mais rápida.
        lastMs = System.currentTimeMillis() - startedAt
        if (result != null) lastOkAt = System.currentTimeMillis()
        else lastFailAt = System.currentTimeMillis()
        return result
    }

    /**
     * v29 STREAMING: POST /ask-stream devolve NDJSON linha a linha
     * ({"chunk":...} ... {"done":true,"reply":...}). Cada pedaço
     * vai pro onChunk assim que chega — a voz começa na primeira
     * frase enquanto o resto ainda gera. Devolve a resposta
     * completa, o parcial já falado se cair no meio, ou null se
     * nada chegou. Bloqueante: fora da thread principal.
     */
    fun askStream(
        ctx: Context, text: String, context: String,
        onChunk: (String) -> Unit
    ): String? {
        if (!configured(ctx)) return null
        val startedAt = System.currentTimeMillis()
        val full = StringBuilder()
        var gotChunk = false
        val result = try {
            val base = Prefs.serverUrl(ctx).trimEnd('/')
            val conn = (URL("$base/ask-stream").openConnection()
                as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2_500
                readTimeout = 15_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer " + Prefs.serverToken(ctx))
            }
            val body = JSONObject()
                .put("text", text).put("context", context)
                .put("source", "jarvis-android").toString()
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) null
            else {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) continue
                        val obj = try { JSONObject(line) } catch (_: Exception) { continue }
                        val chunk = obj.optString("chunk")
                        if (chunk.isNotBlank()) {
                            gotChunk = true
                            if (full.isNotEmpty() && !full.endsWith(" ")) full.append(" ")
                            full.append(chunk.trim())
                            onChunk(chunk)
                        }
                        if (obj.optBoolean("done")) {
                            val reply = obj.optString("reply").trim()
                            if (reply.isNotBlank() && full.isEmpty()) full.append(reply)
                        }
                    }
                }
                full.toString().trim().takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            full.toString().trim().takeIf { gotChunk && it.isNotBlank() }
        }
        lastMs = System.currentTimeMillis() - startedAt
        if (result != null) lastOkAt = System.currentTimeMillis()
        else lastFailAt = System.currentTimeMillis()
        return result
    }

    /**
     * v28 VOZ PELO SERVIDOR: o notebook gera o áudio Antônio
     * (POST /voz) e o celular só toca — se o serviço de voz estiver
     * bloqueando o celular/VPN, a voz neural chega mesmo assim.
     * Devolve os bytes do mp3 ou null. Bloqueante.
     */
    fun fetchVoice(ctx: Context, text: String, perfil: String = "filme"): ByteArray? {
        if (!configured(ctx) || recentlyFailed()) return null
        return try {
            val base = Prefs.serverUrl(ctx).trimEnd('/')
            val conn = (URL("$base/voz").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2_000
                readTimeout = 6_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer " + Prefs.serverToken(ctx))
            }
            val body = JSONObject().put("text", text).put("perfil", perfil).toString()
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) null
            else conn.inputStream.use { it.readBytes() }
                .takeIf { it.size > 1000 }
        } catch (_: Exception) {
            null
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

    /** v30: salva o perfil de voz no servidor (vale pro PC também).
     *  Bloqueante: fora da thread principal. */
    fun setVoiceProfile(ctx: Context, perfil: String): Boolean {
        if (!configured(ctx)) return false
        return try {
            val base = Prefs.serverUrl(ctx).trimEnd('/')
            val conn = (URL("$base/voz-perfil").openConnection()
                as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2_000
                readTimeout = 4_000
                doOutput = true
                setRequestProperty("Content-Type",
                    "application/json; charset=utf-8")
                setRequestProperty("Authorization",
                    "Bearer " + Prefs.serverToken(ctx))
            }
            val body = JSONObject().put("perfil", perfil).toString()
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            conn.responseCode in 200..299
        } catch (_: Exception) {
            false
        }
    }

    /** v30: perfil de voz salvo no servidor (troca feita no PC
     *  chega no celular). Bloqueante: fora da thread principal. */
    fun serverVoiceProfile(ctx: Context): String? {
        if (Prefs.serverUrl(ctx).isBlank()) return null
        return try {
            val base = Prefs.serverUrl(ctx).trimEnd('/')
            val conn = (URL("$base/health").openConnection()
                as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3_000
                readTimeout = 5_000
            }
            if (conn.responseCode !in 200..299) null
            else JSONObject(
                conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
            ).optString("voz_perfil").ifBlank { null }
        } catch (_: Exception) {
            null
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
