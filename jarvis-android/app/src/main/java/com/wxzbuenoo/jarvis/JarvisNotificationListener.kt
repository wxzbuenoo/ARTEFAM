package com.wxzbuenoo.jarvis

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Leitura de notificações (v10) — SÓ funciona se o Lucas autorizar o
 * acesso nas configurações do Android (o sistema pede a confirmação
 * dele). Sem essa autorização, este serviço nunca é ligado pelo Android
 * e o JARVIS não vê notificação nenhuma. Guarda só as últimas, na
 * memória do aparelho, para ele pedir "ler notificações".
 */
class JarvisNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val extras = notification.extras
        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val text = extras.getCharSequence("android.text")?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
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

    override fun onListenerConnected() {
        JarvisState.notificationsAllowed = true
        try {
            activeNotifications?.forEach { onNotificationPosted(it) }
        } catch (_: Exception) { /* sem acesso ainda */ }
    }

    override fun onListenerDisconnected() {
        JarvisState.notificationsAllowed = false
    }
}
