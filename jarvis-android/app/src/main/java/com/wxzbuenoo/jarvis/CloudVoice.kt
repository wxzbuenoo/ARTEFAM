package com.wxzbuenoo.jarvis

import android.content.Context
import android.media.MediaPlayer
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.net.ssl.SSLSocketFactory

/**
 * v11: voz neural de verdade na nuvem, gratuita e sem chave/cadastro,
 * porque o TTS do aparelho do Lucas só tem voz compacta (robótica).
 *
 * Ordem de tentativa por frase:
 *  1. Microsoft Edge Read Aloud (voz neural pt-BR masculina "Antônio"
 *     por padrão; é o mesmo serviço gratuito do navegador Edge, sem
 *     conta e sem chave do Lucas).
 *  2. Google Translate TTS (voz natural pt-BR, também sem chave).
 *  3. Quem chama cai para o TTS do aparelho (sem internet/falha).
 *
 * v13: o Edge passou a recusar versões antigas do cliente
 * (Sec-MS-GEC-Version fixo em 130 quebrava a voz neural): versão e
 * User-Agent atualizados juntos, cookie muid, timeout curto e
 * disjuntor — após falhas seguidas o Edge é pulado por 45 min e a
 * frase vai direto para o Google/aparelho, sem travar a escuta.
 * O cache guarda a FONTE REAL na chave: áudio do Google nunca é
 * gravado na chave do Edge (antes uma falha do Edge envenenava o
 * cache com a voz errada para sempre).
 *
 * Só o texto da frase falada sai do aparelho, para o serviço de voz.
 * Frases repetidas ficam em cache local (mp3), então confirmações
 * comuns falam na hora e até sem internet depois da primeira vez.
 */
object CloudVoice {

    data class VoiceOption(val id: String, val label: String, val edgeVoice: String?)

    /** Vozes da nuvem oferecidas no seletor do painel. */
    val CLOUD_VOICES = listOf(
        VoiceOption("cloud:antonio", "Antônio — masculina neural (padrão JARVIS)", "pt-BR-AntonioNeural"),
        VoiceOption("cloud:francisca", "Francisca — feminina neural", "pt-BR-FranciscaNeural"),
        // v13: pt-BR-ThalitaMultilingualNeural não existe no serviço e
        // foi removida do seletor (quem tinha ela salva cai no Antônio).
        VoiceOption("cloud:duarte", "Duarte — masculina neural (Portugal)", "pt-PT-DuarteNeural"),
        VoiceOption("cloud:raquel", "Raquel — feminina neural (Portugal)", "pt-PT-RaquelNeural"),
        VoiceOption("cloud:google", "Google — voz natural pt-BR", null)
    )

    const val DEFAULT_VOICE = "cloud:antonio"
    const val PREVIEW_TEXT = "Pois não, senhor. Esta é a minha voz."

    @Volatile var lastSource: String = "ainda não falou nesta sessão"

    /** v14: frases comuns pré-baixadas ao ligar o plantão, para a
     *  primeira fala já sair na voz neural (cache), sem robô. */
    val COMMON_PHRASES = listOf(
        "Pois não, senhor.", "Às suas ordens, senhor.", "Feito, senhor.",
        "JARVIS de plantão, senhor.", PREVIEW_TEXT,
        "Como desejar, senhor.", "Guardado, senhor."
    )

    fun prefetchCommon(ctx: Context, voiceId: String) {
        Thread {
            for (phrase in COMMON_PHRASES) {
                try { fetch(ctx, voiceId, phrase) } catch (_: Exception) { }
            }
        }.start()
    }

    fun labelFor(id: String): String =
        CLOUD_VOICES.firstOrNull { it.id == id }?.label
            ?: if (id.startsWith("device:")) "Aparelho — ${id.removePrefix("device:")}"
            else "Antônio — masculina neural (padrão JARVIS)"

    // v13: disjuntor do Edge — falhou seguido, pula por um tempo.
    @Volatile private var edgeFailures = 0
    @Volatile private var edgeBlockedUntil = 0L
    private const val EDGE_BLOCK_MS = 10 * 60_000L
    private const val EDGE_FAIL_LIMIT = 2

    // Cookie muid que o cliente Edge real manda (aleatório, sem conta).
    private val muid: String by lazy {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        bytes.joinToString("") { "%02X".format(it) }
    }

