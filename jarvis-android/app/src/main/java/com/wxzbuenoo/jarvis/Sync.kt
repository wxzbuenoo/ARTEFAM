package com.wxzbuenoo.jarvis

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * v33 SINCRONIZAÇÃO — trocar de celular sem perder nada (pedido do
 * Lucas: "teria como eu usar ele em outro celular sem perder nada?"
 * + "Sim" pra sincronizar os ajustes).
 *
 * O cérebro/memória já morava no servidor do notebook. O que ainda
 * era só do aparelho sobe pra lá e desce ao conectar num celular
 * novo com endereço+chave:
 *  - perfil de voz e ajustes de voz;
 *  - apelidos de contato ("minha mãe é ...");
 *  - calibração do microfone e sensibilidade do chamado;
 *  - preferências (modos, proativo, palmas, bloqueio Vivo, resumo
 *    da manhã, bateria, autoevolução);
 *  - comandos aprendidos (atalhos, estilo, preferências faladas,
 *    hábitos, fila de upgrades);
 *  - fatos, anotações, tarefas, registro de dinheiro/Pix, Artefam
 *    (preço do m², orçamentos guardados).
 *
 * NUNCA sincroniza: senha, código, token do servidor, endereço do
 * servidor, endpoint da Gi — segredo fica só no aparelho (e o
 * servidor também recusa chave que pareça segredo). Permissões do
 * Android (microfone, notificações, contatos...) são do aparelho
 * novo: ele pede uma vez lá, não tem como transferir.
 *
 * Quem mexeu por último manda: cada envio carrega updated_at e o
 * servidor só aceita mais novo. Celular novo (nunca sincronizou)
 * BAIXA o que está no servidor em vez de empurrar os padrões por
 * cima. Backup automático no servidor antes de qualquer troca, e
 * "restaurar backup" por voz com confirmação.
 */
object Sync {

    private const val META = "jarvis_sync_meta"

    private fun meta(ctx: Context) =
        ctx.getSharedPreferences(META, Context.MODE_PRIVATE)

    // Arquivo de prefs -> chaves que sincronizam (prefixo com *).
    private val WHITELIST: Map<String, List<String>> = mapOf(
        "jarvis_prefs" to listOf(
            "facts", "notes", "voice_rate", "voice_pitch",
            "selected_voice", "armor", "eco", "silence_beep",
            "ignore_other_apps", "notify_instant", "clap_wake",
            "vivo_block", "proactive", "boot_start", "listen_mode",
            "only_my_voice", "wake_threshold", "mic_calibrated_peak",
            "headset_mic",
            "morning_enabled", "morning_hour", "morning_minute",
            "smart_battery", "auto_evolution", "update_auto_check",
            "update_auto_download", "gi_tasks", "gi_money",
            "gi_punct_index", "alias_*"
        ),
        "jarvis_evolution" to listOf(
            "enabled", "stats", "learnings", "aliases", "style",
            "preferences", "corrections", "total", "upgrade_queue"
        ),
        "jarvis_artefam" to listOf("price_m2", "quotes", "last_text")
    )

    private fun allowed(file: String, key: String): Boolean {
        val rules = WHITELIST[file] ?: return false
        if (key.contains("token") || key.contains("senha") ||
            key.contains("password") || key.contains("secret") ||
            key.contains("codigo") || key.contains("endpoint")
        ) return false
        return rules.any { rule ->
            if (rule.endsWith("*")) key.startsWith(rule.dropLast(1))
            else key == rule
        }
    }

    /** Ajustes atuais do aparelho, com tipo preservado. */
    fun collect(ctx: Context): JSONObject {
        val out = JSONObject()
        for (file in WHITELIST.keys) {
            val prefs = ctx.getSharedPreferences(file, Context.MODE_PRIVATE)
            val entries = JSONObject()
            for ((key, value) in prefs.all) {
                if (!allowed(file, key) || value == null) continue
                val typed = when (value) {
                    is String -> JSONObject().put("t", "s").put("v", value)
                    is Boolean -> JSONObject().put("t", "b").put("v", value)
                    is Int -> JSONObject().put("t", "i").put("v", value)
                    is Long -> JSONObject().put("t", "l").put("v", value)
                    is Float -> JSONObject().put("t", "f")
                        .put("v", value.toDouble())
                    is Set<*> -> JSONObject().put("t", "set")
                        .put("v", JSONArray(value.map { it.toString() }))
                    else -> null
                }
                if (typed != null) entries.put(key, typed)
            }
            if (entries.length() > 0) out.put(file, entries)
        }
        return out
    }

