package com.wxzbuenoo.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Núcleo animado do JARVIS, desenhado em Canvas (sem imagens):
 * - SENTINELA: pulso lento e calmo
 * - ACORDADO: brilho forte, anéis vivos
 * - FALANDO: onda de voz ao redor do núcleo
 * - PENSANDO: arco girando
 * - DESLIGADO: apagado
 * Tema armadura troca azul/ciano por vermelho/dourado.
 * Modo econômico reduz brilho e animação.
 * v4: anéis segmentados contra-girando e núcleo que reage ao nível
 * real do microfone (JarvisState.micLevel) quando acordado.
 */
class CoreView(context: Context) : View(context) {

    var mode: String = "DESLIGADO"
    var armor: Boolean = false
    var eco: Boolean = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var startNs = System.nanoTime()

    private fun accent(): Int =
        if (armor) Color.parseColor("#ffcf5c") else Color.parseColor("#35c4ff")

    private fun accentSoft(): Int =
        if (armor) Color.parseColor("#ff8a3d") else Color.parseColor("#9fe8ff")

    private fun deep(): Int =
        if (armor) Color.parseColor("#2b0d04") else Color.parseColor("#06283d")

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f
        val t = (System.nanoTime() - startNs) / 1e9

        val dim = when {
            mode == "DESLIGADO" -> 0.25f
            eco -> 0.45f
            else -> 1f
        }

        // Halo externo pulsante
        val pulse = when (mode) {
            "SENTINELA" -> 0.5f + 0.5f * sin(t * 1.6).toFloat()
            "ACORDADO" -> 0.7f + 0.3f * sin(t * 4.0).toFloat()
            "FALANDO" -> 0.8f + 0.2f * sin(t * 9.0).toFloat()
            "PENSANDO" -> 0.65f
            else -> 0.15f
        }
        paint.style = Paint.Style.FILL
        paint.color = accent()
        paint.alpha = (36 * pulse * dim).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r * (0.92f + 0.05f * pulse), paint)

        // Disco base
        paint.alpha = (255 * dim).toInt()
        paint.color = deep()
        canvas.drawCircle(cx, cy, r * 0.78f, paint)

        // Anéis
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = r * 0.028f
        paint.color = accent()
        paint.alpha = ((120 + 110 * pulse) * dim).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r * 0.78f, paint)
        paint.strokeWidth = r * 0.018f
        paint.color = accentSoft()
        paint.alpha = (150 * dim).toInt()
        canvas.drawCircle(cx, cy, r * 0.58f, paint)

        // Nível real do microfone (0..1), com queda se ficar velho.
        val micFresh = System.currentTimeMillis() - JarvisState.micLevelAt < 450
        val mic = if (micFresh && mode != "DESLIGADO") JarvisState.micLevel else 0f

        // Anéis segmentados contra-girando (detalhe HUD v4)
        if (mode != "DESLIGADO" && !eco) {
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            val rectOuter = RectF(cx - r * 0.97f, cy - r * 0.97f, cx + r * 0.97f, cy + r * 0.97f)
            paint.strokeWidth = r * 0.016f
            paint.color = accent()
            paint.alpha = (110 * dim).toInt()
            val a1 = ((t * 10) % 360).toFloat()
            canvas.drawArc(rectOuter, a1, 70f, false, paint)
            canvas.drawArc(rectOuter, a1 + 180f, 70f, false, paint)
            val rectMid = RectF(cx - r * 0.67f, cy - r * 0.67f, cx + r * 0.67f, cy + r * 0.67f)
            paint.strokeWidth = r * 0.022f
            paint.color = accentSoft()
            paint.alpha = (150 * dim).toInt()
            val a2 = (-(t * 16) % 360).toFloat()
            canvas.drawArc(rectMid, a2, 46f, false, paint)
            canvas.drawArc(rectMid, a2 + 120f, 46f, false, paint)
            canvas.drawArc(rectMid, a2 + 240f, 46f, false, paint)
            paint.strokeCap = Paint.Cap.BUTT
        }

        // Marcas giratórias (HUD)
        if (mode != "DESLIGADO" && !eco) {
            val speed = if (mode == "PENSANDO") 90.0 else 14.0
            val base = (t * speed) % 360.0
            paint.strokeWidth = r * 0.035f
            paint.color = accent()
            for (i in 0 until 12) {
                val ang = (base + i * 30.0) * PI / 180.0
                val long = i % 3 == 0
                val r1 = r * 0.84f
                val r2 = r * if (long) 0.93f else 0.885f
                paint.alpha = if (long) 220 else 110
                canvas.drawLine(
                    cx + (r1 * cos(ang)).toFloat(), cy + (r1 * sin(ang)).toFloat(),
                    cx + (r2 * cos(ang)).toFloat(), cy + (r2 * sin(ang)).toFloat(),
                    paint
                )
            }
        }

        // Arco de "pensando"
        if (mode == "PENSANDO") {
            paint.strokeWidth = r * 0.05f
            paint.color = accentSoft()
            paint.alpha = 255
            paint.strokeCap = Paint.Cap.ROUND
            val rect = RectF(cx - r * 0.68f, cy - r * 0.68f, cx + r * 0.68f, cy + r * 0.68f)
            canvas.drawArc(rect, ((t * 220) % 360).toFloat(), 110f, false, paint)
            paint.strokeCap = Paint.Cap.BUTT
        }

        // Onda de voz ao falar
        if (mode == "FALANDO" && !eco) {
            paint.style = Paint.Style.FILL
            paint.color = accentSoft()
            val bars = 28
            for (i in 0 until bars) {
                val ang = i * 2 * PI / bars
                val amp = 0.5f + 0.5f * sin(t * 11 + i * 1.7).toFloat() *
                    sin(t * 5.3 + i * 0.6).toFloat()
                val rr = r * (0.44f + 0.10f * amp)
                paint.alpha = (90 + 140 * amp).toInt().coerceIn(0, 255)
                canvas.drawCircle(
                    cx + (rr * cos(ang)).toFloat(),
                    cy + (rr * sin(ang)).toFloat(),
                    r * 0.022f, paint
                )
            }
        }

        // Anel de voz: expande com o nível real do microfone ao acordar.
        if (mic > 0.03f && (mode == "ACORDADO" || mode == "SENTINELA")) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = r * 0.03f
            paint.color = accentSoft()
            paint.alpha = (60 + 180 * mic).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, r * (0.30f + 0.16f * mic), paint)
        }

        // Núcleo central (respira com o pulso e com a voz do senhor)
        paint.style = Paint.Style.FILL
        paint.color = accentSoft()
        paint.alpha = ((140 + 115 * pulse) * dim).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r * (0.20f + 0.02f * pulse + 0.035f * mic), paint)
        paint.color = Color.WHITE
        paint.alpha = ((90 + 120 * pulse) * dim).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r * (0.10f + 0.015f * mic), paint)

        if (mode != "DESLIGADO") postInvalidateDelayed(if (eco) 160 else 33)
    }
}
