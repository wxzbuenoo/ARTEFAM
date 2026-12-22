package com.wxzbuenoo.jarvis

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * Atualização dentro do app (v6).
 *
 * Como funciona: o app consulta um arquivo de versão (update.json) num
 * endereço estável e configurável no painel. O padrão é o update.json do
 * próprio repositório do Lucas no GitHub:
 *   https://raw.githubusercontent.com/wxzbuenoo/ARTEFAM/main/jarvis-android/update.json
 *
 * Formato do update.json:
 * {
 *   "versionCode": 7,
 *   "versionName": "7.0",
 *   "apkUrl": "https://.../app-debug.apk",
 *   "sha256": "opcional, hex do APK",
 *   "notes": "o que mudou, curto"
 * }
 *
 * Limite honesto: o APK em si NÃO fica publicado por padrão. Enquanto o
 * campo apkUrl estiver vazio no update.json, o JARVIS só avisa que há
 * versão nova; o download automático só liga quando a Gi preencher o
 * apkUrl (link temporário gerado a cada versão) ou quando o Lucas colar
 * um link de APK direto no painel. Instalar sempre exige o toque dele:
 * o Android não deixa nenhum app se instalar sozinho.
 */
object Updater {

    const val DEFAULT_MANIFEST_URL =
        "https://raw.githubusercontent.com/wxzbuenoo/ARTEFAM/main/jarvis-android/update.json"

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val sha256: String,
        val notes: String
    )

    sealed class CheckResult {
        data class UpToDate(val currentName: String) : CheckResult()
        data class Available(val info: UpdateInfo) : CheckResult()
        data class Failed(val reason: String) : CheckResult()
    }

    @Volatile var checking = false
        private set
    @Volatile var downloading = false
        private set

    fun currentVersionCode(ctx: Context): Int = try {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION") info.versionCode
        }
    } catch (_: Exception) { 0 }

    fun currentVersionName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (_: Exception) { "?" }

    /** Consulta o update.json em segundo plano e devolve o resultado. */
    fun check(ctx: Context, onResult: (CheckResult) -> Unit) {
        if (checking) return
        checking = true
        val appCtx = ctx.applicationContext
        JarvisState.updateStatus = "verificando…"
        thread(name = "jarvis-update-check") {
            val result = try {
                val url = Prefs.updateManifestUrl(appCtx).ifBlank { DEFAULT_MANIFEST_URL }
                val text = httpGetText(url)
                    ?: return@thread finishCheck(appCtx, CheckResult.Failed("sem resposta do servidor"), onResult)
                val json = JSONObject(text)
                val info = UpdateInfo(
                    versionCode = json.optInt("versionCode", 0),
                    versionName = json.optString("versionName", "?"),
                    apkUrl = json.optString("apkUrl", ""),
                    sha256 = json.optString("sha256", ""),
                    notes = json.optString("notes", "")
                )
                if (info.versionCode > currentVersionCode(appCtx)) {
                    CheckResult.Available(info)
                } else {
                    CheckResult.UpToDate(currentVersionName(appCtx))
                }
            } catch (e: Exception) {
                CheckResult.Failed(e.message ?: "erro de rede")
            }
            finishCheck(appCtx, result, onResult)
        }
    }

    private fun finishCheck(
        ctx: Context,
        result: CheckResult,
        onResult: (CheckResult) -> Unit
    ) {
        checking = false
        Prefs.setUpdateLastCheck(ctx, System.currentTimeMillis())
        when (result) {
            is CheckResult.UpToDate -> {
                JarvisState.updateStatus = "atualizado (v${result.currentName})"
                JarvisState.updateAvailable = ""
                Prefs.setUpdateAvailable(ctx, 0, "", "", "")
            }
            is CheckResult.Available -> {
                val info = result.info
                JarvisState.updateStatus =
                    if (info.apkUrl.isBlank())
                        "versão ${info.versionName} disponível (sem link de download ainda)"
                    else "versão ${info.versionName} disponível para baixar"
                JarvisState.updateAvailable = info.versionName
                Prefs.setUpdateAvailable(
                    ctx, info.versionCode, info.versionName, info.apkUrl, info.sha256
                )
            }
            is CheckResult.Failed -> {
                JarvisState.updateStatus = "não consegui verificar (${result.reason})"
            }
        }
        onResult(result)
    }

    /**
     * Baixa o APK da versão disponível (ou de um link colado no painel),
     * com progresso no painel, confere pacote/versão (e o sha256, se o
     * update.json trouxer) e abre o instalador do sistema. O Lucas só
     * confirma a instalação.
     */
    fun downloadAndInstall(
        ctx: Context,
        apkUrlOverride: String = "",
        onDone: (Boolean, String) -> Unit
    ) {
        if (downloading) return
        val appCtx = ctx.applicationContext
        val url = apkUrlOverride.ifBlank { Prefs.updateApkUrl(appCtx) }
        if (url.isBlank()) {
            onDone(false, "sem link de download ainda, senhor")
            return
        }
        if (!url.startsWith("https://")) {
            onDone(false, "link de download inseguro, senhor")
            return
        }
        downloading = true
        JarvisState.updateProgress = 0
        JarvisState.updateStatus = "baixando atualização… 0%"
        thread(name = "jarvis-update-download") {
            try {
                val dir = File(appCtx.cacheDir, "updates").apply { mkdirs() }
                val target = File(dir, "jarvis-update.apk")
                val tmp = File(dir, "jarvis-update.apk.tmp")
                downloadTo(url, tmp) { percent ->
                    JarvisState.updateProgress = percent
                    JarvisState.updateStatus =
                        if (percent >= 0) "baixando atualização… $percent%"
                        else "baixando atualização…"
                }
                // Confere o arquivo antes de oferecer a instalação.
                val expectedSha = Prefs.updateSha256(appCtx)
                if (apkUrlOverride.isBlank() && expectedSha.isNotBlank()) {
                    val actual = sha256Hex(tmp)
                    if (!actual.equals(expectedSha, ignoreCase = true)) {
                        tmp.delete()
                        throw IllegalStateException("arquivo não confere (sha256)")
                    }
                }
                val archive = appCtx.packageManager.getPackageArchiveInfo(
                    tmp.absolutePath, PackageManager.GET_META_DATA
                ) ?: throw IllegalStateException("arquivo não é um APK válido")
                if (archive.packageName != appCtx.packageName) {
                    tmp.delete()
                    throw IllegalStateException("APK de outro aplicativo")
                }
                val archiveCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    archive.longVersionCode.toInt()
                } else {
                    @Suppress("DEPRECATION") archive.versionCode
                }
                if (archiveCode <= currentVersionCode(appCtx)) {
                    tmp.delete()
                    throw IllegalStateException("essa já é a versão instalada")
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true); tmp.delete()
                }
                JarvisState.updateProgress = 100
                JarvisState.updateStatus = "atualização baixada — toque para instalar"
                downloading = false
                openInstaller(appCtx, target)
                onDone(true, "baixada")
            } catch (e: Exception) {
                downloading = false
                JarvisState.updateProgress = -1
                JarvisState.updateStatus = "falha no download (${e.message ?: "erro"})"
                onDone(false, e.message ?: "erro no download")
            }
        }
    }


    /**
     * v28 AUTOEVOLUÇÃO: decisão pura (testável) — só instala
     * sozinho se a evolução automática está ligada, a versão é
     * maior, o SHA confere, a assinatura é a mesma e é momento
     * ocioso (não no meio de conversa/comando).
     */
    fun shouldAutoInstall(
        currentCode: Int, availableCode: Int,
        shaOk: Boolean, signatureOk: Boolean,
        evolutionOn: Boolean, idle: Boolean
    ): Boolean = evolutionOn && idle && shaOk && signatureOk &&
        availableCode > currentCode

    /** Assinatura do APK baixado é a mesma do app instalado? */
    fun sameSignature(ctx: Context, apk: File): Boolean {
        return try {
            val pm = ctx.packageManager
            fun certs(info: android.content.pm.PackageInfo): Set<String> {
                val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.signingInfo?.apkContentsSigners?.toList().orEmpty()
                } else {
                    @Suppress("DEPRECATION") info.signatures?.toList().orEmpty()
                }
                return sigs.map { sig ->
                    MessageDigest.getInstance("SHA-256")
                        .digest(sig.toByteArray())
                        .joinToString("") { "%02x".format(it) }
                }.toSet()
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
            val installed = pm.getPackageInfo(ctx.packageName, flags)
            val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags)
                ?: return false
            val a = certs(installed)
            val b = certs(archive)
            a.isNotEmpty() && a == b
        } catch (_: Exception) {
            false
        }
    }

    /**
     * v28: baixa, confere SHA + pacote + assinatura + versão maior
     * e instala SOZINHO via PackageInstaller sem confirmação
     * (USER_ACTION_NOT_REQUIRED, Android 12+; a autorização única
     * de "instalar apps" é do Lucas, uma vez só). Se o Android/
     * Samsung pedir confirmação mesmo assim, o
     * InstallResultReceiver abre a tela uma vez e avisa honesto.
     * onDone(false, motivo) em qualquer divergência — nunca força.
     */
    fun downloadAndAutoInstall(
        ctx: Context,
        idleCheck: () -> Boolean,
        onDone: (Boolean, String) -> Unit
    ) {
        if (downloading) return
        val appCtx = ctx.applicationContext
        val url = Prefs.updateApkUrl(appCtx)
        if (url.isBlank() || !url.startsWith("https://")) {
            onDone(false, "sem link oficial de download")
            return
        }
        downloading = true
        thread(name = "jarvis-auto-update") {
            try {
                val dir = File(appCtx.cacheDir, "updates").apply { mkdirs() }
                val target = File(dir, "jarvis-update.apk")
                val tmp = File(dir, "jarvis-update.apk.tmp")
                downloadTo(url, tmp) { percent ->
                    JarvisState.updateProgress = percent
                }
                val expectedSha = Prefs.updateSha256(appCtx)
                val shaOk = expectedSha.isNotBlank() &&
                    sha256Hex(tmp).equals(expectedSha, ignoreCase = true)
                if (!shaOk) {
                    tmp.delete()
                    throw IllegalStateException("arquivo não confere (sha256)")
                }
                val archive = appCtx.packageManager.getPackageArchiveInfo(
                    tmp.absolutePath, PackageManager.GET_META_DATA
                ) ?: throw IllegalStateException("arquivo não é um APK válido")
                if (archive.packageName != appCtx.packageName) {
                    tmp.delete()
                    throw IllegalStateException("APK de outro aplicativo")
                }
                val archiveCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    archive.longVersionCode.toInt()
                } else {
                    @Suppress("DEPRECATION") archive.versionCode
                }
                val sigOk = sameSignature(appCtx, tmp)
                if (!sigOk) {
                    tmp.delete()
                    throw IllegalStateException("assinatura diferente, não instalo")
                }
                if (!shouldAutoInstall(
                        currentVersionCode(appCtx), archiveCode,
                        shaOk = true, signatureOk = true,
                        evolutionOn = Prefs.autoEvolution(appCtx),
                        idle = idleCheck()
                    )
                ) {
                    tmp.delete()
                    throw IllegalStateException(
                        if (archiveCode <= currentVersionCode(appCtx))
                            "essa já é a versão instalada"
                        else "momento não é ocioso ou evolução desligada"
                    )
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true); tmp.delete()
                }
                JarvisState.updateProgress = 100
                JarvisState.updateStatus = "instalando atualização sozinho…"
                downloading = false
                installSilently(appCtx, target)
                onDone(true, "instalando sozinho")
            } catch (e: Exception) {
                downloading = false
                JarvisState.updateProgress = -1
                JarvisState.updateStatus =
                    "autoatualização não rolou (${e.message ?: "erro"})"
                onDone(false, e.message ?: "erro na autoatualização")
            }
        }
    }

    /** Sessão PackageInstaller sem ação do usuário (Android 12+). */
    fun installSilently(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        ).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(
                    PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                )
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("jarvis-update.apk", 0, apk.length())
                    .use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
            }
            val intent = Intent(ctx, InstallResultReceiver::class.java)
                .setAction("com.wxzbuenoo.jarvis.INSTALL_RESULT")
            val pending = PendingIntent.getBroadcast(
                ctx, sessionId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(pending.intentSender)
        }
    }

    /** Abre o instalador do sistema; pede a permissão se ainda não tiver. */
    fun openInstaller(ctx: Context, apk: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !ctx.packageManager.canRequestPackageInstalls()
            ) {
                JarvisState.updateStatus =
                    "permita instalar pelo JARVIS e toque em baixar de novo"
                ctx.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${ctx.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            }
            val uri = Uri.parse(
                "content://${ctx.packageName}.fileprovider/jarvis-update.apk"
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        } catch (_: Exception) {
            JarvisState.updateStatus = "não consegui abrir o instalador"
        }
    }

    private fun httpGetText(url: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadTo(url: String, target: File, onProgress: (Int) -> Unit) {
        var current = url
        var redirects = 0
        while (true) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank() || ++redirects > 5) {
                    throw IllegalStateException("redirecionamento inválido")
                }
                current = URL(URL(current), location).toString()
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                throw IllegalStateException("servidor respondeu $code")
            }
            val total = conn.contentLengthLong
            var read = 0L
            conn.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        read += n
                        onProgress(
                            if (total > 0) (read * 100 / total).toInt().coerceIn(0, 100)
                            else -1
                        )
                    }
                }
            }
            conn.disconnect()
            return
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
