package com.wxzbuenoo.jarvis

import android.app.admin.DevicePolicyManager
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.Settings
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Diagnóstico de segurança (v12), honesto: um app comum NÃO é antivírus
 * de verdade e não pode apagar vírus. Quem detecta vírus é o Play Protect
 * do Google. O JARVIS aponta sinais suspeitos (app fora da Play Store,
 * permissão perigosa, acessibilidade, sobrepor tela, admin etc.), mostra
 * em linguagem simples e abre a tela certa para o Lucas decidir.
 * Nada é apagado sozinho; desinstalar sempre confirma na tela do sistema.
 */
object SecurityCheck {

    data class Finding(
        val title: String,
        val detail: String,
        val packageName: String? = null
    )

    data class DownloadItem(val name: String, val sizeMb: Long, val dateText: String)

    data class Report(
        val findings: List<Finding>,
        val summaryLines: List<String>,
        val downloads: List<DownloadItem>,
        val cacheMb: Long,
        val spoken: String
    )

    private val dangerousPermissions = mapOf(
        "android.permission.READ_SMS" to "ler SMS",
        "android.permission.RECEIVE_SMS" to "receber SMS",
        "android.permission.SEND_SMS" to "enviar SMS",
        "android.permission.READ_CALL_LOG" to "ler registro de ligações",
        "android.permission.PROCESS_OUTGOING_CALLS" to "ver ligações que saem",
        "android.permission.BIND_ACCESSIBILITY_SERVICE" to "acessibilidade",
        "android.permission.SYSTEM_ALERT_WINDOW" to "sobrepor a tela",
        "android.permission.REQUEST_INSTALL_PACKAGES" to "instalar outros apps",
        "android.permission.BIND_DEVICE_ADMIN" to "administrador do aparelho"
    )

    private val sensitivePermissions = mapOf(
        "android.permission.RECORD_AUDIO" to "microfone",
        "android.permission.CAMERA" to "câmera",
        "android.permission.ACCESS_FINE_LOCATION" to "localização",
        "android.permission.ACCESS_COARSE_LOCATION" to "localização"
    )

