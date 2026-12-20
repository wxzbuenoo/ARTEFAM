package com.wxzbuenoo.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.max

/**
 * Medidor de nível do microfone: barrinhas segmentadas que acendem com a
 * voz (JarvisState.micLevel, vindo do onRmsChanged do reconhecedor).
 * Cai sozinho quando o nível fica velho, para não travar aceso.
 */
class MicMeterView(context: Context) : View(context) {

    var armor: Boolean = false
    var eco: Boolean = false
    var active: Boolean = false // plantão ligado

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var displayed = 0f

    private fun accent(): Int =
        if (armor) Color.parseColor("#ffcf5c") else Color.parseColor("#35c4ff")

    private fun accentSoft(): Int =
        if (armor) Color.parseColor("#ff8a3d") else Color.parseColor("#9fe8ff")

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = System.currentTimeMillis()
        val fresh = now - JarvisState.micLevelAt < 450
        val target = if (active && fresh) JarvisState.micLevel else 0f
        // Sobe rápido, desce suave: leitura natural de medidor.
        displayed = if (target > displayed) {
            displayed + (target - displayed) * 0.65f
        } else {
            max(0f, displayed - 0.045f)
        }

        val segments = 24
        val gap = width * 0.012f
        val segW = (width - gap * (segments - 1)) / segments
        val midY = height / 2f
        val dim = if (eco) 0.5f else 1f

        for (i in 0 until segments) {
            val threshold = (i + 1) / segments.toFloat()
            val lit = displayed >= threshold - 0.02f
            // Barras do meio mais altas, pontas mais baixas (onda).
            val shape = 0.35f + 0.65f * kotlin.math.sin(
                Math.PI * (i + 0.5) / segments
            ).toFloat()
            val halfH = height * 0.46f * shape
            val x = i * (segW + gap)
            paint.style = Paint.Style.FILL
            paint.color = when {
                !lit -> accent()
                threshold > 0.85f -> Color.parseColor("#ff5c5c")
                threshold > 0.62f -> accentSoft()
                else -> accent()
            }
            paint.alpha = ((if (lit) 235 else 34) * dim).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(
                RectF(x, midY - halfH, x + segW, midY + halfH),
                segW / 2f, segW / 2f, paint
            )
        }

        if (active) postInvalidateDelayed(if (eco) 140 else 50)
    }
}
