package com.wxzbuenoo.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Modo Artefam forte (v18): orçamento por medidas faladas com preço
 * por m² salvo no aparelho, clientes/medidas guardados e texto pronto
 * para WhatsApp — quem confere e envia é sempre o Lucas.
 */
object ArtefamQuotes {

    data class Quote(
        val client: String, val item: String,
        val widthM: Double, val heightM: Double,
        val pricePerM2: Double, val total: Double,
        val at: Long
    ) {
        val area: Double get() = widthM * heightM
    }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("jarvis_artefam", Context.MODE_PRIVATE)

    fun pricePerM2(ctx: Context): Double =
        prefs(ctx).getFloat("price_m2", 0f).toDouble()

    fun setPricePerM2(ctx: Context, value: Double) =
        prefs(ctx).edit().putFloat("price_m2", value.toFloat()).apply()

    fun quotes(ctx: Context): List<Quote> {
        val raw = prefs(ctx).getString("quotes", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Quote(
                    o.optString("client"), o.optString("item"),
                    o.optDouble("w"), o.optDouble("h"),
                    o.optDouble("price"), o.optDouble("total"),
                    o.optLong("at")
                )
            }
        } catch (_: Exception) { emptyList() }
    }

    fun addQuote(ctx: Context, quote: Quote) {
        val list = (quotes(ctx) + quote).takeLast(60)
        val arr = JSONArray()
        list.forEach { q ->
            arr.put(JSONObject().apply {
                put("client", q.client); put("item", q.item)
                put("w", q.widthM); put("h", q.heightM)
                put("price", q.pricePerM2); put("total", q.total)
                put("at", q.at)
            })
        }
        prefs(ctx).edit().putString("quotes", arr.toString())
            .putString("last_text", whatsappText(quote)).apply()
    }

    fun lastText(ctx: Context): String =
        prefs(ctx).getString("last_text", "") ?: ""

    fun money(value: Double): String =
        String.format(Locale("pt", "BR"), "R$ %,.2f", value)

    fun measure(value: Double): String =
        String.format(Locale("pt", "BR"), "%.2f", value).replace(".", ",")

    /** Texto pronto para o Lucas conferir e enviar no WhatsApp. */
    fun whatsappText(q: Quote): String {
        val who = if (q.client.isBlank()) "" else " para ${q.client}"
        return "Olá! Orçamento Artefam Móveis Planejados$who:\n" +
            "• ${q.item.ifBlank { "Móvel sob medida" }} " +
            "${measure(q.widthM)} x ${measure(q.heightM)} m " +
            "(${measure(q.area)} m²)\n" +
            "• Valor estimado: ${money(q.total)}\n" +
            "Feito sob medida, do projeto à instalação. " +
            "Quer que eu monte os detalhes para você?"
    }

    fun summaryLine(q: Quote): String {
        val date = SimpleDateFormat("dd/MM", Locale("pt", "BR")).format(Date(q.at))
        val who = q.client.ifBlank { "sem cliente" }
        return "$date — $who, ${q.item.ifBlank { "móvel" }} " +
            "${measure(q.widthM)}x${measure(q.heightM)}: ${money(q.total)}"
    }

    /**
     * Lê medidas de um comando já normalizado (sem acento/pontuação).
     * Aceita "2 20 por 2 52" (o reconhecedor separa o decimal),
     * "220 por 252" (centímetros) e "2 por 3".
     * Devolve (larguraM, alturaM, resto dos números) ou null.
     */
    fun parseMeasures(command: String): Triple<Double, Double, List<Double>>? {
        val nums = Regex("\\d+(?:[.,]\\d+)?").findAll(command)
            .mapNotNull { it.value.replace(',', '.').toDoubleOrNull() }.toList()
        if (nums.size < 2) return null
        fun meters(v: Double) = if (v > 20) v / 100.0 else v
        // Decimal falado vira dois números: "2 20 por 2 52" = 2,20 x 2,52.
        val porIndex = command.indexOf(" por ")
        if (porIndex > 0) {
            val left = Regex("\\d+").findAll(command.substring(0, porIndex))
                .map { it.value.toDouble() }.toList()
            val rightText = command.substring(porIndex + 5)
            val right = Regex("\\d+(?:[.,]\\d+)?").findAll(rightText)
                .mapNotNull { it.value.replace(',', '.').toDoubleOrNull() }.toList()
            fun side(ns: List<Double>): Double? = when {
                ns.isEmpty() -> null
                ns.size >= 2 && ns[0] < 10 && ns[1] < 100 &&
                    ns[1] == ns[1].toLong().toDouble() ->
                    ns[0] + ns[1] / 100.0
                else -> meters(ns[0])
            }
            val w = side(left.takeLast(2).let {
                if (left.size > 2) left.drop(left.size - 2) else it
            })
            val h = side(right)
            if (w != null && h != null && w > 0 && h > 0) {
                val rest = if (right.size > 2) right.drop(2)
                    else if (right.size == 2 && right[0] >= 10) right.drop(1)
                    else emptyList()
                return Triple(w, h, rest)
            }
        }
        return Triple(meters(nums[0]), meters(nums[1]), nums.drop(2))
    }
}
