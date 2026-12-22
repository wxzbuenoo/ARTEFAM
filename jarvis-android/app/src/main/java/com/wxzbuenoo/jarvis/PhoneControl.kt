package com.wxzbuenoo.jarvis

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.Process
import android.os.SystemClock
import android.view.KeyEvent
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import java.text.Normalizer
import java.util.Locale

/**
 * Controle do celular (v10), pedido do Lucas: "total acesso a tudo do
 * celular tipo ativar não perturbe lanterna e isso".
 *
 * Limite honesto: o Android NÃO dá acesso total a um app comum, e nada
 * aqui contorna segurança. O que dá para fazer direto (lanterna, volume,
 * brilho com permissão, não perturbe com permissão especial, abrir apps,
 * alarme, câmera, localização com permissão, bateria/armazenamento) é
 * feito; o que o sistema reserva (Wi-Fi, modo avião, conectar Bluetooth)
 * abre a tela certa para o Lucas tocar; ligar/mandar WhatsApp/SMS sempre
 * abre a tela de confirmação — nunca liga nem envia sozinho.
 */
object PhoneControl {

    private fun norm(text: String): String =
        Normalizer.normalize(text.lowercase(Locale("pt", "BR")), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun open(ctx: Context, intent: Intent): Boolean = try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) {
        false
    }

    // ---------- Lanterna ----------

    @Volatile var torchOn: Boolean = false
        private set

