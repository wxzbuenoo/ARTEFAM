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
 * v22 CAUSA ACHADA E PROVADA: em out/2026 a Microsoft migrou o
 * Read Aloud para o handshake v2 (api.msedgeservices.com, token
 * Sec-MS-GEC "<16hex>-<64hex>") e o endpoint antigo passou a
 * responder 403. Resultado no aparelho do Lucas: a voz neural
 * masculina nunca falava; caía para a voz do Google (feminina,
 * desacelerada) ou para o robô do aparelho — "a voz não está boa".
 * Testado daqui em 20/12/2026: v1 = 403, v2 = 101 + mp3 do
 * Antônio. Agora o cliente fala o protocolo v2 de verdade.
 * Bônus da causa: o cache do Google era devolvido ANTES de tentar
 * o neural, então frase uma vez caída no Google ficava no Google
 * para sempre. Cache novo (chave v22) e Google só depois do neural.
 *
 * Só o texto da frase falada sai do aparelho, para o serviço de voz.
 * Frases repetidas ficam em cache local (mp3), então confirmações
 * comuns falam na hora e até sem internet depois da primeira vez.
 */
object CloudVoice {

    data class VoiceOption(
        val id: String, val label: String, val edgeVoice: String?,
        val rate: String = "-6%", val pitch: String = "-14%"
    )

    /** v30: perfis de voz por COMANDO de voz (sem seletor na tela,
     *  que o Lucas mandou arrancar fora): "voz do filme" (padrão),
     *  "voz normal", "voz grave". Escolha salva no aparelho e no
     *  servidor — vale pro celular e pro PC. */
    val CLOUD_VOICES = listOf(
        VoiceOption("cloud:filme", "voz do filme (Antônio grave)",
            "pt-BR-AntonioNeural", "-6%", "-14%"),
        VoiceOption("cloud:normal", "voz normal (Antônio natural)",
            "pt-BR-AntonioNeural", "-2%", "-2%"),
        VoiceOption("cloud:grave", "voz grave (Duarte)",
            "pt-PT-DuarteNeural", "-8%", "-8%"),
        VoiceOption("cloud:francisca",
            "voz Francisca (feminina brasileira)",
            "pt-BR-FranciscaNeural", "-2%", "-4%"),
        VoiceOption("cloud:thalita",
            "voz Thalita (feminina brasileira)",
            "pt-BR-ThalitaNeural", "-2%", "-2%"),
        VoiceOption("cloud:raquel",
            "voz Raquel (feminina de Portugal)",
            "pt-PT-RaquelNeural", "-2%", "-4%"),
        VoiceOption("cloud:google", "Google natural (reserva)", null)
    )

    const val DEFAULT_VOICE = "cloud:filme"

    /** id salvo antigo -> perfil novo. */
    fun resolveId(id: String): String = when (id) {
        "cloud:filme", "cloud:normal", "cloud:grave",
        "cloud:francisca", "cloud:thalita", "cloud:raquel" -> id
        "cloud:duarte" -> "cloud:grave"
        else -> DEFAULT_VOICE
    }

    fun profileId(voiceId: String): String =
        resolveId(voiceId).removePrefix("cloud:")

    /** Comando falado -> perfil, ou null. command já normalizado. */
    /** v34 catalogo numerado, mesma ordem do servidor. */
    val CATALOG = listOf("cloud:filme", "cloud:normal",
        "cloud:grave", "cloud:francisca", "cloud:thalita",
        "cloud:raquel")

