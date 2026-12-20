package com.wxzbuenoo.jarvis

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Ao ligar o celular, religa o plantão somente se a opção estiver ativa
 * no painel e o plantão estava ligado antes de desligar.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Prefs.bootStart(context) || !Prefs.wasRunning(context)) return
        try {
            context.startForegroundService(
                Intent(context, JarvisService::class.java)
                    .setAction(JarvisService.ACTION_START)
            )
        } catch (_: Exception) {
            // Android pode recusar FGS de microfone logo no boot em alguns
            // aparelhos; nesse caso o senhor liga pelo painel.
        }
    }
}