    fun scan(context: Context): Report {
        val pm = context.packageManager
        val findings = mutableListOf<Finding>()
        val summary = mutableListOf<String>()

        val packages: List<PackageInfo> = try {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        } catch (_: Exception) {
            emptyList()
        }
        val userApps = packages.filter { info ->
            val app = info.applicationInfo ?: return@filter false
            app.packageName != context.packageName &&
                (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0 &&
                (app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        }
        summary += "Aplicativos instalados por você: ${userApps.size}"

        fun label(info: PackageInfo): String =
            info.applicationInfo?.loadLabel(pm)?.toString()
                ?: info.packageName

        // 1) Apps fora da Play Store
        val sideloaded = userApps.filter { info ->
            val installer = installerOf(context, info.packageName)
            installer != "com.android.vending" &&
                installer != "com.google.android.packageinstaller" &&
                installer != "com.android.packageinstaller"
        }
        // Instalador nulo/desconhecido também conta como fora da loja,
        // mas o próprio JARVIS é excluído acima.
        sideloaded.take(12).forEach { info ->
            findings += Finding(
                "Fora da Play Store: ${label(info)}",
                "Instalado sem passar pela loja oficial. Se você não " +
                    "reconhece, vale desinstalar.",
                info.packageName
            )
        }
        if (sideloaded.size > 12) {
            summary += "E mais ${sideloaded.size - 12} apps fora da Play Store."
        }

        // 2) Permissões perigosas concedidas
        userApps.forEach { info ->
            val requested = info.requestedPermissions ?: return@forEach
            val flags = info.requestedPermissionsFlags
            val grantedDangerous = requested.indices.mapNotNull { i ->
                val perm = requested[i]
                val granted = flags != null && i < flags.size &&
                    (flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
                if (granted && dangerousPermissions.containsKey(perm)) {
                    dangerousPermissions[perm]
                } else null
            }.distinct()
            if (grantedDangerous.isNotEmpty() &&
                findings.none { it.packageName == info.packageName }
            ) {
                findings += Finding(
                    "Permissão perigosa: ${label(info)}",
                    "Pode ${grantedDangerous.joinToString(", ")}. " +
                        "Só mantenha se você confia e usa.",
                    info.packageName
                )
            }
        }

        // 3) Acessibilidade ligada (pode ler a tela e tocar por você)
        enabledPackages(
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        ).filter { it != context.packageName }.forEach { pkg ->
            findings += Finding(
                "Acessibilidade ligada: ${labelOf(pm, pkg)}",
                "Pode ler o que aparece na tela e tocar por você. " +
                    "Só deixe ligado se foi você que ativou.",
                pkg
            )
        }

        // 4) Ler notificações
        enabledPackages(
            Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            )
        ).filter { it != context.packageName }.forEach { pkg ->
            if (findings.none { it.packageName == pkg }) {
                findings += Finding(
                    "Lê suas notificações: ${labelOf(pm, pkg)}",
                    "Vê o conteúdo das notificações, incluindo códigos. " +
                        "Só deixe se você autorizou.",
                    pkg
                )
            }
        }

        // 5) Administrador do aparelho (difícil de desinstalar)
        try {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE)
                as? DevicePolicyManager
            dpm?.activeAdmins.orEmpty().map { it.packageName }
                .distinct()
                .filter { it != context.packageName }
                .forEach { pkg ->
                    if (findings.none { it.packageName == pkg }) {
                        findings += Finding(
                            "Administrador do aparelho: ${labelOf(pm, pkg)}",
                            "App com poder de administrador é difícil de " +
                                "desinstalar. Confira se foi você que ativou.",
                            pkg
                        )
                    }
                }
        } catch (_: Exception) { }

        // 6) Sobrepor a tela (janela por cima dos outros apps)
        try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE)
                as? AppOpsManager
            if (appOps != null) {
                userApps.forEach { info ->
                    val app = info.applicationInfo ?: return@forEach
                    @Suppress("DEPRECATION")
                    val mode = appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                        app.uid, app.packageName
                    )
                    if (mode == AppOpsManager.MODE_ALLOWED &&
                        findings.none { it.packageName == app.packageName }
                    ) {
                        findings += Finding(
                            "Sobrepõe a tela: ${label(info)}",
                            "Pode mostrar janela por cima de outros apps. " +
                                "Só mantenha se você usa esse recurso.",
                            app.packageName
                        )
                    }
                }
            }
        } catch (_: Exception) { }

        // 7) Microfone / câmera / localização (resumo, sem assustar)
        sensitivePermissions.forEach { (perm, name) ->
            val count = userApps.count { info ->
                val requested = info.requestedPermissions ?: return@count false
                val flags = info.requestedPermissionsFlags
                requested.indices.any { i ->
                    requested[i] == perm && flags != null && i < flags.size &&
                        (flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
                }
            }
            if (count > 0) summary += "Apps com acesso a $name: $count"
        }

        // 8) Armazenamento, bateria, sistema
        try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val total = stat.totalBytes
            val free = stat.availableBytes
            if (total > 0) {
                val usedPct = ((total - free) * 100 / total).toInt()
                summary += "Armazenamento: $usedPct% usado " +
                    "(${free / (1024 * 1024 * 1024)} GB livres)"
                if (usedPct >= 90) {
                    findings += Finding(
                        "Armazenamento quase cheio",
                        "$usedPct% usado. Celular cheio fica lento e " +
                            "pode travar atualização. Veja os arquivos " +
                            "grandes abaixo."
                    )
                }
            }
        } catch (_: Exception) { }

        try {
            val bm = context.getSystemService(Context.BATTERY_SERVICE)
                as? BatteryManager
            val level = bm?.getIntProperty(
                BatteryManager.BATTERY_PROPERTY_CAPACITY
            ) ?: -1
            if (level in 0..100) summary += "Bateria agora: $level%"
        } catch (_: Exception) { }

        summary += "Android ${Build.VERSION.RELEASE} " +
            "(atualização de segurança ${Build.VERSION.SECURITY_PATCH})"
        if (Build.VERSION.SDK_INT < 31) {
            findings += Finding(
                "Sistema antigo",
                "Android ${Build.VERSION.RELEASE} já não recebe " +
                    "correções novas. Veja se há atualização em " +
                    "Configurações do celular."
            )
        }

        val downloads = bigDownloads(context)
        val cacheMb = dirSizeMb(context.cacheDir) +
            dirSizeMb(context.externalCacheDir)

        val spoken = if (findings.isEmpty()) {
            "Verificação feita, senhor. Nenhum sinal suspeito encontrado. " +
                "Para vírus de verdade, rode o Play Protect no painel."
        } else {
            "Verificação feita, senhor. ${findings.size} " +
                (if (findings.size == 1) "ponto" else "pontos") +
                " de atenção. O principal: ${findings.first().title}. " +
                "Detalhes no painel, em Segurança do celular."
        }
        JarvisState.addLog(
            "Segurança: ${findings.size} ponto(s) de atenção"
        )
        return Report(findings, summary, downloads, cacheMb, spoken)
    }

    private fun installerOf(context: Context, pkg: String): String? {
        return try {
            if (Build.VERSION.SDK_INT >= 30) {
                context.packageManager.getInstallSourceInfo(pkg)
                    .installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(pkg)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun labelOf(pm: PackageManager, pkg: String): String = try {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }

    private fun enabledPackages(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(':').mapNotNull { part ->
            val component = ComponentName.unflattenFromString(part.trim())
            component?.packageName ?: part.substringBefore('/').trim()
                .takeIf { it.contains('.') }
        }.distinct()
    }

    private fun dirSizeMb(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0
        var total = 0L
        try {
            dir.walkTopDown().forEach { if (it.isFile) total += it.length() }
        } catch (_: Exception) { }
        return total / (1024 * 1024)
    }

    /** Limpeza segura: só o cache do próprio JARVIS. */
    fun clearOwnCache(context: Context): Long {
        val before = dirSizeMb(context.cacheDir) +
            dirSizeMb(context.externalCacheDir)
        listOf(context.cacheDir, context.externalCacheDir).forEach { dir ->
            try {
                dir?.listFiles()?.forEach { it.deleteRecursively() }
            } catch (_: Exception) { }
        }
        return before
    }

    private fun bigDownloads(context: Context): List<DownloadItem> {
        if (Build.VERSION.SDK_INT < 29) return emptyList()
        val items = mutableListOf<DownloadItem>()
        try {
            val uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val projection = arrayOf(
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE,
                MediaStore.Downloads.DATE_ADDED
            )
            context.contentResolver.query(
                uri, projection, null, null,
                "${MediaStore.Downloads.SIZE} DESC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndexOrThrow(
                    MediaStore.Downloads.DISPLAY_NAME
                )
                val sizeIdx = cursor.getColumnIndexOrThrow(
                    MediaStore.Downloads.SIZE
                )
                val dateIdx = cursor.getColumnIndexOrThrow(
                    MediaStore.Downloads.DATE_ADDED
                )
                val fmt = SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR"))
                val oldLimit = System.currentTimeMillis() / 1000 -
                    90L * 24 * 3600
                while (cursor.moveToNext() && items.size < 5) {
                    val size = cursor.getLong(sizeIdx)
                    val added = cursor.getLong(dateIdx)
                    if (size >= 100L * 1024 * 1024 || added in 1 until oldLimit) {
                        items += DownloadItem(
                            cursor.getString(nameIdx) ?: "arquivo",
                            size / (1024 * 1024),
                            if (added > 0) fmt.format(Date(added * 1000))
                            else "sem data"
                        )
                    }
                }
            }
        } catch (_: Exception) { }
        return items
    }

    /** Abre a verificação oficial do Play Protect (Google Play). */
    fun openPlayProtect(context: Context) {
        val candidates = listOf(
            Intent().setClassName(
                "com.android.vending",
                "com.google.android.finsky.verifier.impl" +
                    ".VerifyAppsSettingsActivity"
            ),
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse("market://details?id=com.android.vending")
            ).setPackage("com.android.vending"),
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse(
                    "https://play.google.com/store/apps/details" +
                        "?id=com.android.vending"
                )
            )
        )
        for (intent in candidates) {
            try {
                context.startActivity(
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            } catch (_: Exception) { }
        }
    }

    fun openAppSettings(context: Context, pkg: String) {
        try {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$pkg")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) { }
    }

    /** Abre a tela de desinstalar; quem confirma é o Lucas. */
    fun openUninstall(context: Context, pkg: String) {
        try {
            context.startActivity(
                Intent(
                    Intent.ACTION_DELETE,
                    Uri.parse("package:$pkg")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            openAppSettings(context, pkg)
        }
    }

    fun openDownloads(context: Context) {
        try {
            context.startActivity(
                Intent("android.intent.action.VIEW_DOWNLOADS")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) { }
    }
}