    /** Chave do cache com a fonte REAL do áudio (edge/google). */
    private fun cacheFile(ctx: Context, source: String, voiceId: String, text: String): File {
        val dir = File(ctx.cacheDir, "cloudvoice").apply { mkdirs() }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("v15lento|$source|$voiceId|$text".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.mp3")
    }

    private fun readCache(file: File): File? =
        if (file.exists() && file.length() > 1000) file else null

    private fun writeCache(file: File, bytes: ByteArray): File? = try {
        file.writeBytes(bytes)
        pruneCache(file.parentFile)
        file
    } catch (_: Exception) { null }

    /**
     * Busca o mp3 da frase (cache primeiro). Retorna null se nuvem
     * indisponível — quem chama usa o TTS do aparelho.
     * Deve rodar fora da thread principal.
     */
    /** v16: frases comuns embutidas no APK (voz natural, ver
     *  EmbeddedVoice) — falam na hora, até sem internet. */
    private fun embeddedFile(ctx: Context, text: String): File? {
        val b64 = EmbeddedVoice.PHRASES[text] ?: return null
        return try {
            val dir = File(ctx.cacheDir, "cloudvoice").apply { mkdirs() }
            val out = File(dir, "embedded-" + text.hashCode() + ".mp3")
            if (!out.exists() || out.length() < 1000) {
                out.writeBytes(android.util.Base64.decode(b64, android.util.Base64.DEFAULT))
            }
            if (out.length() > 1000) out else null
        } catch (_: Exception) { null }
    }

    fun fetch(ctx: Context, voiceId: String, text: String): File? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val option = CLOUD_VOICES.firstOrNull { it.id == voiceId }
            ?: CLOUD_VOICES.first()

        // Cache primeiro (qualquer fonte natural já baixada).
        if (option.edgeVoice != null) {
            readCache(cacheFile(ctx, "edge", option.id, clean))?.let {
                lastSource = "nuvem neural (cache no aparelho)"
                return it
            }
        }
        val googleCache = cacheFile(ctx, "google", "cloud:google", clean)
        readCache(googleCache)?.let {
            lastSource = "nuvem Google (cache no aparelho)"
            return it
        }
        // Frase comum embutida: natural na hora, sem rede.
        embeddedFile(ctx, clean)?.let {
            lastSource = "voz natural embutida no app"
            return it
        }

        // v16 CORRIDA: antes o Edge falhava devagar (até 5s por frase)
        // e só depois o Google era tentado; a fala caía para o robô do
        // aparelho. Agora Edge e Google buscam AO MESMO TEMPO: se o
        // Edge neural responder em até 2,5s ele vence (voz masculina
        // do filme); senão o Google natural, que já chegou, fala.
        val edgeCache = if (option.edgeVoice != null)
            cacheFile(ctx, "edge", option.id, clean) else null
        val edgeAllowed = option.edgeVoice != null &&
            System.currentTimeMillis() >= edgeBlockedUntil
        val edgeResult = java.util.concurrent.atomic.AtomicReference<ByteArray?>()
        val googleResult = java.util.concurrent.atomic.AtomicReference<ByteArray?>()
        val edgeThread = if (edgeAllowed) Thread {
            edgeResult.set(try { edgeTts(option.edgeVoice!!, clean) }
                catch (_: Exception) { null })
        }.apply { isDaemon = true; start() } else null
        val googleThread = Thread {
            googleResult.set(try { googleTts(clean) }
                catch (_: Exception) { null })
        }.apply { isDaemon = true; start() }

        // Espera curta pelo Edge neural; Google corre em paralelo.
        edgeThread?.join(2_500L)
        val edgeBytes = edgeResult.get()
        if (edgeBytes != null && edgeBytes.size > 1000 && edgeCache != null) {
            edgeFailures = 0
            lastSource = "nuvem neural (${option.label.substringBefore(" —")})"
            return writeCache(edgeCache, edgeBytes)
        }
        if (edgeAllowed && edgeThread?.isAlive == false) {
            edgeFailures++
            if (edgeFailures >= EDGE_FAIL_LIMIT) {
                edgeBlockedUntil = System.currentTimeMillis() + EDGE_BLOCK_MS
                edgeFailures = 0
            }
        }
        googleThread.join(6_000L)
        val googleBytes = googleResult.get()
        if (googleBytes != null && googleBytes.size > 1000) {
            lastSource = "nuvem Google (voz natural)"
            return writeCache(googleCache, googleBytes)
        }
        // Última chance: Edge atrasado ainda pode chegar.
        edgeThread?.join(3_000L)
        val lateEdge = edgeResult.get()
        if (lateEdge != null && lateEdge.size > 1000 && edgeCache != null) {
            edgeFailures = 0
            lastSource = "nuvem neural (${option.label.substringBefore(" —")})"
            return writeCache(edgeCache, lateEdge)
        }
        return null
    }