    fun profileFromCommand(command: String): String? {
        if (!command.contains("voz")) return null
        Regex("\\bvoz (\\d)\\b").find(command)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: 0
            if (n in 1..CATALOG.size) return CATALOG[n - 1]
        }
        return when {
            command.contains("francisca") -> "cloud:francisca"
            command.contains("thalita") ||
                command.contains("talita") -> "cloud:thalita"
            command.contains("raquel") -> "cloud:raquel"
            Regex("\\bvoz (do filme|jarvis|padrao)\\b")
                .containsMatchIn(command) -> "cloud:filme"
            Regex("\\bvoz (normal|natural|antonio)\\b")
                .containsMatchIn(command) -> "cloud:normal"
            Regex("\\bvoz (grave|grossa|duarte|portugal)\\b")
                .containsMatchIn(command) -> "cloud:grave"
            else -> null
        }
    }
    const val PREVIEW_TEXT = "Pois não, senhor. Esta é a minha voz."

    @Volatile var lastSource: String = "ainda não falou nesta sessão"

    /** v26: motivo curto da última falha da nuvem, para o painel
     *  mostrar POR QUE caiu para o aparelho (antes era chute). */
    @Volatile var lastError: String = ""

    /** v23: áudio + fonte REAL daquela frase, capturados juntos.
     *  Com a pré-busca da próxima frase rodando enquanto a atual
     *  toca, o lastSource global já aponta para a próxima; quem
     *  toca usa a fonte que veio com o arquivo, sem trocar. */
    data class Fetched(val file: File, val source: String)

    fun fetchWithSource(ctx: Context, voiceId: String, text: String): Fetched? =
        fetchInternal(ctx, voiceId, text, countFailure = true)

    /** v14: frases comuns pré-baixadas ao ligar o plantão, para a
     *  primeira fala já sair na voz neural (cache), sem robô. */
    val COMMON_PHRASES = listOf(
        "Pois não, senhor.", "Às suas ordens, senhor.", "Feito, senhor.",
        "JARVIS de plantão, senhor.", PREVIEW_TEXT,
        "Como desejar, senhor.", "Guardado, senhor.",
        "Todos os sistemas online, senhor.", "Entendido, senhor.",
        "Não consegui agora, senhor."
    )

    fun prefetchCommon(ctx: Context, voiceId: String) {
        // v26 CAUSA PROVÁVEL DO ROBÔ: o aquecimento antigo disparava
        // 10 frases x (Edge+Google) a cada plantão, embora TODAS já
        // estejam embutidas no APK. Isso martelava os serviços
        // gratuitos, tomava limite/403 e ainda acionava o disjuntor
        // do Edge por 10 min — a fala de verdade caía no aparelho.
        // Agora aquece só o cache local das embutidas, zero rede.
        Thread {
            for (phrase in COMMON_PHRASES) {
                try { embeddedFile(ctx, phrase) } catch (_: Exception) { }
            }
        }.start()
    }

    fun labelFor(id: String): String =
        CLOUD_VOICES.firstOrNull { it.id == resolveId(id) }?.label
            ?: "voz do filme (Antônio grave)"

    // v13: disjuntor do Edge — falhou seguido, pula por um tempo.
    @Volatile private var edgeFailures = 0
    @Volatile private var edgeBlockedUntil = 0L
    private const val EDGE_BLOCK_MS = 45_000L // v26: era 10 min
    private const val EDGE_FAIL_LIMIT = 3

    // Cookie muid que o cliente Edge real manda (aleatório, sem conta).
    private val muid: String by lazy {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        bytes.joinToString("") { "%02X".format(it) }
    }

    /** Chave do cache com a fonte REAL do áudio (edge/google). */
    private fun cacheFile(ctx: Context, source: String, voiceId: String, text: String): File {
        val dir = File(ctx.cacheDir, "cloudvoice").apply { mkdirs() }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("v30jarvis|$source|$voiceId|${normalize(text)}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.mp3")
    }

    /** v26: mesma frase com espaço/pontuação final diferente reusa
     *  o mesmo áudio em cache, em vez de buscar de novo na nuvem. */
    private fun normalize(text: String): String =
        text.trim().replace(Regex("\\s+"), " ").trimEnd('.', '!', '?', ' ')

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

    fun fetch(ctx: Context, voiceId: String, text: String): File? =
        fetchInternal(ctx, voiceId, text, countFailure = true)?.file

    /** v29: texto limpo pra voz — sem markdown/emoji, símbolos
     *  viram fala ("R$ 50" -> "50 reais", "%" -> "por cento"). */
    fun cleanForSpeech(text: String): String {
        var t = text
            .replace(Regex("[*_#`>]"), " ")
            .replace(Regex("[\u2600-\u27BF\uFE0F]"), " ")
            .replace(Regex("R\\$\\s*([0-9][0-9.,]*)"), "$1 reais")
            .replace("%", " por cento")
            .replace(Regex("\\s+"), " ").trim()
        return t
    }

    private fun fetchInternal(
        ctx: Context, voiceId: String, text: String, countFailure: Boolean
    ): Fetched? {
        val clean = cleanForSpeech(text)
        if (clean.isEmpty()) return null
        val option = CLOUD_VOICES.firstOrNull { it.id == resolveId(voiceId) }
            ?: CLOUD_VOICES.first()

        // Cache primeiro (qualquer fonte natural já baixada).
        if (option.edgeVoice != null) {
            readCache(cacheFile(ctx, "edge", option.id, clean))?.let {
                lastSource = option.label + " (cache)"
                return Fetched(it, lastSource)
            }
        }
        val googleCache = cacheFile(ctx, "google", "cloud:google", clean)
        // v22: cache do Google NUNCA antes do neural (era isso que
        // prendia a voz errada). Só frase embutida, que agora é o
        // próprio Antônio neural, fala antes da rede.
        if (option.id == DEFAULT_VOICE) embeddedFile(ctx, clean)?.let {
            lastSource = option.label + " (embutida)"
            return Fetched(it, lastSource)
        }

        // v28 VOZ NEURAL DE VERDADE + VELOCIDADE: a voz robótica
        // continuou no aparelho dele mesmo depois da v22/v26. A
        // rota nova corre em PARALELO: (1) servidor do notebook
        // gera o Antônio lá (POST /voz) e o celular só toca — se o
        // serviço de voz bloqueia o celular/VPN, o notebook passa;
        // (2) Edge direto do celular. O primeiro Antônio que
        // chegar fala. Google só entra se os dois falharem, com
        // espera total curta (~3,5s) em vez dos 6s+retry da v26,
        // que deixavam a resposta lenta E ainda caíam no robô.
        val edgeCache = if (option.edgeVoice != null)
            cacheFile(ctx, "edge", option.id, clean) else null
        val edgeAllowed = option.edgeVoice != null &&
            System.currentTimeMillis() >= edgeBlockedUntil
        val serverCache = cacheFile(ctx, "server", option.id, clean)
        readCache(serverCache)?.let {
            lastSource = option.label + " (servidor, cache)"
            return Fetched(it, lastSource)
        }
        val done = java.util.concurrent.LinkedBlockingQueue<Pair<String, ByteArray?>>()
        var racers = 0
        if (option.edgeVoice != null && AgentServer.configured(ctx)) {
            racers++
            Thread {
                val bytes = try { AgentServer.fetchVoice(ctx, clean, profileId(option.id)) }
                    catch (_: Exception) { null }
                done.put("server" to bytes)
            }.apply { isDaemon = true; start() }
        }
        if (edgeAllowed) {
            racers++
            Thread {
                val bytes = try { edgeTts(option, clean) }
                    catch (e: Exception) {
                        lastError = "Edge: ${e.javaClass.simpleName}"; null
                    }
                done.put("edge" to bytes)
            }.apply { isDaemon = true; start() }
        }
        var remaining = racers
        val deadline = System.currentTimeMillis() + 3_500L
        while (remaining > 0) {
            val wait = deadline - System.currentTimeMillis()
            if (wait <= 0) break
            val item = done.poll(wait, java.util.concurrent.TimeUnit.MILLISECONDS)
                ?: break
            remaining--
            val bytes = item.second
            if (bytes != null && bytes.size > 1000) {
                edgeFailures = 0
                lastError = ""
                return if (item.first == "server") {
                    lastSource = option.label + " (servidor)"
                    writeCache(serverCache, bytes)?.let { Fetched(it, lastSource) }
                        ?: Fetched(writeCache(edgeCache!!, bytes)!!, lastSource)
                } else {
                    lastSource = option.label + " (nuvem)"
                    writeCache(edgeCache!!, bytes)?.let { Fetched(it, lastSource) }
                }
            }
            if (item.first == "edge" && countFailure) {
                edgeFailures++
                if (edgeFailures >= EDGE_FAIL_LIMIT) {
                    edgeBlockedUntil = System.currentTimeMillis() + EDGE_BLOCK_MS
                    edgeFailures = 0
                }
            }
        }
        if (racers > 0 && lastError.isBlank()) {
            lastError = "voz neural não respondeu em 3,5s (servidor/Edge)"
        }
        // Neural não veio: cache do Google, depois Google na rede.
        readCache(googleCache)?.let {
            lastSource = "Google natural (cache)"
            return Fetched(it, lastSource)
        }
        val googleBytes = try { googleTts(clean) } catch (_: Exception) { null }
        if (googleBytes != null && googleBytes.size > 1000) {
            lastSource = "Google natural (nuvem)"
            return writeCache(googleCache, googleBytes)?.let { Fetched(it, lastSource) }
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

    private fun googleTts(text: String): ByteArray? =
        googleTtsClient(text, "tw-ob") ?: googleTtsClient(text, "gtx")

    private fun googleTtsClient(text: String, client: String): ByteArray? {
        // O endpoint aceita ~200 caracteres por vez; frases do JARVIS
        // já vêm curtas, mas corta por segurança nas vírgulas.
        val parts = splitLong(text, 180)
        val out = ByteArrayOutputStream()
        for (part in parts) {
            val q = URLEncoder.encode(part, "UTF-8")
            val url = URL(
                "https://translate.google.com/translate_tts" +
                    "?ie=UTF-8&client=$client&tl=pt-BR&q=$q"
            )
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 3000
                readTimeout = 4000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
            }
            if (conn.responseCode != 200) {
                lastError = "Google HTTP ${conn.responseCode}"
                return null
            }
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

    // v22: token Sec-MS-GEC v2 ("<16hex CS64>-<64hex SHA-256>"),
    // protocolo atual do Edge Read Aloud. O v1 (SHA-256 puro no
    // endpoint antigo) recebe 403 desde out/2026 — provado daqui.
    private val CS64_COEF = arrayOf(
        intArrayOf(0xE82E91B1.toInt(), 0xB32700D0.toInt()),
        intArrayOf(0x44DE24C6, 0x88DFF51D.toInt()),
        intArrayOf(0x3BEB65BC, 0x29514038),
        intArrayOf(0xC89C5933.toInt(), 0xB328CBDF.toInt()),
        intArrayOf(0x8D1EC211.toInt(), 0xD405B4D5.toInt()),
        intArrayOf(0x314EF5D5, 0x26E55F3C),
        intArrayOf(0xE92491B1.toInt(), 0x607801C6),
        intArrayOf(0xF0A5B9D5.toInt(), 0x82B2C1FB.toInt()),
        intArrayOf(0x06064CF3, 0xFA51A3DA.toInt()),
        intArrayOf(0xDA79FA60.toInt(), 0x207CC464),
        intArrayOf(0xBED20560.toInt(), 0x3C3C74F3),
        intArrayOf(0x89F9C9F8.toInt(), 0xD2D14B61.toInt()),
        intArrayOf(0x35FA38C6, 0xBB04A2C1.toInt()),
        intArrayOf(0xCB49E3C6.toInt(), 0xC5626167.toInt())
    )

    private fun rol16(x: Int): Int = (x shl 16) or (x ushr 16)

    private fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun cs64Digest(data: ByteArray, sha: ByteArray): ByteArray {
        val keyA = le32(sha, 0) or 1
        val keyB = le32(sha, 4) or 1
        val factors = intArrayOf(keyA * 0x82893933.toInt(), keyB * 0x82893933.toInt())
        val terms = ArrayList<Int>()
        val offsets = ArrayList<Int>()
        CS64_COEF.forEachIndexed { i, c ->
            terms.add(c[0] * factors[i % 2]); offsets.add(c[1])
        }
        val padded = ByteArray(((data.size + 1 + 7) / 8) * 8)
        System.arraycopy(data, 0, padded, 1, data.size)
        for (i in 0 until padded.size / 4) {
            val word = le32(padded, i * 4)
            var term = word * (if (i % 2 == 0) keyA else keyB)
            var offset = rol16(word) *
                (if (i % 2 == 0) 0xEF0569FB.toInt() else 0xC31713DB.toInt())
            if (i == 0) {
                term += 0xF2F90B1A.toInt() * factors[0]
                offset += 0x0B1A0000
            }
            terms.add(term); offsets.add(offset)
        }
        var swapAcc = 0; var swapLast = 0; var state = 0; var acc = 0
        var i = 0
        while (i < terms.size) {
            val x = terms[i]; val y = terms[i + 1]
            var t = rol16(offsets[i] + x)
            var q = t * 0x76F50F34
            swapAcc += rol16(q) * 0xC3EFEA97.toInt() + q
            t = rol16(offsets[i + 1] + y)
            q = t * 0x1881CE3C
            swapLast = rol16(q) * 0x35BD1EC9 + q
            swapAcc += swapLast
            state = state * keyA + x
            for (k in intArrayOf(0xCF98B111.toInt(), 0x87085B9F.toInt(),
                0x12CEB96D, 0x257E1D83)) state = rol16(state) * k
            acc += state
            t = state * keyB + y
            t = rol16(t) * 0xA27416F5.toInt()
            t = rol16(t) * 0xD38396FF.toInt()
            state = rol16(rol16(t) * 0x7C932B89) * 0xBFA49F69.toInt()
            acc += state
            i += 2
        }
        val out = ByteArray(8)
        fun put32(v: Int, off: Int) {
            out[off] = v.toByte(); out[off + 1] = (v shr 8).toByte()
            out[off + 2] = (v shr 16).toByte(); out[off + 3] = (v shr 24).toByte()
        }
        put32(swapLast xor state, 0); put32(swapAcc xor acc, 4)
        return out
    }

    private fun secMsGecV2(): String {
        val epoch = System.currentTimeMillis() / 1000 + 11644473600L
        val ticks = (epoch - epoch % 300L) * 10_000_000L
        val data = "$ticks$EDGE_TOKEN".toByteArray(Charsets.US_ASCII)
        val md = MessageDigest.getInstance("SHA-256")
        md.update("Copyright (C) Microsoft Corporation. All rights reserved."
            .toByteArray(Charsets.US_ASCII))
        val sha = md.digest(data)
        val cs = cs64Digest(data, sha).joinToString("") { "%02X".format(it) }
        val hex = sha.joinToString("") { "%02X".format(it) }
        return "$cs-$hex"
    }

    private fun edgeTts(option: VoiceOption, text: String): ByteArray? {
        val voice = option.edgeVoice ?: return null
        val path = "/tts/cognitiveservices/websocket/v1" +
            "?Ocp-Apim-Subscription-Key=$EDGE_TOKEN" +
            "&Sec-MS-GEC=${secMsGecV2()}" +
            "&Sec-MS-GEC-Version=2-143.0.3650.75"
        // v26: tenta TODOS os endereços do nome, IPv4 primeiro.
        // Com VPN (Tailscale ligado) o DNS pode devolver IPv6 sem
        // rota e o socket antigo morria no timeout sem tentar o
        // outro endereço — neural nunca chegava.
        val addresses = try {
            java.net.InetAddress.getAllByName("api.msedgeservices.com")
                .sortedBy { if (it is java.net.Inet4Address) 0 else 1 }
        } catch (e: Exception) {
            lastError = "DNS Edge: ${e.javaClass.simpleName}"
            return null
        }
        var socket: javax.net.ssl.SSLSocket? = null
        var lastConnectError = ""
        for (addr in addresses) {
            try {
                val plain = java.net.Socket()
                plain.connect(java.net.InetSocketAddress(addr, 443), 2_500)
                val ssl = ((SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(plain, "api.msedgeservices.com", 443, true)
                    as javax.net.ssl.SSLSocket)
                ssl.sslParameters = ssl.sslParameters.apply {
                    serverNames = listOf(
                        javax.net.ssl.SNIHostName("api.msedgeservices.com")
                    )
                    endpointIdentificationAlgorithm = "HTTPS"
                }
                ssl.startHandshake()
                socket = ssl
                break
            } catch (e: Exception) {
                lastConnectError = e.javaClass.simpleName
            }
        }
        if (socket == null) {
            lastError = "Edge conexão: $lastConnectError"
            return null
        }
        socket.soTimeout = 4_000
        val deadline = System.currentTimeMillis() + 7_000L
        try {
            val out = socket.outputStream
            val input = DataInputStream(BufferedInputStream(socket.inputStream))
            val key = android.util.Base64.encodeToString(
                ByteArray(16).also { SecureRandom().nextBytes(it) },
                android.util.Base64.NO_WRAP
            )
            val handshake = "GET $path HTTP/1.1\r\n" +
                "Host: api.msedgeservices.com\r\n" +
                "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n" +
                "Origin: chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold\r\n" +
                "Cookie: muid=$muid\r\n" +
                "User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 " +
                "Safari/537.36 Edg/143.0.0.0\r\n\r\n"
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
            if (!header.contains("101")) {
                lastError = "Edge " + header.lineSequence().firstOrNull()
                    ?.substringBefore("\r")?.take(40)
                return null
            }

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
                // v30 VOZ DO FILME (parecida, sem clonar ninguém):
                // Antônio mais grave e calmo, ritmo de mordomo.
                // Candidatas testadas com amostra real: voz britânica
                // lê português com fonética inglesa e perde
                // entendimento; Duarte (Portugal) é grave mas com
                // sotaque de lá. -14%/-6% = ~122 Hz, formal e claro.
                "<prosody pitch='${option.pitch}' rate='${option.rate}' volume='+0%'>$escaped</prosody>" +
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
