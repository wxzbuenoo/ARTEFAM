package com.wxzbuenoo.jarvis

import android.content.Context
import org.json.JSONArray

/**
 * Preferências e memória permanente do JARVIS, salvas no aparelho
 * (SharedPreferences): fatos, anotações, voz, tema e plantão no boot.
 */
object Prefs {

    private const val NAME = "jarvis_prefs"

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    // ---------- Fatos e anotações ----------

    fun facts(ctx: Context): List<String> = readList(ctx, "facts")
    fun notes(ctx: Context): List<String> = readList(ctx, "notes")

    fun addFact(ctx: Context, fact: String) {
        val list = facts(ctx).toMutableList()
        if (list.none { it.equals(fact, ignoreCase = true) }) list.add(fact)
        writeList(ctx, "facts", list.takeLast(60))
    }

    fun addNote(ctx: Context, note: String) {
        val list = notes(ctx).toMutableList()
        list.add(note)
        writeList(ctx, "notes", list.takeLast(60))
    }

    /** Remove fatos que contenham o termo. Devolve quantos saíram. */
    fun forgetFacts(ctx: Context, term: String): Int {
        val list = facts(ctx).toMutableList()
        val before = list.size
        list.removeAll { it.lowercase().contains(term.lowercase()) }
        writeList(ctx, "facts", list)
        return before - list.size
    }

    fun clearNotes(ctx: Context) = writeList(ctx, "notes", emptyList())