    private fun pruneCache(dir: File?) {
        try {
            val files = dir?.listFiles()?.sortedBy { it.lastModified() } ?: return
            if (files.size > 120) files.take(files.size - 120).forEach { it.delete() }
        } catch (_: Exception) { }
    }

    // v13: parar a fala da nuvem na hora (chamar "JARVIS" interrompe).
    @Volatile private var currentPlayer: MediaPlayer? = null
    @Volatile private var currentDone: Object? = null

    fun stopCurrent() {
        try { currentPlayer?.stop() } catch (_: Exception) { }
        currentDone?.let { synchronized(it) { it.notifyAll() } }
    }

    /** Toca o mp3 e espera terminar, com teto (fora da thread principal). */
    fun playBlocking(file: File, maxMs: Long = 45_000L, speed: Float = 1f) {
        val player = MediaPlayer()
        currentPlayer = player
        try {
            player.setDataSource(file.absolutePath)
            player.setAudioStreamType(android.media.AudioManager.STREAM_MUSIC)
            player.prepare()
            // v15: Google natural desacelerado; Edge já vem lento no SSML.
            try {
                if (speed != 1f) player.playbackParams =
                    player.playbackParams.setSpeed(speed)
            } catch (_: Exception) { }
            val done = Object()
            currentDone = done
            player.setOnCompletionListener { synchronized(done) { done.notifyAll() } }
            player.setOnErrorListener { _, _, _ -> synchronized(done) { done.notifyAll() }; true }
            player.start()
            synchronized(done) { done.wait(maxMs.coerceIn(3_000L, 60_000L)) }
        } finally {
            if (currentPlayer === player) { currentPlayer = null; currentDone = null }
            try { player.release() } catch (_: Exception) { }
        }
    }

    // ---------- Google Translate TTS (sem chave) ----------

