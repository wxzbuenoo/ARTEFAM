package com.wxzbuenoo.jarvis

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * v14: religa o plantão sozinho ao ligar o celular e depois de
 * atualizar o APK (MY_PACKAGE_REPLACED mata o serviço na instalação),
 * sem o Lucas apertar nada — salvo se ele desligou na mão (userOff)
 * ou desligou a opção de boot no painel.
 */
class BootReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_REVIVE = "com.wxzbuenoo.jarvis.REVIVE"
    }
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val boot = action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON"
        val updated = action == Intent.ACTION_MY_PACKAGE_REPLACED
        val revive = action == ACTION_REVIVE
        if (!boot && !updated && !revive) return
        // v27: alarme de recuperação — só religa se o plantão estava
        // ligado e o Lucas não desligou na mão.
        if (revive && !Prefs.wasRunning(context)) return
        if (Prefs.userOff(context)) return
        if (boot && !Prefs.bootStart(context)) return
        if (updated && !Prefs.wasRunning(context) && !Prefs.bootStart(context)) return
        try {
            context.startForegroundService(
                Intent(context, JarvisService::class.java)
                    .setAction(JarvisService.ACTION_AUTO_START)
            )
        } catch (_: Exception) {
            // Android pode recusar FGS de microfone logo no boot em
            // alguns aparelhos; abrir o app religa sozinho (v14).
        }
    }
}
