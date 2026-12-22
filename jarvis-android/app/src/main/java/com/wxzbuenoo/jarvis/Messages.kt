package com.wxzbuenoo.jarvis

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import java.util.Collections

/**
 * v31: mensagens dos apps dele (WhatsApp, Facebook, Messenger,
 * Instagram...) SEM bot não oficial e sem risco de ban.
 *
 * Fonte única: as notificações que o Android entrega, e só se o
 * Lucas autorizar o acesso a notificações uma vez na tela do
 * sistema. Nada de ler conversa antiga que não chegou por
 * notificação, nada de senha/código, nada de enviar sozinho:
 * a resposta ditada só sai depois do "envia" falado dele, usando
 * a ação oficial de responder da própria notificação
 * (RemoteInput) — o mesmo caminho do botão Responder do Android.
 */
object Messages {

    data class Msg(
        val app: String,
        val pkg: String,
        val sender: String,
        val text: String,
        val at: Long,
        val openIntent: PendingIntent?,
        val replyAction: Notification.Action?
    )

    /** Apps de mensagem conhecidos: pacote -> nome falado. */
    val SOCIAL = linkedMapOf(
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "com.facebook.orca" to "Messenger",
        "com.facebook.katana" to "Facebook",
        "com.instagram.android" to "Instagram",
        "org.telegram.messenger" to "Telegram",
        "com.discord" to "Discord"
    )

    private val store: MutableList<Msg> =
        Collections.synchronizedList(mutableListOf())

    fun isSocial(pkg: String): Boolean = pkg in SOCIAL

    fun appName(pkg: String, fallback: String): String =
        SOCIAL[pkg] ?: fallback

    /** Guarda uma notificação de mensagem (máx. 40, mais nova 1ª). */
    fun add(msg: Msg) {
        synchronized(store) {
            store.removeAll {
                it.pkg == msg.pkg && it.sender == msg.sender &&
                    it.text == msg.text
            }
            store.add(0, msg)
            while (store.size > 40) store.removeAt(store.size - 1)
        }
    }

    fun all(): List<Msg> = synchronized(store) { store.toList() }

    /** Filtra por nome falado do app ("whatsapp", "insta"...). */
    fun forApp(spoken: String?): List<Msg> {
        val all = all()
        if (spoken.isNullOrBlank()) return all
        val key = when {
            spoken.contains("whats") || spoken.contains("zap") -> "WhatsApp"
            spoken.contains("messenger") -> "Messenger"
            spoken.contains("face") -> "Facebook"
            spoken.contains("insta") -> "Instagram"
            spoken.contains("telegram") -> "Telegram"
            spoken.contains("discord") -> "Discord"
            else -> return all
        }
        return all.filter { it.app.startsWith(key) }
    }

    /** Resumo SEM conteúdo: quem chamou, em qual app, quantas. */
    fun summary(spokenApp: String?): String {
        val msgs = forApp(spokenApp)
        if (msgs.isEmpty()) {
            return if (spokenApp.isNullOrBlank()) {
                "Nenhuma mensagem nova nas notificações, senhor."
            } else {
                "Nenhuma mensagem nova aí nas notificações, senhor."
            }
        }
        val bySender = msgs.groupBy { it.app to it.sender }
        val parts = bySender.entries.take(5).map { (k, v) ->
            val (app, sender) = k
            val who = sender.ifBlank { "alguém" }
            if (v.size > 1) "$who no $app, ${v.size} mensagens"
            else "$who no $app"
        }
        val total = msgs.size
        val head = if (total == 1) "Uma mensagem nova, senhor: "
        else "$total mensagens novas, senhor: "
        return head + parts.joinToString("; ") +
            ". Diga ler mensagens pra eu ler o conteúdo."
    }

    /** Conteúdo — só quando ele pede pra ler. */
    fun readAloud(spokenApp: String?): String {
        val msgs = forApp(spokenApp)
        if (msgs.isEmpty()) return summary(spokenApp)
        val parts = msgs.take(4).map { m ->
            val who = m.sender.ifBlank { "alguém" }
            val body = m.text.ifBlank { "(sem texto na notificação)" }
            "$who no ${m.app}: $body"
        }
        return parts.joinToString(". ") +
            ". Pra responder, diga: responde dizendo, e o texto."
    }

    /** Última conversa respondível (com ação oficial de responder). */
    fun latestReplyable(spokenApp: String?): Msg? =
        forApp(spokenApp).firstOrNull { it.replyAction != null }
            ?: forApp(spokenApp).firstOrNull()

    /**
     * Envia a resposta pela ação oficial da notificação.
     * Só é chamado depois do "envia" falado do Lucas.
     */
    fun sendReply(ctx: Context, msg: Msg, text: String): Boolean {
        val action = msg.replyAction ?: return false
        val inputs = action.remoteInputs ?: return false
        if (inputs.isEmpty()) return false
        return try {
            val intent = Intent()
            val bundle = Bundle()
            for (input in inputs) bundle.putCharSequence(input.resultKey, text)
            RemoteInput.addResultsToIntent(inputs, intent, bundle)
            action.actionIntent.send(ctx, 0, intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Abre a conversa certa (toque na notificação) ou o app. */
    fun openConversation(ctx: Context, msg: Msg?): Boolean {
        if (msg?.openIntent != null) {
            try {
                msg.openIntent.send()
                return true
            } catch (_: Exception) { /* cai pra abrir o app */ }
        }
        val pkg = msg?.pkg ?: return false
        return openApp(ctx, pkg)
    }

    fun openApp(ctx: Context, pkg: String): Boolean {
        val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun pkgForSpoken(spoken: String): String? = when {
        spoken.contains("whats") || spoken.contains("zap") ->
            "com.whatsapp"
        spoken.contains("messenger") -> "com.facebook.orca"
        spoken.contains("face") -> "com.facebook.katana"
        spoken.contains("insta") -> "com.instagram.android"
        spoken.contains("telegram") -> "org.telegram.messenger"
        spoken.contains("discord") -> "com.discord"
        else -> null
    }
}
