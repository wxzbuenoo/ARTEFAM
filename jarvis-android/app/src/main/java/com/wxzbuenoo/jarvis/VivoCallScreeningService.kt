package com.wxzbuenoo.jarvis

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.CallScreeningService

/**
 * Triagem de chamadas (v27): recusa em silêncio, antes de tocar,
 * ligação identificável como Vivo/telemarketing (ver CallBlock).
 * Só funciona depois que o Lucas autorizar o papel de triagem de
 * chamadas no painel (uma vez). Contato salvo nunca é recusado.
 * Registro simples no aparelho: quantas recusou e a última quando —
 * sem guardar número completo.
 */
class VivoCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        val number = callDetails.handle?.schemeSpecificPart
        val name = callDetails.callerDisplayName
        val decision = CallBlock.decide(
            number = number,
            callerName = name,
            isContact = isSavedContact(number),
            enabled = Prefs.vivoBlock(this)
        )
        if (decision == CallBlock.Decision.PASS) {
            respondToCall(callDetails, CallResponse.Builder().build())
            return
        }
        Prefs.recordVivoBlocked(this, CallBlock.label(decision))
        JarvisState.addLog("Ligação recusada: ${CallBlock.label(decision)}")
        respondToCall(
            callDetails,
            CallResponse.Builder()
                .setDisallowCall(true)
                .setRejectCall(true)
                .setSilenceCall(true)
                .setSkipCallLog(false)
                .setSkipNotification(true)
                .build()
        )
    }

    /** Número salvo nos contatos dele nunca é bloqueado. */
    private fun isSavedContact(number: String?): Boolean {
        if (number.isNullOrBlank()) return false
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        return try {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(number)
            )
            contentResolver.query(
                uri, arrayOf(ContactsContract.PhoneLookup._ID),
                null, null, null
            )?.use { it.moveToFirst() } ?: false
        } catch (_: Exception) {
            false
        }
    }
}