    private fun readList(ctx: Context, key: String): List<String> {
        val raw = prefs(ctx).getString(key, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeList(ctx: Context, key: String, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs(ctx).edit().putString(key, arr.toString()).apply()
    }

    // ---------- Voz ----------

    fun voiceRate(ctx: Context): Float = prefs(ctx).getFloat("voice_rate", 1.0f)
    fun voicePitch(ctx: Context): Float = prefs(ctx).getFloat("voice_pitch", 0.85f)

    fun setVoice(ctx: Context, rate: Float, pitch: Float) {
        prefs(ctx).edit()
            .putFloat("voice_rate", rate.coerceIn(0.6f, 1.6f))
            .putFloat("voice_pitch", pitch.coerceIn(0.5f, 1.5f))
            .apply()
    }

    /**
     * Voz JARVIS natural (v9/v10): personalidade do filme, sem voz
     * robótica. Na v10 o Lucas pediu ela SEMPRE ativa: não depende de
     * ativar, e se estava desligada volta a ligar e fica. Por isso esta
     * leitura força ligada e qualquer tentativa de desligar é ignorada.
     */
    fun jarvisVoice(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (!p.getBoolean("jarvis_voice", false) ||
            !p.getBoolean("jarvis_voice_v10", false)
        ) {
            p.edit().putBoolean("jarvis_voice", true)
                .putBoolean("jarvis_voice_v9", true)
                .putBoolean("jarvis_voice_v10", true).apply()
        }
        return true
    }
    fun setJarvisVoice(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("jarvis_voice", true).apply()

    /**
     * v11: voz escolhida pelo Lucas no seletor do painel
     * ("cloud:antonio", "cloud:google", "device:<nome>"...).
     * Salva e reaplicada sempre, em toda fala.
     */
    fun selectedVoice(ctx: Context): String {
        val p = prefs(ctx)
        // v14: ao atualizar, a voz neural do filme (Antônio) vira o
        // padrão sempre ativa — quem ficou preso na voz robótica do
        // aparelho sai dela. Depois ele pode trocar no seletor.
        // v22: voz JARVIS real sempre — quem ficou preso numa voz
        // antiga do seletor (Google/aparelho/feminina) volta para o
        // Antônio neural, sem seletor para confundir.
        // v26: Antônio neural sempre, sem seletor. Quem ficou preso
        // em voz do aparelho/Google de versão antiga volta pra ele.
        // v30: voz parecida com a do JARVIS do filme (Antônio grave)
        // vira a voz sempre, sem seletor.
        if (!p.getBoolean("voice_v30_filme", false)) {
            p.edit().putBoolean("voice_v30_filme", true)
                .putBoolean("voice_v26_antonio", true)
                .putBoolean("voice_v22_jarvis", true)
                .putBoolean("voice_v14_neural", true)
                .putString("selected_voice", CloudVoice.DEFAULT_VOICE).apply()
            return CloudVoice.DEFAULT_VOICE
        }
        if (!p.getBoolean("voice_v26_antonio", false)) {
            p.edit().putBoolean("voice_v26_antonio", true)
                .putBoolean("voice_v22_jarvis", true)
                .putBoolean("voice_v14_neural", true)
                .putString("selected_voice", CloudVoice.DEFAULT_VOICE).apply()
            return CloudVoice.DEFAULT_VOICE
        }
        if (!p.getBoolean("voice_v22_jarvis", false)) {
            p.edit().putBoolean("voice_v22_jarvis", true)
                .putBoolean("voice_v14_neural", true)
                .putString("selected_voice", CloudVoice.DEFAULT_VOICE).apply()
            return CloudVoice.DEFAULT_VOICE
        }
        val saved = p.getString("selected_voice", CloudVoice.DEFAULT_VOICE)
            ?: CloudVoice.DEFAULT_VOICE
        // v13: voz removida do seletor (não existia no serviço).
        return if (saved == "cloud:thalita") CloudVoice.DEFAULT_VOICE else saved
    }

    fun setSelectedVoice(ctx: Context, id: String) =
        prefs(ctx).edit().putString("selected_voice", id).apply()

    // ---------- Tema / modos ----------

    fun armor(ctx: Context): Boolean = prefs(ctx).getBoolean("armor", false)
    fun setArmor(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("armor", value).apply()

    fun eco(ctx: Context): Boolean = prefs(ctx).getBoolean("eco", false)
    fun setEco(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("eco", value).apply()

    // ---------- Silenciar apito do reconhecedor ----------

    /** Ligado por padrão: muta os streams do beep durante o plantão. */
    fun silenceBeep(ctx: Context): Boolean = prefs(ctx).getBoolean("silence_beep", true)
    fun setSilenceBeep(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("silence_beep", value).apply()

    /**
     * Streams que o app mutou (para restaurar mesmo se o serviço for morto
     * sem onDestroy: na próxima abertura do app, se o plantão não estiver
     * rodando, esses streams são desmutados).
     */
    fun mutedStreams(ctx: Context): Set<Int> =
        prefs(ctx).getStringSet("muted_streams", emptySet())
            ?.mapNotNull { it.toIntOrNull() }?.toSet() ?: emptySet()

    fun setMutedStreams(ctx: Context, streams: Set<Int>) =
        prefs(ctx).edit()
            .putStringSet("muted_streams", streams.map { it.toString() }.toSet())
            .apply()

    // ---------- Ignorar outros aplicativos (v5) ----------

    /**
     * Ligado por padrão: quando outro app está tocando áudio/vídeo
     * (YouTube, música, jogo), o JARVIS pausa a escuta para não ouvir o
     * vídeo, e volta sozinho quando o som para.
     */
    fun ignoreOtherApps(ctx: Context): Boolean =
        prefs(ctx).getBoolean("ignore_other_apps", true)
    fun setIgnoreOtherApps(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("ignore_other_apps", value).apply()

    // ---------- Modo proativo com limites (v13) ----------

    /**
     * Ligado por padrão a pedido do Lucas: a partir do que ELE anotou
     * no app (tarefas/compromissos), o JARVIS avisa antes, lembra de
     * bateria baixa/tarefa vencendo/pedido pra Gi parado e agenda
     * lembrete antecipado sozinho (reversível). Alarme ele só sugere
     * e pergunta — nunca gasta, nunca manda mensagem a terceiros,
     * nunca mexe em conta. Agenda do celular só com autorização dele
     * (não lida nesta versão).
     */
    /** v17: avisar notificação na hora (só funciona com o acesso a
     *  notificações autorizado pelo Lucas nas configurações). */
    fun notifyInstant(ctx: Context): Boolean =
        prefs(ctx).getBoolean("notify_instant", true)
    fun setNotifyInstant(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("notify_instant", value).apply()

    /** v27: acordar com duas palmas (extra, além do nome).
     *  DESLIGADO por padrão: barulho da casa pode disparar sem querer
     *  no aparelho dele; liga por voz "liga as palmas". */
    fun clapWake(ctx: Context): Boolean = prefs(ctx).getBoolean("clap_wake", false)
    fun setClapWake(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("clap_wake", value).apply()

    /** v27: bloqueio de ligações da Vivo/telemarketing. Ligado por
     *  padrão; só age depois do papel de triagem autorizado. */
    fun vivoBlock(ctx: Context): Boolean = prefs(ctx).getBoolean("vivo_block", true)
    fun setVivoBlock(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("vivo_block", value).apply()
    fun vivoBlockedCount(ctx: Context): Int =
        prefs(ctx).getInt("vivo_blocked_count", 0)
    fun vivoBlockedLastAt(ctx: Context): Long =
        prefs(ctx).getLong("vivo_blocked_last_at", 0L)
    fun vivoBlockedLastLabel(ctx: Context): String =
        prefs(ctx).getString("vivo_blocked_last_label", "") ?: ""
    fun recordVivoBlocked(ctx: Context, label: String) {
        prefs(ctx).edit()
            .putInt("vivo_blocked_count", vivoBlockedCount(ctx) + 1)
            .putLong("vivo_blocked_last_at", System.currentTimeMillis())
            .putString("vivo_blocked_last_label", label)
            .apply()
    }

    // v29 SENTINELA ESTRITO: proativo DESLIGADO por padrão — ele só
    // fala chamado pelo nome ou em aviso autorizado (timer/lembrete
    // pedido, notificação instantânea ligada). Migração única: quem
    // tinha o padrão antigo ligado sem ter escolhido é desligado uma
    // vez; "liga o proativo" religa quando o Lucas quiser.
    fun proactive(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (!p.getBoolean("proactive_v29_migrated", false)) {
            p.edit().putBoolean("proactive_v29_migrated", true)
                .putBoolean("proactive", false).apply()
            return false
        }
        return p.getBoolean("proactive", false)
    }
    fun setProactive(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("proactive", value).apply()

    /** Avisos proativos já dados (para não repetir o mesmo aviso). */
    fun proactiveNotified(ctx: Context): Set<String> =
        prefs(ctx).getStringSet("proactive_notified", emptySet()) ?: emptySet()
    fun markProactiveNotified(ctx: Context, key: String) {
        val set = proactiveNotified(ctx).toMutableSet()
        set.add(key)
        // Não deixa crescer para sempre: guarda os mais recentes.
        prefs(ctx).edit()
            .putStringSet("proactive_notified", set.toList().takeLast(80).toSet()).apply()
    }
    fun clearProactiveNotified(ctx: Context, prefix: String) {
        val set = proactiveNotified(ctx).filter { !it.startsWith(prefix) }.toSet()
        prefs(ctx).edit().putStringSet("proactive_notified", set).apply()
    }

    // ---------- Plantão no boot ----------

    fun bootStart(ctx: Context): Boolean = prefs(ctx).getBoolean("boot_start", true)

    // v31: apelidos de contato ditos por ele ("minha mãe é Maria").
    // Nunca presumimos quem é a mãe/pai: só o que ele configurar.
    fun contactAlias(ctx: Context, alias: String): String? =
        prefs(ctx).getString("alias_" + alias.lowercase().trim(), null)

    fun setContactAlias(ctx: Context, alias: String, contactName: String) {
        prefs(ctx).edit()
            .putString("alias_" + alias.lowercase().trim(), contactName)
            .apply()
    }
    fun setBootStart(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("boot_start", value).apply()

    fun wasRunning(ctx: Context): Boolean = prefs(ctx).getBoolean("was_running", false)

    /** v14: Lucas desligou o plantão na mão (boot não religa sozinho). */
    fun userOff(ctx: Context): Boolean = prefs(ctx).getBoolean("user_off", false)
    fun setUserOff(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("user_off", value).apply()

    /** v14: permissão do microfone pedida automaticamente uma vez só. */
    fun micAsked(ctx: Context): Boolean = prefs(ctx).getBoolean("mic_asked", false)
    fun setMicAsked(ctx: Context) =
        prefs(ctx).edit().putBoolean("mic_asked", true).apply()
    fun setWasRunning(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("was_running", value).apply()

    // ---------- Privacidade da escuta (v6) ----------

    /**
     * "sentinela" (padrão): escuta só procurando o nome "JARVIS"; antes do
     * chamado nada é processado, guardado ou mostrado.
     * "botao": microfone totalmente desligado até tocar no núcleo/botão.
     */
    fun listenMode(ctx: Context): String =
        prefs(ctx).getString("listen_mode", "sentinela") ?: "sentinela"
    fun setListenMode(ctx: Context, mode: String) =
        prefs(ctx).edit()
            .putString("listen_mode", if (mode == "botao") "botao" else "sentinela")
            .apply()
    fun buttonOnly(ctx: Context): Boolean = listenMode(ctx) == "botao"

    // ---------- Atualização dentro do app (v6) ----------

    fun updateManifestUrl(ctx: Context): String =
        prefs(ctx).getString("update_manifest_url", Updater.DEFAULT_MANIFEST_URL)
            ?: Updater.DEFAULT_MANIFEST_URL
    fun setUpdateManifestUrl(ctx: Context, url: String) =
        prefs(ctx).edit().putString("update_manifest_url", url.trim()).apply()

    /** Verificação automática (1x por dia) ligada por padrão. */
    fun updateAutoCheck(ctx: Context): Boolean =
        prefs(ctx).getBoolean("update_auto_check", true)
    fun setUpdateAutoCheck(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("update_auto_check", value).apply()

    fun updateLastCheck(ctx: Context): Long =
        prefs(ctx).getLong("update_last_check", 0L)
    fun setUpdateLastCheck(ctx: Context, at: Long) =
        prefs(ctx).edit().putLong("update_last_check", at).apply()

    fun updateAvailableCode(ctx: Context): Int =
        prefs(ctx).getInt("update_available_code", 0)
    fun updateAvailableName(ctx: Context): String =
        prefs(ctx).getString("update_available_name", "") ?: ""
    fun updateApkUrl(ctx: Context): String =
        prefs(ctx).getString("update_apk_url", "") ?: ""
    fun updateSha256(ctx: Context): String =
        prefs(ctx).getString("update_sha256", "") ?: ""

    fun setUpdateAvailable(
        ctx: Context, code: Int, name: String, apkUrl: String, sha256: String
    ) = prefs(ctx).edit()
        .putInt("update_available_code", code)
        .putString("update_available_name", name)
        .putString("update_apk_url", apkUrl)
        .putString("update_sha256", sha256)
        .apply()

    // ---------- v18: atualização sozinha de verdade ----------
    /** Baixa sozinho quando há versão nova; só o toque de instalar é dele. */
    fun updateAutoDownload(ctx: Context): Boolean =
        prefs(ctx).getBoolean("update_auto_download", true)
    fun setUpdateAutoDownload(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("update_auto_download", value).apply()

    // ---------- v28: autoevolução de verdade ----------
    /** Instala a própria evolução sozinho (pedido do Lucas: se
     *  tiver que instalar manualmente, não vale a pena). */
    fun autoEvolution(ctx: Context): Boolean =
        prefs(ctx).getBoolean("auto_evolution", true)
    fun setAutoEvolution(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("auto_evolution", value).apply()
    fun lastAutoUpdateAt(ctx: Context): Long =
        prefs(ctx).getLong("last_auto_update_at", 0L)
    fun lastAutoUpdateCode(ctx: Context): Int =
        prefs(ctx).getInt("last_auto_update_code", 0)
    fun setLastAutoUpdate(ctx: Context, at: Long, code: Int) =
        prefs(ctx).edit().putLong("last_auto_update_at", at)
            .putInt("last_auto_update_code", code).apply()
    /** Última versão anunciada por voz depois de atualizar sozinho. */
    fun announcedVersionCode(ctx: Context): Int =
        prefs(ctx).getInt("announced_version_code", 0)
    fun setAnnouncedVersionCode(ctx: Context, code: Int) =
        prefs(ctx).edit().putInt("announced_version_code", code).apply()

    /** Versão já baixada aguardando o toque (não baixa de novo à toa). */
    fun updateDownloadedCode(ctx: Context): Int =
        prefs(ctx).getInt("update_downloaded_code", 0)
    fun setUpdateDownloadedCode(ctx: Context, code: Int) =
        prefs(ctx).edit().putInt("update_downloaded_code", code).apply()

    // ---------- v18: só minha voz (sensibilidade calibrada) ----------
    /**
     * Limite honesto: app comum não tem biometria de voz de verdade.
     * Isto é sensibilidade da wake word calibrada pela confiança do
     * reconhecedor quando o Lucas chama — chamado fraco/distante ou
     * de outra pessoa tende a ser ignorado; com barulho pode recusar
     * até ele (o botão Falar sempre funciona).
     */
    fun onlyMyVoice(ctx: Context): Boolean =
        prefs(ctx).getBoolean("only_my_voice", false)
    fun setOnlyMyVoice(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("only_my_voice", value).apply()
    fun wakeThreshold(ctx: Context): Float =
        prefs(ctx).getFloat("wake_threshold", 0.5f)
    fun setWakeThreshold(ctx: Context, value: Float) =
        prefs(ctx).edit()
            .putFloat("wake_threshold", value.coerceIn(0.3f, 0.8f)).apply()

    /** v33: fone conectado vira o microfone (Bluetooth/fio/USB).
     *  Ligado por padrão; "usar microfone do celular" desliga. */
    fun headsetMic(ctx: Context): Boolean =
        prefs(ctx).getBoolean("headset_mic", true)
    fun setHeadsetMic(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("headset_mic", value).apply()

    // v32: calibração do microfone (pico RMS da voz normal dele).
    fun micCalibratedPeak(ctx: Context): Float =
        prefs(ctx).getFloat("mic_calibrated_peak", -90f)
    fun setMicCalibratedPeak(ctx: Context, value: Float) =
        prefs(ctx).edit().putFloat("mic_calibrated_peak", value).apply()

    // ---------- v18: resumo da manhã em horário opcional ----------
    fun morningEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("morning_enabled", false)
    fun setMorningEnabled(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("morning_enabled", value).apply()
    fun morningHour(ctx: Context): Int = prefs(ctx).getInt("morning_hour", 7)
    fun morningMinute(ctx: Context): Int = prefs(ctx).getInt("morning_minute", 0)
    fun setMorningTime(ctx: Context, hour: Int, minute: Int) =
        prefs(ctx).edit()
            .putInt("morning_hour", hour.coerceIn(0, 23))
            .putInt("morning_minute", minute.coerceIn(0, 59)).apply()
    fun morningSpokenDay(ctx: Context): String =
        prefs(ctx).getString("morning_spoken_day", "") ?: ""
    fun setMorningSpokenDay(ctx: Context, day: String) =
        prefs(ctx).edit().putString("morning_spoken_day", day).apply()

    // ---------- v20: destrava a escuta ----------
    /**
     * v20: o Lucas relatou microfone ruim/não funcionando. Desde a v19
     * o painel não mostra mais os ajustes, então um modo preso
     * ("só no botão", "só minha voz" recusando o chamado, escuta leve
     * da bateria inteligente com sessões longas demais) ficava
     * invisível e ele não tinha como desfazer. Na atualização, a
     * escuta volta ao padrão que funciona: sentinela pelo nome, sem
     * recusa de chamado, sem escuta leve. Tudo pode ser religado por
     * comando de voz depois, se ele quiser.
     */
    fun migrateV20(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("mic_fix_v20", false)) return
        p.edit()
            .putBoolean("mic_fix_v20", true)
            .putString("listen_mode", "sentinela")
            .putBoolean("only_my_voice", false)
            .putBoolean("smart_battery", false)
            .putBoolean("silence_beep", true)
            .putBoolean("ignore_other_apps", true)
            .apply()
    }

    /**
     * v27 escuta permanente (pedido do Lucas: "ele toda hora para"):
     * destrava de uma vez ajustes que fazem a escuta parar ou recusar
     * o chamado — modo só no botão, só minha voz e escuta leve.
     * Depois ele pode religar por voz se quiser; o padrão é ouvir
     * sempre, sentinela pelo nome, sem botão.
     */
    fun migrateV27(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("listen_always_v27", false)) return
        p.edit()
            .putBoolean("listen_always_v27", true)
            .putString("listen_mode", "sentinela")
            .putBoolean("only_my_voice", false)
            .putBoolean("smart_battery", false)
            .apply()
    }

    // ---------- v18: bateria inteligente ----------
    /** Escuta leve com tela apagada há muito tempo, sem perder o nome. */
    fun smartBattery(ctx: Context): Boolean =
        prefs(ctx).getBoolean("smart_battery", true)
    fun setSmartBattery(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("smart_battery", value).apply()

    // ---------- v21: servidor do agente (super IA) ----------
    /**
     * Endereço + token do servidor do agente, guardados SÓ no aparelho.
     * Nunca vão para o repositório nem para o APK. Sem isso, o app usa
     * o cérebro na nuvem direto. Configurar: toque longo no núcleo.
     */
    fun serverUrl(ctx: Context): String =
        prefs(ctx).getString("agent_server_url", "") ?: ""
    fun serverToken(ctx: Context): String =
        prefs(ctx).getString("agent_server_token", "") ?: ""
    fun setServer(ctx: Context, url: String, token: String) =
        prefs(ctx).edit()
            .putString("agent_server_url", url.trim())
            .putString("agent_server_token", token.trim())
            .apply()

    /**
     * v21 migração super IA: memória, anotações, tarefas, orçamentos e
     * ajustes existentes ficam exatamente como estão (mesmas chaves,
     * mesmo aparelho, instala por cima). Só marca a nova arquitetura.
     */
    fun migrateV21(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("super_ia_v21", false)) return
        p.edit().putBoolean("super_ia_v21", true).apply()
    }
}
