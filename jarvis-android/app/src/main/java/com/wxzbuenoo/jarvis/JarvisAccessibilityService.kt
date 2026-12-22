package com.wxzbuenoo.jarvis

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * v31: acessibilidade OPCIONAL, só se o Lucas ligar uma vez na
 * tela do sistema ("JARVIS, autorizar acessibilidade").
 *
 * Pra que serve: agir dentro dos apps quando ele mandar —
 * ler o que está na tela, tocar num botão pelo nome e preencher
 * o campo de mensagem focado. Nunca envia nada sozinho: enviar
 * continua exigindo o "envia" falado dele, e senha/código nunca
 * são lidos nem digitados.
 */
class JarvisAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
        JarvisState.accessibilityOn = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Sem coleta: só agimos quando o Lucas manda por voz.
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        JarvisState.accessibilityOn = false
        super.onDestroy()
    }

    /** Textos visíveis da janela atual (sem campos de senha). */
    fun screenTexts(limit: Int = 25): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = mutableListOf<String>()
        collect(root, out, limit)
        return out
    }

    private fun collect(
        node: AccessibilityNodeInfo, out: MutableList<String>, limit: Int
    ) {
        if (out.size >= limit) return
        if (!node.isPassword) {
            val label = (node.text ?: node.contentDescription)
                ?.toString()?.trim().orEmpty()
            if (label.isNotBlank() && label !in out) out.add(label)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, limit)
        }
    }

    /** Toca no primeiro elemento clicável com esse texto/descrição. */
    fun clickText(spoken: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = spoken.trim().lowercase()
        if (target.isBlank()) return false
        val node = findClickable(root, target) ?: return false
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun findClickable(
        node: AccessibilityNodeInfo, target: String
    ): AccessibilityNodeInfo? {
        val label = (node.text ?: node.contentDescription)
            ?.toString()?.trim()?.lowercase().orEmpty()
        if (label.isNotBlank() && (label == target ||
                label.contains(target)) && node.isClickable
        ) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findClickable(child, target)?.let { return it }
        }
        // Pai clicável de um texto que bate (botão com ícone+texto).
        if (label.isNotBlank() && label.contains(target)) {
            var parent = node.parent
            var hops = 0
            while (parent != null && hops < 4) {
                if (parent.isClickable) return parent
                parent = parent.parent
                hops++
            }
        }
        return null
    }

    /** Preenche o campo focado (nunca senha). Não envia. */
    fun fillFocused(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return false
        if (focused.isPassword) return false
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text
            )
        }
        return focused.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT, args
        )
    }

    companion object {
        @Volatile var instance: JarvisAccessibilityService? = null
    }
}
