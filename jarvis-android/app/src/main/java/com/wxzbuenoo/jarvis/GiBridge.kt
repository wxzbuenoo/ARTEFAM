package com.wxzbuenoo.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Ponte JARVIS <-> Gi (etapa 1, v7).
 *
 * Realidade honesta: hoje NÃO existe uma API pública da Muse/Gi para um
 * aplicativo de celular mandar pedidos e receber respostas sozinho. Então
 * esta etapa constrói a parte que dá para fazer de verdade e com segurança:
 *
 * 1. Fila local de pedidos no aparelho (pendente / enviado / respondido),
 *    criada por voz: "JARVIS, pede pra Gi ..." — nada sai do celular
 *    sozinho.
 * 2. Envio manual assistido: o painel (ou o comando "envia pra Gi") abre
 *    a tela de compartilhar do Android com o pedido pronto; o Lucas escolhe
 *    o aplicativo da Gi e confirma. É ele quem envia, sempre.
 * 3. Resposta colada no painel: a resposta da Gi é guardada no pedido e o
 *    JARVIS fala ela. Fecha o ciclo hoje, sem conta nova nem custo.
 * 4. Mecanismo de envio automático PRONTO, mas DESLIGADO por padrão: um
 *    endereço HTTPS configurável (endpoint) que, se o Lucas aprovar e
 *    preencher no painel, recebe os pedidos por POST JSON e devolve as
 *    respostas por GET. Protocolo simples documentado no README.
 *    Sem endereço aprovado, nenhum dado sai do aparelho por aqui.
 *
 * Nunca guardar senha/credencial do Lucas neste mecanismo. Se um dia o
 * endpoint precisar de chave, ela é dele, fica só no aparelho e nunca vai
 * para o repositório.
 */
object GiBridge {

    data class Request(
        val id: String,
        val text: String,
        var status: String, // pendente | enviado | respondido
        val createdAt: Long,
        var reply: String = ""
    )

    private const val KEY_QUEUE = "gi_queue"