    fun setTorch(ctx: Context, on: Boolean): String {
        return try {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull { camId ->
                cm.getCameraCharacteristics(camId)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "Este celular não tem lanterna, senhor."
            cm.setTorchMode(id, on)
            torchOn = on
            if (on) "Lanterna ligada, senhor." else "Lanterna desligada, senhor."
        } catch (_: Exception) {
            "Não consegui mexer na lanterna agora, senhor."
        }
    }

    fun toggleTorch(ctx: Context): String = setTorch(ctx, !torchOn)

    // ---------- Não perturbe ----------

    fun dndGranted(ctx: Context): Boolean =
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .isNotificationPolicyAccessGranted

    fun setDnd(ctx: Context, on: Boolean): String {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            // Permissão especial do Android: só o Lucas pode conceder,
            // na tela do sistema. Abrimos a tela certa e explicamos.
            open(ctx, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return "Preciso da sua permissão especial para o não perturbe, " +
                "senhor. Abri a tela: toque em JARVIS e permita."
        }
        return try {
            nm.setInterruptionFilter(
                if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
            if (on) "Não perturbe ligado, senhor."
            else "Não perturbe desligado, senhor."
        } catch (_: Exception) {
            "Não consegui mudar o não perturbe agora, senhor."
        }
    }

    fun dndOn(ctx: Context): Boolean =
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL

    // ---------- Volume ----------

    fun volume(ctx: Context, action: String, percent: Int?): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return try {
            when {
                percent != null -> {
                    val target = (max * percent.coerceIn(0, 100) / 100f).toInt()
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                }
                action == "max" ->
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0)
                action == "mute" ->
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                action == "down" -> am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0
                )
                else -> am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0
                )
            }
            val now = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val pct = if (max > 0) now * 100 / max else 0
            "Volume em $pct%, senhor."
        } catch (_: Exception) {
            "Não consegui mudar o volume agora, senhor."
        }
    }

    // ---------- Brilho ----------

    fun brightness(ctx: Context, up: Boolean?, percent: Int?): String {
        if (!Settings.System.canWrite(ctx)) {
            open(
                ctx,
                Intent(
                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:${ctx.packageName}")
                )
            )
            return "Preciso da permissão de alterar configurações para o " +
                "brilho, senhor. Abri a tela: permita o JARVIS."
        }
        return try {
            val current = Settings.System.getInt(
                ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128
            )
            val target = when {
                percent != null -> (255 * percent.coerceIn(0, 100) / 100f).toInt()
                up == true -> (current + 64).coerceAtMost(255)
                up == false -> (current - 64).coerceAtLeast(10)
                else -> current
            }.coerceIn(10, 255)
            Settings.System.putInt(
                ctx.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            Settings.System.putInt(
                ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, target
            )
            "Brilho em ${target * 100 / 255}%, senhor."
        } catch (_: Exception) {
            "Não consegui mudar o brilho agora, senhor."
        }
    }

    // ---------- Wi-Fi / modo avião (Android não deixa direto) ----------

    fun openWifi(ctx: Context): String {
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            open(ctx, Intent(Settings.Panel.ACTION_WIFI))
        } else {
            open(ctx, Intent(Settings.ACTION_WIFI_SETTINGS))
        }
        return if (ok) {
            "Abri o Wi-Fi, senhor. O Android não deixa eu ligar direto: " +
                "é um toque seu aí."
        } else "Não consegui abrir o Wi-Fi, senhor."
    }

    fun openAirplane(ctx: Context): String {
        val ok = open(ctx, Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS))
        return if (ok) {
            "Abri o modo avião, senhor. O Android não deixa eu ligar " +
                "direto: é um toque seu aí."
        } else "Não consegui abrir o modo avião, senhor."
    }

    // ---------- Abrir aplicativos pelo nome ----------

    private val aliases = mapOf(
        "youtube" to "com.google.android.youtube",
        "whatsapp" to "com.whatsapp",
        "instagram" to "com.instagram.android",
        "chrome" to "com.android.chrome",
        "spotify" to "com.spotify.music",
        "tiktok" to "com.zhiliaoapp.musically",
        "mercado livre" to "com.mercadolibre",
        "shopee" to "com.shopee.br",
        "inter" to "br.com.intermedium",
        "banco inter" to "br.com.intermedium",
        "gmail" to "com.google.android.gm",
        "maps" to "com.google.android.apps.maps",
        "mapa" to "com.google.android.apps.maps",
        "fotos" to "com.google.android.apps.photos",
        "galeria" to "com.google.android.apps.photos",
        "roblox" to "com.roblox.client",
        "free fire" to "com.dts.freefireth"
    )

    fun openApp(ctx: Context, rawName: String): String {
        val name = norm(rawName).removePrefix("o ").removePrefix("a ")
            .removePrefix("aplicativo ").removePrefix("app ").trim()
        if (name.isBlank()) return "Abrir qual aplicativo, senhor?"
        // Apelido conhecido primeiro.
        aliases[name]?.let { pkg ->
            ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { launch ->
                if (open(ctx, launch)) return "Abrindo $name, senhor."
            }
        }
        // Procura entre os apps da tela inicial pelo nome parecido.
        return try {
            val main = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = ctx.packageManager.queryIntentActivities(main, 0)
            val match = apps.firstOrNull {
                norm(it.loadLabel(ctx.packageManager).toString()) == name
            } ?: apps.firstOrNull {
                norm(it.loadLabel(ctx.packageManager).toString()).contains(name)
            } ?: apps.firstOrNull {
                name.contains(norm(it.loadLabel(ctx.packageManager).toString()))
            }
            if (match == null) {
                "Não achei o aplicativo $name, senhor."
            } else {
                val launch = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(
                        match.activityInfo.packageName, match.activityInfo.name
                    )
                if (open(ctx, launch)) {
                    "Abrindo ${match.loadLabel(ctx.packageManager)}, senhor."
                } else "Não consegui abrir o $name, senhor."
            }
        } catch (_: Exception) {
            "Não consegui abrir o $name, senhor."
        }
    }

    // ---------- Contatos: ligar / WhatsApp / SMS (só com confirmação) ----------

    fun hasContactsPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    /** Telefone do contato pelo nome, ou null. Exige permissão de contatos. */
    fun findContactPhone(ctx: Context, rawName: String): Pair<String, String>? {
        if (!hasContactsPermission(ctx)) return null
        val name = norm(rawName)
        if (name.isBlank()) return null
        return try {
            val cursor = ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null, null, null
            ) ?: return null
            var found: Pair<String, String>? = null
            cursor.use {
                while (it.moveToNext()) {
                    val display = it.getString(0).orEmpty()
                    val number = it.getString(1).orEmpty()
                    if (norm(display).contains(name) ||
                        name.contains(norm(display))
                    ) {
                        found = display to number
                        break
                    }
                }
            }
            found
        } catch (_: Exception) {
            null
        }
    }

    /** Todos os contatos que batem com o nome (pra desambiguar). */
    fun findContacts(ctx: Context, rawName: String): List<Pair<String, String>> {
        if (!hasContactsPermission(ctx)) return emptyList()
        val name = norm(rawName)
        if (name.isBlank()) return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        try {
            val cursor = ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null, null, null
            ) ?: return emptyList()
            cursor.use {
                while (it.moveToNext()) {
                    val display = it.getString(0).orEmpty()
                    val number = it.getString(1).orEmpty()
                    if (display.isBlank() || number.isBlank()) continue
                    if (norm(display).contains(name) ||
                        name.contains(norm(display))
                    ) {
                        if (out.none { o -> o.first == display }) {
                            out.add(display to number)
                        }
                    }
                }
            }
        } catch (_: Exception) { }
        // Nome exato primeiro.
        return out.sortedByDescending { norm(it.first) == name }
    }

    fun hasCallPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Liga DE VERDADE. Só é chamado depois da autorização falada
     * do Lucas na hora ("liga"/"autorizo"). Sem permissão de
     * telefone, abre o discador com o número (ele toca em ligar).
     * Devolve true se a chamada saiu direto.
     */
    fun callNow(ctx: Context, number: String): Boolean {
        if (!hasCallPermission(ctx)) {
            open(ctx, Intent(Intent.ACTION_DIAL,
                Uri.parse("tel:$number")))
            return false
        }
        return open(
            ctx,
            Intent(Intent.ACTION_CALL, Uri.parse("tel:$number"))
        )
    }

    /** Abre o discador já com o número: quem liga é o Lucas, no toque. */
    fun dial(ctx: Context, rawName: String): String {
        val contact = findContactPhone(ctx, rawName)
        if (contact == null) {
            open(ctx, Intent(Intent.ACTION_DIAL))
            return if (!hasContactsPermission(ctx)) {
                "Abri o telefone, senhor. Para eu achar o contato pelo " +
                    "nome, permita os contatos no painel, em Mais opções."
            } else {
                "Não achei ${rawName.trim()} nos contatos, senhor. " +
                    "Abri o telefone para o senhor discar."
            }
        }
        val ok = open(
            ctx,
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:${contact.second}"))
        )
        return if (ok) {
            "Pronto para ligar para ${contact.first}, senhor. " +
                "É só tocar em ligar."
        } else "Não consegui abrir o telefone, senhor."
    }

    /**
     * Abre a conversa no WhatsApp com a mensagem pronta. NUNCA envia
     * sozinho: quem aperta enviar é o Lucas.
     */
    fun whatsapp(ctx: Context, rawName: String, message: String): String {
        val contact = findContactPhone(ctx, rawName)
        if (contact == null) {
            val opened = openApp(ctx, "whatsapp")
            return if (!hasContactsPermission(ctx)) {
                "Abri o WhatsApp, senhor. Para eu achar o contato pelo " +
                    "nome, permita os contatos no painel, em Mais opções."
            } else if (opened.startsWith("Abrindo")) {
                "Não achei ${rawName.trim()} nos contatos, senhor. " +
                    "Abri o WhatsApp para o senhor escolher."
            } else opened
        }
        val digits = contact.second.filter { it.isDigit() }
        val full = if (digits.startsWith("55")) digits else "55$digits"
        val url = "https://wa.me/$full" +
            if (message.isNotBlank()) "?text=${Uri.encode(message)}" else ""
        val ok = open(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        return if (ok) {
            "Conversa com ${contact.first} aberta, senhor. " +
                "Confira e toque em enviar."
        } else "Não consegui abrir o WhatsApp, senhor."
    }

    /** Abre o SMS pronto para conferir. NUNCA envia sozinho. */
    fun sms(ctx: Context, rawName: String, message: String): String {
        val contact = findContactPhone(ctx, rawName)
        val uri = if (contact != null) {
            Uri.parse("smsto:${contact.second}")
        } else Uri.parse("smsto:")
        val intent = Intent(Intent.ACTION_SENDTO, uri)
            .putExtra("sms_body", message)
        val ok = open(ctx, intent)
        return when {
            !ok -> "Não consegui abrir as mensagens, senhor."
            contact != null ->
                "Mensagem para ${contact.first} pronta, senhor. " +
                    "Confira e toque em enviar."
            !hasContactsPermission(ctx) ->
                "Abri as mensagens, senhor. Para eu achar o contato pelo " +
                    "nome, permita os contatos no painel, em Mais opções."
            else ->
                "Não achei ${rawName.trim()} nos contatos, senhor. " +
                    "Abri as mensagens para o senhor escolher."
        }
    }

    // ---------- Alarme / despertador ----------

    fun setAlarm(ctx: Context, hour: Int, minute: Int): String {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            .putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            .putExtra(AlarmClock.EXTRA_MESSAGE, "JARVIS")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        val ok = open(ctx, intent)
        return if (ok) {
            "Alarme para ${"%02d".format(hour)}:${"%02d".format(minute)} " +
                "pronto, senhor. Confira e confirme na tela."
        } else "Não consegui abrir o despertador, senhor."
    }

    fun openAlarms(ctx: Context): String {
        val ok = open(ctx, Intent(AlarmClock.ACTION_SHOW_ALARMS))
        return if (ok) "Despertador aberto, senhor."
        else "Não consegui abrir o despertador, senhor."
    }

    // ---------- Câmera ----------

    fun openCamera(ctx: Context): String {
        val ok = open(ctx, Intent(MediaStore.ACTION_IMAGE_CAPTURE)) ||
            open(ctx, Intent("android.media.action.STILL_IMAGE_CAMERA"))
        return if (ok) {
            "Câmera aberta, senhor. É só tocar para tirar a foto."
        } else "Não consegui abrir a câmera, senhor."
    }

    // ---------- Localização ----------

    fun hasLocationPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun whereAmI(ctx: Context): String {
        if (!hasLocationPermission(ctx)) {
            return "Preciso da permissão de localização, senhor. " +
                "Permita no painel, em Mais opções, Controle do celular."
        }
        return try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE)
                as LocationManager
            val providers = listOf(
                LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            val location = providers.mapNotNull { provider ->
                try {
                    @Suppress("MissingPermission")
                    lm.getLastKnownLocation(provider)
                } catch (_: Exception) {
                    null
                }
            }.maxByOrNull { it.time }
            if (location == null) {
                open(
                    ctx,
                    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                )
                "Ainda sem localização, senhor. Confira se a localização " +
                    "está ligada: abri a tela para o senhor."
            } else {
                val lat = "%.5f".format(Locale.US, location.latitude)
                val lng = "%.5f".format(Locale.US, location.longitude)
                open(
                    ctx,
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("geo:$lat,$lng?q=$lat,$lng")
                    )
                )
                "O senhor está perto de $lat, $lng. Abri no mapa, senhor."
            }
        } catch (_: Exception) {
            "Não consegui ler a localização agora, senhor."
        }
    }

    // ---------- Consumo real (v32) ----------
    // "JARVIS, quanto você tá gastando de memória": números medidos
    // na hora, linguagem simples. Nada estimado/inventado.

    private fun fmtMb(bytes: Long): String {
        val mb = bytes / 1_000_000.0
        return if (mb >= 1000) {
            "%.1f GB".format(Locale("pt", "BR"), mb / 1000)
        } else {
            "%.0f MB".format(Locale("pt", "BR"), mb)
        }
    }

    private fun dirSize(file: java.io.File?): Long {
        if (file == null || !file.exists()) return 0
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { dirSize(it) } ?: 0
    }

    /** Linha curta pro painel + fala completa do consumo. */
    fun usageReport(ctx: Context, batteryPercent: Int): Pair<String, String> {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE)
            as ActivityManager
        val mem = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mem)
        // RAM do próprio processo JARVIS (PSS total, em KB).
        val dbg = Debug.MemoryInfo()
        Debug.getMemoryInfo(dbg)
        val jarvisRam = dbg.totalPss.toLong() * 1024
        // Armazenamento do JARVIS: dados + cache + o próprio APK.
        var jarvisDisk = dirSize(ctx.filesDir) + dirSize(ctx.cacheDir) +
            dirSize(ctx.getExternalFilesDir(null))
        try {
            jarvisDisk += java.io.File(
                ctx.applicationInfo.sourceDir).length()
        } catch (_: Exception) { }
        val stat = StatFs(Environment.getDataDirectory().path)
        // Processamento: tempo de CPU do processo desde que ligou.
        val cpuSec = Process.getElapsedCpuTime() / 1000
        val cores = Runtime.getRuntime().availableProcessors()
        val battery = if (batteryPercent >= 0) {
            " Bateria em $batteryPercent%."
        } else ""
        val panel = "RAM ${fmtMb(jarvisRam)} · livre " +
            "${fmtMb(mem.availMem)} de ${fmtMb(mem.totalMem)} · " +
            "ocupo ${fmtMb(jarvisDisk)} · disco livre " +
            fmtMb(stat.availableBytes) +
            if (batteryPercent >= 0) " · bateria $batteryPercent%" else ""
        val speech = "Tô usando ${fmtMb(jarvisRam)} de memória, " +
            "senhor, e sobra ${fmtMb(mem.availMem)} livre de " +
            "${fmtMb(mem.totalMem)} do celular. De espaço eu ocupo " +
            "${fmtMb(jarvisDisk)} e sobra ${fmtMb(stat.availableBytes)} " +
            "livre. Processamento: $cores núcleos, já usei " +
            "${cpuSec / 60} minutos de CPU desde que liguei.$battery"
        return panel to speech
    }

    // ---------- Spotify (v32) ----------
    // "tocar minha playlist de curtidos": abre as Músicas Curtidas
    // pelo link oficial e manda o play. Sem login/toque do Spotify
    // ele abre na tela certa e o Lucas toca uma vez.

    fun spotifyLiked(ctx: Context): String {
        val pkg = "com.spotify.music"
        val installed = try {
            ctx.packageManager.getPackageInfo(pkg, 0); true
        } catch (_: Exception) { false }
        if (!installed) {
            val web = open(ctx, Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://open.spotify.com/collection/tracks")))
            return if (web) {
                "Spotify não instalado aqui, senhor. Abri suas " +
                    "curtidas no navegador; entre na conta e toque " +
                    "em tocar."
            } else "Não achei o Spotify neste celular, senhor."
        }
        val opened = open(ctx, Intent(
            Intent.ACTION_VIEW, Uri.parse("spotify:collection:tracks")
        ).setPackage(pkg)) || open(ctx, Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://open.spotify.com/collection/tracks")
        ).setPackage(pkg))
        if (!opened) return "Não consegui abrir o Spotify, senhor."
        // Play depois que a tela carrega (tecla de mídia oficial).
        Thread {
            try {
                Thread.sleep(2_200)
                mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY)
            } catch (_: Exception) { }
        }.apply { isDaemon = true; start() }
        return "Suas músicas curtidas no Spotify, senhor. Se não " +
            "começar sozinho, é um toque no play."
    }

    fun mediaKey(ctx: Context, keyCode: Int): Boolean = try {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE)
            as AudioManager
        am.dispatchMediaKeyEvent(
            KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(
            KeyEvent(KeyEvent.ACTION_UP, keyCode))
        true
    } catch (_: Exception) {
        false
    }

    // ---------- Bateria e armazenamento ----------

    fun storageText(): String {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val freeGb = stat.availableBytes / 1_000_000_000.0
            val totalGb = stat.totalBytes / 1_000_000_000.0
            "Espaço livre: ${"%.1f".format(Locale("pt", "BR"), freeGb)} GB " +
                "de ${"%.0f".format(Locale("pt", "BR"), totalGb)} GB"
        } catch (_: Exception) {
            "espaço ilegível"
        }
    }

    // ---------- Notificações (só se o Lucas autorizar) ----------

    fun notificationAccessGranted(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(
            ctx.contentResolver, "enabled_notification_listeners"
        ).orEmpty()
        return enabled.contains(ctx.packageName)
    }

    fun openNotificationAccess(ctx: Context): String {
        val ok = open(ctx, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        return if (ok) {
            "Abri a tela de acesso a notificações, senhor. Só ligue o " +
                "JARVIS se o senhor quiser que eu leia suas notificações."
        } else "Não consegui abrir essa tela, senhor."
    }
}