    private fun googleTts(text: String): ByteArray? {
        // O endpoint aceita ~200 caracteres por vez; frases do JARVIS
        // já vêm curtas, mas corta por segurança nas vírgulas.
        val parts = splitLong(text, 180)
        val out = ByteArrayOutputStream()
        for (part in parts) {
            val q = URLEncoder.encode(part, "UTF-8")
            val url = URL(
                "https://translate.google.com/translate_tts" +
                    "?ie=UTF-8&client=tw-ob&tl=pt-BR&q=$q"
            )
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 3000
                readTimeout = 4000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
            }
            if (conn.responseCode != 200) return null
            conn.inputStream.use { it.copyTo(out) }
        }
        return out.toByteArray().takeIf { it.size > 1000 }
    }

    private fun splitLong(text: String, max: Int): List<String> {
        if (text.length <= max) return listOf(text)
        val parts = mutableListOf<String>()
        var rest = text
        while (rest.length > max) {
            var cut = rest.lastIndexOf(' ', max)
            if (cut < max / 2) cut = max
            parts.add(rest.substring(0, cut).trim())
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) parts.add(rest)
        return parts
    }

    // ---------- Microsoft Edge Read Aloud (neural, sem chave) ----------

    private const val EDGE_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"

    private fun edgeTts(voice: String, text: String): ByteArray? {
        // Token de segurança que o próprio Edge gera (não é conta nem
        // chave do Lucas): SHA-256 do relógio Windows arredondado.
        val ticks = ((System.currentTimeMillis() / 1000 + 11644473600L) * 10_000_000L)
        val rounded = ticks - (ticks % 3_000_000_000L)
        val gec = MessageDigest.getInstance("SHA-256")
            .digest("$rounded$EDGE_TOKEN".toByteArray(Charsets.US_ASCII))
            .joinToString("") { "%02X".format(it) }
        val path = "/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=$EDGE_TOKEN&Sec-MS-GEC=$gec" +
            // v13: versão atual do cliente Edge (130 era recusada);
            // User-Agent abaixo acompanha a MESMA versão.
            "&Sec-MS-GEC-Version=1-143.0.3650.75&ConnectionId=${uuidNoDash()}"
        val plain = java.net.Socket()
        plain.connect(
            java.net.InetSocketAddress("speech.platform.bing.com", 443), 4_000
        )
        val socket = ((SSLSocketFactory.getDefault() as SSLSocketFactory)
            .createSocket(plain, "speech.platform.bing.com", 443, true)
            as javax.net.ssl.SSLSocket)
        socket.soTimeout = 4_000
        val deadline = System.currentTimeMillis() + 5_000L
        try {
            val out = socket.outputStream
            val input = DataInputStream(BufferedInputStream(socket.inputStream))
            val key = android.util.Base64.encodeToString(
                ByteArray(16).also { SecureRandom().nextBytes(it) },
                android.util.Base64.NO_WRAP
            )
            val handshake = "GET $path HTTP/1.1\r\n" +
                "Host: speech.platform.bing.com\r\n" +
                "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n" +
                "Origin: chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold\r\n" +
                "Cookie: muid=$muid\r\n" +
                "User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 " +
                "Safari/537.36 Edg/143.0.3650.75\r\n\r\n"
            out.write(handshake.toByteArray(Charsets.US_ASCII)); out.flush()
            // Lê o cabeçalho da resposta até a linha em branco.
            val header = StringBuilder()
            var prev = 0
            while (true) {
                val b = input.read()
                if (b < 0) return null
                header.append(b.toChar())
                if (header.endsWith("\r\n\r\n")) break
                if (header.length > 8192) return null
                prev = b
            }
            if (!header.contains("101")) return null

            val stamp = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT'Z", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
            val config = "X-Timestamp:$stamp\r\nContent-Type:application/json; charset=utf-8\r\n" +
                "Path:speech.config\r\n\r\n" +
                "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":" +
                "{\"sentenceBoundaryEnabled\":false,\"wordBoundaryEnabled\":false}," +
                "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}"
            sendFrame(out, 1, config.toByteArray(Charsets.UTF_8))

            val escaped = text.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;")
            val ssml = "X-RequestId:${uuidNoDash()}\r\nContent-Type:application/ssml+xml\r\n" +
                "X-Timestamp:$stamp\r\nPath:ssml\r\n\r\n" +
                "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' " +
                "xml:lang='pt-BR'><voice name='$voice'>" +
                "<prosody pitch='-6Hz' rate='-18%' volume='+0%'>$escaped</prosody>" +
                "</voice></speak>"
            sendFrame(out, 1, ssml.toByteArray(Charsets.UTF_8))

            val audio = ByteArrayOutputStream()
            val fragment = ByteArrayOutputStream()
            var fragmentOpcode = -1
            while (true) {
                // Timeout curto de verdade: passou do prazo, desiste e
                // quem chama cai para Google/aparelho sem travar.
                if (System.currentTimeMillis() > deadline) return null
                val b0 = input.read(); if (b0 < 0) break
                val b1 = input.read(); if (b1 < 0) break
                val fin = (b0 and 0x80) != 0
                val opcode = b0 and 0x0F
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) len = input.readUnsignedShort().toLong()
                else if (len == 127L) len = input.readLong()
                val payload = ByteArray(len.toInt())
                input.readFully(payload)
                when (opcode) {
                    9 -> sendFrame(out, 10, payload) // ping -> pong
                    8 -> return audio.toByteArray().takeIf { it.size > 1000 }
                    1, 2, 0 -> {
                        if (opcode != 0) { fragment.reset(); fragmentOpcode = opcode }
                        fragment.write(payload)
                        if (fin) {
                            val msg = fragment.toByteArray()
                            if (fragmentOpcode == 2 && msg.size > 2) {
                                val headerLen = ((msg[0].toInt() and 0xFF) shl 8) or
                                    (msg[1].toInt() and 0xFF)
                                if (msg.size > 2 + headerLen) {
                                    audio.write(msg, 2 + headerLen, msg.size - 2 - headerLen)
                                }
                            } else if (fragmentOpcode == 1) {
                                val txt = String(msg, Charsets.UTF_8)
                                if (txt.contains("Path:turn.end")) {
                                    return audio.toByteArray().takeIf { it.size > 1000 }
                                }
                            }
                            fragment.reset(); fragmentOpcode = -1
                        }
                    }
                }
            }
            return audio.toByteArray().takeIf { it.size > 1000 }
        } finally {
            try { socket.close() } catch (_: Exception) { }
        }
    }

    private fun uuidNoDash(): String = UUID.randomUUID().toString().replace("-", "")

    private fun sendFrame(out: java.io.OutputStream, opcode: Int, payload: ByteArray) {
        val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
        val header = ByteArrayOutputStream()
        header.write(0x80 or opcode)
        when {
            payload.size < 126 -> header.write(0x80 or payload.size)
            payload.size < 65536 -> {
                header.write(0x80 or 126)
                header.write(payload.size shr 8); header.write(payload.size and 0xFF)
            }
            else -> {
                header.write(0x80 or 127)
                val len = payload.size.toLong()
                for (i in 7 downTo 0) header.write(((len shr (i * 8)) and 0xFF).toInt())
            }
        }
        header.write(mask)
        val masked = ByteArray(payload.size) { i ->
            (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        out.write(header.toByteArray()); out.write(masked); out.flush()
    }
}