    /** Aplica ajustes vindos do servidor. Devolve quantos entraram. */
    fun apply(ctx: Context, settings: JSONObject): Int {
        var applied = 0
        for (file in WHITELIST.keys) {
            val entries = settings.optJSONObject(file) ?: continue
            val editor = ctx.getSharedPreferences(file, Context.MODE_PRIVATE)
                .edit()
            val keys = entries.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!allowed(file, key)) continue
                val typed = entries.optJSONObject(key) ?: continue
                when (typed.optString("t")) {
                    "s" -> editor.putString(key, typed.optString("v"))
                    "b" -> editor.putBoolean(key, typed.optBoolean("v"))
                    "i" -> editor.putInt(key, typed.optInt("v"))
                    "l" -> editor.putLong(key, typed.optLong("v"))
                    "f" -> editor.putFloat(
                        key, typed.optDouble("v").toFloat())
                    "set" -> {
                        val arr = typed.optJSONArray("v") ?: JSONArray()
                        editor.putStringSet(
                            key,
                            (0 until arr.length())
                                .map { arr.optString(it) }.toSet())
                    }
                    else -> continue
                }
                applied++
            }
            editor.apply()
        }
        if (applied > 0) {
            JarvisState.armor = Prefs.armor(ctx)
            JarvisState.eco = Prefs.eco(ctx)
            JarvisState.voiceName =
                CloudVoice.labelFor(Prefs.selectedVoice(ctx))
            Evolution.refreshState(ctx)
        }
        return applied
    }

    private fun hash(settings: JSONObject): String =
        MessageDigest.getInstance("SHA-256")
            .digest(settings.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun request(
        ctx: Context, method: String, path: String, body: JSONObject?
    ): JSONObject? {
        if (!AgentServer.configured(ctx)) return null
        var conn: HttpURLConnection? = null
        return try {
            val base = Prefs.serverUrl(ctx).trimEnd('/')
            conn = (URL("$base$path").openConnection()
                as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 3_000
                readTimeout = 8_000
                setRequestProperty(
                    "Authorization", "Bearer " + Prefs.serverToken(ctx))
                if (body != null) {
                    doOutput = true
                    setRequestProperty(
                        "Content-Type", "application/json; charset=utf-8")
                }
            }
            if (body != null) {
                conn.outputStream.use {
                    it.write(body.toString().toByteArray(Charsets.UTF_8))
                }
            }
            if (conn.responseCode !in 200..299) null
            else JSONObject(
                conn.inputStream.bufferedReader(Charsets.UTF_8).readText())
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Sincroniza nos dois sentidos. Bloqueante: fora da thread
     * principal. Devolve fala curta do que aconteceu, ou null se
     * não deu (sem servidor/sem rede — nada quebra).
     */
    fun syncNow(ctx: Context): String? {
        val remote = request(ctx, "GET", "/sync", null) ?: return null
        val remoteSync = remote.optJSONObject("sync") ?: JSONObject()
        val remoteAt = remoteSync.optLong("updated_at", 0L)
        val remoteSettings = remoteSync.optJSONObject("settings")
            ?: JSONObject()
        val m = meta(ctx)
        val initialized = m.getBoolean("initialized", false)
        val seenAt = m.getLong("server_seen_at", 0L)
        val local = collect(ctx)
        val localHash = hash(local)
        val lastHash = m.getString("last_hash", "") ?: ""

        // Celular novo ou servidor mais novo que o último visto:
        // baixa e aplica (nunca empurra padrão por cima do dele).
        if (remoteSettings.length() > 0 &&
            (!initialized || remoteAt > seenAt)
        ) {
            val applied = apply(ctx, remoteSettings)
            val afterHash = hash(collect(ctx))
            m.edit().putBoolean("initialized", true)
                .putLong("server_seen_at", remoteAt)
                .putString("last_hash", afterHash).apply()
            JarvisState.addLog(
                "Sincronização: $applied ajuste(s) baixado(s) do servidor")
            return if (initialized) null
            else "Ajustes restaurados do servidor, senhor: voz, " +
                "apelidos, calibração e aprendizados de volta."
        }

        // Nada mudou aqui desde o último envio: nada a fazer.
        if (initialized && localHash == lastHash) return null

        val now = System.currentTimeMillis()
        val resp = request(
            ctx, "POST", "/sync",
            JSONObject().put("settings", local)
                .put("updated_at", now)
                .put("device", Build.MODEL ?: "celular")
        ) ?: return null
        val stored = resp.optJSONObject("sync") ?: JSONObject()
        val storedAt = stored.optLong("updated_at", now)
        if (storedAt != now) {
            // Servidor tinha algo mais novo (outro aparelho mexeu):
            // aplica o dele em vez de brigar.
            stored.optJSONObject("settings")?.let { apply(ctx, it) }
            m.edit().putBoolean("initialized", true)
                .putLong("server_seen_at", storedAt)
                .putString("last_hash", hash(collect(ctx))).apply()
            return null
        }
        m.edit().putBoolean("initialized", true)
            .putLong("server_seen_at", now)
            .putString("last_hash", localHash).apply()
        JarvisState.addLog("Sincronização: ajustes enviados ao servidor")
        return null
    }

    /** "fazer backup": foto completa no servidor. Bloqueante. */
    fun backupNow(ctx: Context): String {
        // Sobe os ajustes antes da foto, pra foto ser a de agora.
        syncNow(ctx)
        val resp = request(ctx, "POST", "/backup", JSONObject())
            ?: return "Não alcancei o servidor pra fazer o backup, senhor."
        return "Backup feito no servidor, senhor: memória, ajustes, " +
            "apelidos, calibração e aprendizados guardados."
    }

    /** "restaurar backup" já confirmado por ele. Bloqueante. */
    fun restoreNow(ctx: Context): String {
        val resp = request(ctx, "POST", "/restore", JSONObject())
            ?: return "Não alcancei o servidor, ou ainda não há " +
                "backup pra restaurar, senhor."
        val sync = resp.optJSONObject("sync") ?: JSONObject()
        val settings = sync.optJSONObject("settings") ?: JSONObject()
        val applied = apply(ctx, settings)
        meta(ctx).edit().putBoolean("initialized", true)
            .putLong("server_seen_at", sync.optLong("updated_at", 0L))
            .putString("last_hash", hash(collect(ctx))).apply()
        return "Backup restaurado, senhor: $applied ajuste(s) de " +
            "volta, e a memória do servidor também. " +
            "Permissões do Android continuam as deste aparelho."
    }

    /** Linha curta pro "revisão completa"/status. */
    fun statusLine(ctx: Context): String {
        val m = meta(ctx)
        return if (!AgentServer.configured(ctx)) {
            "sincronização sem servidor configurado"
        } else if (m.getBoolean("initialized", false)) {
            "ajustes sincronizados com o servidor"
        } else {
            "sincronização ainda não feita neste aparelho"
        }
    }
}
