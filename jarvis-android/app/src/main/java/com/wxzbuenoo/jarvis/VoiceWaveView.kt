package com.wxzbuenoo.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.sin

/**
 * v26: "boca" do JARVIS — onda de voz bonita sob o núcleo.
 * Barras arredondadas em degradê ciano que respiram no sentinela,
 * dançam com a voz do senhor (nível real do mic) quando acordado
 * e com ritmo próprio quando o JARVIS fala. Leve: só redesenha
 * enquanto visível, sem alocação no desenho.
 */
class VoiceWaveView(context: Context) : View(context) {

    var mode: String = "DESLIGADO"
    var armor: Boolean = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val startNs = System.nanoTime()
    private var smooth = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val t = (System.nanoTime() - startNs) / 1e9
        val micFresh = System.currentTimeMillis() - JarvisState.micLevelAt < 600
        val mic = if (micFresh) JarvisState.micLevel else 0f
        smooth += (mic - smooth) * 0.30f

        val bars = 27
        val w = width.toFloat()
        val h = height.toFloat()
        val cy = h / 2f
        val slot = w / bars
        val barW = slot * 0.42f
        val base = when (mode) {
            "FALANDO" -> 0.55f
            "ACORDADO" -> 0.22f + smooth * 0.9f
            "PENSANDO" -> 0.30f
            "SENTINELA" -> 0.12f
            else -> 0.05f
        }
        for (i in 0 until bars) {
            val center = 1f - kotlin.math.abs(i - (bars - 1) / 2f) / ((bars - 1) / 2f)
            val wave = 0.55f + 0.45f *
                sin(t * 6.5 + i * 0.85).toFloat() *
                sin(t * 2.9 + i * 0.37).toFloat()
            val amp = (base * wave * (0.35f + 0.65f * center))
                .coerceIn(0.04f, 1f)
            val half = amp * (h / 2f - 2f)
            val x = slot * i + (slot - barW) / 2f
            paint.color = when {
                armor -> if (i % 3 == 0) Color.parseColor("#ffe3ae")
                    else Color.parseColor("#ffcf5c")
                i % 3 == 0 -> Color.parseColor("#eaf9ff")
                else -> Color.parseColor("#2fc7ff")
            }
            paint.alpha = (70 + 185 * amp).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(x, cy - half, x + barW, cy + half,
                barW / 2f, barW / 2f, paint)
        }
        if (visibility == VISIBLE && mode != "DESLIGADO") {
            postInvalidateDelayed(40)
        }
    }
}
