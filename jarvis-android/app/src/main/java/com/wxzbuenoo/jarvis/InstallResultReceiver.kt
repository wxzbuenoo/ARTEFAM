package com.wxzbuenoo.jarvis

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller

/**
 * v28 autoevolução: resultado da instalação silenciosa.
 * - SUCCESS: marca a versão instalada sozinho (o anúncio
 *   "Atualizei pra versão X" sai uma vez quando o plantão volta,
 *   via MY_PACKAGE_REPLACED -> BootReceiver -> serviço).
 * - PENDING_USER_ACTION: o Android/Samsung pediu confirmação
 *   mesmo assim — abre a tela de confirmação uma vez e registra
 *   honestamente que precisa do toque dele, sem fingir sucesso.
 * - FAILURE: registra o motivo; nada é forçado.
 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val status = intent?.getIntExtra(
            PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE
        ) ?: PackageInstaller.STATUS_FAILURE
        val message = intent?.getStringExtra(
            PackageInstaller.EXTRA_STATUS_MESSAGE
        ).orEmpty()
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                Prefs.setLastAutoUpdate(
                    context, System.currentTimeMillis(),
                    Updater.currentVersionCode(context)
                )
                JarvisState.updateStatus =
                    "atualizado sozinho pra v${Updater.currentVersionName(context)}"
                JarvisState.addLog("Autoatualização instalada com sucesso")
            }
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                JarvisState.updateStatus =
                    "Android pediu confirmação pra instalar a atualização"
                JarvisState.addLog(
                    "Instalação esperando confirmação do Lucas (Android exigiu)"
                )
                val confirm = intent?.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    try {
                        context.startActivity(
                            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (_: Exception) { }
                }
            }
            else -> {
                JarvisState.updateStatus =
                    "autoatualização falhou ($status $message)".trim()
                JarvisState.addLog("Autoatualização falhou: $status $message")
            }
        }
    }
}
