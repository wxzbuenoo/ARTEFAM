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

    // ---------- Plantão no boot ----------

    fun bootStart(ctx: Context): Boolean = prefs(ctx).getBoolean("boot_start", true)
    fun setBootStart(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("boot_start", value).apply()

    fun wasRunning(ctx: Context): Boolean = prefs(ctx).getBoolean("was_running", false)
    fun setWasRunning(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean("was_running", value).apply()
}