    fun queue(ctx: Context): MutableList<Request> {
        val raw = ctx.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
            .getString(KEY_QUEUE, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Request(
                    id = o.optString("id"),
                    text = o.optString("text"),
                    status = o.optString("status", "pendente"),
                    createdAt = o.optLong("createdAt"),
                    reply = o.optString("reply")
                )
            }.filter { it.text.isNotBlank() }.toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun save(ctx: Context, list: List<Request>) {
        val arr = JSONArray()
        list.takeLast(30).forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("text", r.text)
                    .put("status", r.status)
                    .put("createdAt", r.createdAt)
                    .put("reply", r.reply)
            )
        }
        ctx.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
            .edit().putString(KEY_QUEUE, arr.toString()).apply()
        JarvisState.giQueueVersion++
    }

    fun add(ctx: Context, text: String): Request {
        val req = Request(
            id = "gi-" + System.currentTimeMillis().toString(36),
            text = text.trim(),
            status = "pendente",
            createdAt = System.currentTimeMillis()
        )
        val list = queue(ctx)
        list.add(req)
        save(ctx, list)
        return req
    }

    fun pending(ctx: Context): List<Request> =
        queue(ctx).filter { it.status == "pendente" }

    fun awaiting(ctx: Context): List<Request> =
        queue(ctx).filter { it.status == "enviado" }

    fun lastAnswered(ctx: Context): Request? =
        queue(ctx).lastOrNull { it.status == "respondido" && it.reply.isNotBlank() }

    /** Marca os pendentes como enviados (depois do compartilhar/POST). */
    fun markSent(ctx: Context, ids: Collection<String>) {
        val list = queue(ctx)
        list.forEach { if (it.id in ids && it.status == "pendente") it.status = "enviado" }
        save(ctx, list)
    }

    /** Guarda a resposta no pedido aguardando mais antigo (ou no último). */
    fun setReply(ctx: Context, reply: String): Request? {
        val list = queue(ctx)
        val target = list.firstOrNull { it.status == "enviado" }
            ?: list.firstOrNull { it.status == "pendente" }
            ?: list.lastOrNull()
            ?: return null
        target.reply = reply.trim()
        target.status = "respondido"
        save(ctx, list)
        return target
    }

    fun clearAnswered(ctx: Context): Int {
        val list = queue(ctx)
        val before = list.size
        list.removeAll { it.status == "respondido" }
        save(ctx, list)
        return before - list.size
    }

    /** Texto pronto para compartilhar com a Gi no aplicativo dela. */
    fun shareText(requests: List<Request>): String =
        requests.joinToString("\n") { "Gi, pedido pelo JARVIS: ${it.text}" }

    // ---------- Endpoint opcional (desligado por padrão) ----------

    fun endpointEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
            .getBoolean("gi_endpoint_enabled", false)

    fun setEndpointEnabled(ctx: Context, value: Boolean) =
        ctx.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("gi_endpoint_enabled", value).apply()

    fun endpointUrl(ctx: Context): String =
        ctx.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
            .getString("gi_endpoint_url", "") ?: ""

    fun setEndpointUrl(ctx: Context, url: String) =
        ctx.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
            .edit().putString("gi_endpoint_url", url.trim()).apply()

    /**
     * Envia os pendentes ao endpoint aprovado (POST JSON por pedido) e,
     * se a resposta trouxer {"reply": "..."}, já guarda como respondido.
     * Só roda com o interruptor ligado E endereço HTTPS preenchido.
     * Callback na thread chamadora? Não: chamado de volta em thread de
     * fundo — quem chama posta para a principal se precisar.
     */
    fun sendPendingToEndpoint(ctx: Context, done: (sent: Int, error: String?) -> Unit) {
        val url = endpointUrl(ctx)
        if (!endpointEnabled(ctx) || !url.startsWith("https://")) {
            done(0, "desligado")
            return
        }
        val pend = pending(ctx)
        if (pend.isEmpty()) {
            done(0, null)
            return
        }
        thread {
            var sent = 0
            var error: String? = null
            for (req in pend) {
                try {
                    val conn = URL(url).openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 12000
                    conn.readTimeout = 20000
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    val body = JSONObject()
                        .put("id", req.id)
                        .put("text", req.text)
                        .put("createdAt", req.createdAt)
                        .put("source", "jarvis-android")
                        .toString()
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val resp = try {
                        (if (code in 200..299) conn.inputStream else conn.errorStream)
                            ?.bufferedReader()?.readText().orEmpty()
                    } catch (_: Exception) { "" }
                    conn.disconnect()
                    if (code in 200..299) {
                        sent++
                        markSent(ctx, listOf(req.id))
                        val reply = try {
                            JSONObject(resp).optString("reply")
                        } catch (_: Exception) { "" }
                        if (reply.isNotBlank()) {
                            val list = queue(ctx)
                            list.firstOrNull { it.id == req.id }?.let {
                                it.reply = reply
                                it.status = "respondido"
                            }
                            save(ctx, list)
                        }
                    } else {
                        error = "HTTP $code"
                    }
                } catch (e: Exception) {
                    error = e.message ?: "erro de rede"
                }
            }
            done(sent, error)
        }
    }

    /**
     * Pergunta ao endpoint se há respostas para os pedidos enviados:
     * GET <endpoint>?ids=id1,id2 -> {"responses":[{"id":"...","reply":"..."}]}
     * (aceita também uma lista JSON direta no mesmo formato).
     */
    fun checkEndpointReplies(ctx: Context, done: (answered: Int, error: String?) -> Unit) {
        val url = endpointUrl(ctx)
        if (!endpointEnabled(ctx) || !url.startsWith("https://")) {
            done(0, "desligado")
            return
        }
        val waiting = awaiting(ctx)
        if (waiting.isEmpty()) {
            done(0, null)
            return
        }
        thread {
            try {
                val sep = if (url.contains("?")) "&" else "?"
                val full = url + sep + "ids=" + waiting.joinToString(",") { it.id }
                val conn = URL(full).openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 12000
                conn.readTimeout = 20000
                val code = conn.responseCode
                val resp = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText().orEmpty()
                conn.disconnect()
                if (code !in 200..299) {
                    done(0, "HTTP $code")
                    return@thread
                }
                val arr = try {
                    JSONObject(resp).optJSONArray("responses") ?: JSONArray(resp)
                } catch (_: Exception) {
                    JSONArray()
                }
                val list = queue(ctx)
                var answered = 0
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val reply = o.optString("reply")
                    if (reply.isBlank()) continue
                    list.firstOrNull { it.id == o.optString("id") }?.let {
                        it.reply = reply
                        it.status = "respondido"
                        answered++
                    }
                }
                if (answered > 0) save(ctx, list)
                done(answered, null)
            } catch (e: Exception) {
                done(0, e.message ?: "erro de rede")
            }
        }
    }
}
