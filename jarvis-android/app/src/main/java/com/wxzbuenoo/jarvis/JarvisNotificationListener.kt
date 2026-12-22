package com.wxzbuenoo.jarvis

import android.app.Notification
import android.app.NotificationManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Leitura de notificações — SÓ funciona se o Lucas autorizar o acesso
 * nas configurações do Android (o sistema pede a confirmação dele).
 * Sem essa autorização, este serviço nunca é ligado pelo Android e o
 * JARVIS não vê notificação nenhuma.
 *
 * v17: aviso instantâneo. Quando chega notificação de verdade, entra
 * na fila para o JARVIS avisar falado na hora, curto: "Chegou
 * mensagem no WhatsApp, senhor." Filtros para não virar spam:
 * - ignora o próprio JARVIS, sistema, notificações fixas/grupo e
 *   silenciosas (importância baixa);
 * - mesma conversa repetida em 25s não avisa de novo;
 * - só nome do app e de quem mandou — nunca lê o conteúdo no aviso
 *   e nunca responde sozinho.
 * Interruptor no painel (Prefs.notifyInstant) e respeito ao não
 * perturbe ficam no serviço que fala.
 */
class JarvisNotificationListener : NotificationListenerService() {

    private val recent = mutableMapOf<String, Long>()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName || pkg == "android" ||
            pkg == "com.android.systemui"
        ) return
        // Fixas (música tocando, download) e resumo de grupo: não avisa.
        if (sbn.isOngoing) return
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (notification.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        // Silenciosas/importância baixa: não avisa.
        try {
            val ranking = Ranking()
            if (currentRanking?.getRanking(sbn.key, ranking) == true &&
                ranking.importance <= NotificationManager.IMPORTANCE_LOW
            ) return
        } catch (_: Exception) { /* sem ranking: segue pelos outros filtros */ }

        val extras = notification.extras
        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val text = extras.getCharSequence("android.text")?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val app = try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(pkg, 0)
            ).toString()
        } catch (_: Exception) {
            pkg
        }
        JarvisState.addNotification(
            listOf(app, title, text).filter { it.isNotBlank() }
                .joinToString(": ")
        )
        // v31: central de mensagens (WhatsApp/Facebook/Messenger/
        // Instagram...) com a ação oficial de responder da
        // notificação. Conteúdo só é lido quando ele pede.
        if (Messages.isSocial(pkg)) {
            val reply = notification.actions?.firstOrNull { a ->
                a.remoteInputs?.isNotEmpty() == true
            }
            val big = extras.getCharSequence("android.bigText")
                ?.toString().orEmpty()
            Messages.add(
                Messages.Msg(
                    app = Messages.appName(pkg, app),
                    pkg = pkg,
                    sender = title,
                    text = big.ifBlank { text },
                    at = sbn.postTime,
                    openIntent = notification.contentIntent,
                    replyAction = reply
                )
            )
        }

        if (!Prefs.notifyInstant(this)) return
        // Anti-spam: mesma conversa/app em 25s não repete o aviso.
        val key = "$pkg|$title"
        val now = System.currentTimeMillis()
        val last = recent[key] ?: 0L
        if (now - last < 25_000L) return
        recent[key] = now
        if (recent.size > 60) {
            recent.entries.removeAll { now - it.value > 120_000L }
        }
        JarvisState.queueInstant(app, title)
    }

    override fun onListenerConnected() {
        JarvisState.notificationsAllowed = true
        // Não avisa as antigas de uma vez: só guarda para "ler
        // notificações". Aviso instantâneo é só para as novas.
        try {
            activeNotifications?.forEach { sbn ->
                val notification = sbn?.notification ?: return@forEach
                val extras = notification.extras
                val title = extras.getCharSequence("android.title")?.toString().orEmpty()
                val text = extras.getCharSequence("android.text")?.toString().orEmpty()
                if (title.isBlank() && text.isBlank()) return@forEach
                val app = try {
                    packageManager.getApplicationLabel(
                        packageManager.getApplicationInfo(sbn.packageName, 0)
                    ).toString()
                } catch (_: Exception) {
                    sbn.packageName
                }
                JarvisState.addNotification(
                    listOf(app, title, text).filter { it.isNotBlank() }
                        .joinToString(": ")
                )
            }
        } catch (_: Exception) { /* sem acesso ainda */ }
    }

    override fun onListenerDisconnected() {
        JarvisState.notificationsAllowed = false
    }
}
