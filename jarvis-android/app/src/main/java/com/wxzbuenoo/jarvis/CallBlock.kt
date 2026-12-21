package com.wxzbuenoo.jarvis

import java.text.Normalizer
import java.util.Locale

/**
 * Bloqueio de ligações da Vivo/telemarketing (v27) — lógica pura e
 * testável da decisão. Quem aplica é o VivoCallScreeningService
 * (papel de triagem de chamadas do Android), recusando em silêncio
 * antes de tocar.
 *
 * Só recusa o que dá pra identificar com critério claro:
 * - nome/identificação do chamador contendo "Vivo" ou "telemarketing";
 * - prefixo 0303 (prefixo oficial de telemarketing no Brasil;
 *   desde ago/2025 é opcional, então nem toda oferta usa).
 * Nunca recusa: contato salvo, emergência (190/192/193/911/112),
 * número comum sem identificação, nem com o bloqueio desligado.
 * Ligação de número comum sem identificação pode passar — limite
 * real do Android, dito com honestidade ao Lucas.
 */
object CallBlock {

    enum class Decision { BLOCK_VIVO, BLOCK_0303, PASS }

    private fun norm(text: String): String =
        Normalizer.normalize(text.lowercase(Locale("pt", "BR")), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .trim()

    fun decide(
        number: String?,
        callerName: String?,
        isContact: Boolean,
        enabled: Boolean
    ): Decision {
        if (!enabled || isContact) return Decision.PASS
        val digits = number.orEmpty().filter { it.isDigit() }
        // Emergência e números curtos de serviço: nunca bloquear.
        if (digits in setOf("190", "192", "193", "911", "112", "100", "180")) {
            return Decision.PASS
        }
        val name = norm(callerName.orEmpty())
        if (Regex("\\bvivo\\b").containsMatchIn(name) ||
            name.contains("telemarketing")
        ) {
            return Decision.BLOCK_VIVO
        }
        // 0303 com ou sem código do país (55) na frente.
        val national = if (digits.startsWith("55") && digits.length > 11) {
            digits.removePrefix("55")
        } else digits
        if (national.startsWith("0303")) return Decision.BLOCK_0303
        return Decision.PASS
    }

    fun label(decision: Decision): String = when (decision) {
        Decision.BLOCK_VIVO -> "Vivo"
        Decision.BLOCK_0303 -> "telemarketing 0303"
        Decision.PASS -> ""
    }
}
