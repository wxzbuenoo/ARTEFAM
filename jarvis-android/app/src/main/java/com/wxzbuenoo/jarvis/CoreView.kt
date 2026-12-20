package com.wxzbuenoo.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Núcleo arc reactor do JARVIS (v17, visual caprichado), em Canvas:
 * anel segmentado estilo reator, anéis HUD contra-girando, triângulo
 * central original, brilho em camadas e pulso que reage ao estado
 * e ao nível real do microfone.
 * - SENTINELA: respiração lenta e calma
 * - ACORDADO: brilho forte, anéis vivos, reage à voz do senhor
 * - FALANDO: onda de voz ao redor do núcleo
 * - PENSANDO: arco girando rápido
 * - DESLIGADO: apagado, só o desenho
 * Tema armadura troca azul/ciano por vermelho/dourado; eco reduz tudo.
 */
class CoreView(context: Context) : View(context) {

    var mode: String = "DESLIGADO"
    var armor: Boolean = false
    var eco: Boolean = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var startNs = System.nanoTime()
    private var smoothMic = 0f

    private fun accent(): Int =
        if (armor) Color.parseColor("#ffcf5c") else Color.parseColor("#2fc7ff")

    private fun accentSoft(): Int =
        if (armor) Color.parseColor("#ffe3ae") else Color.parseColor("#b8f1ff")

    private fun accentDeep(): Int =
        if (armor) Color.parseColor("#ff7a2f") else Color.parseColor("#0b7fc4")

    private fun deep(): Int =
        if (armor) Color.parseColor("#2b0d04") else Color.parseColor("#041e33")

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f
        val t = (System.nanoTime() - startNs) / 1e9

        val dim = when {
            mode == "DESLIGADO" -> 0.30f
            eco -> 0.50f
            else -> 1f
        }
        val pulse = when (mode) {
            "SENTINELA" -> 0.5f + 0.5f * sin(t * 1.5).toFloat()
            "ACORDADO" -> 0.72f + 0.28f * sin(t * 3.6).toFloat()
            "FALANDO" -> 0.82f + 0.18f * sin(t * 8.0).toFloat()
            "PENSANDO" -> 0.68f + 0.20f * sin(t * 5.0).toFloat()
            else -> 0.15f
        }

        // Nível real do microfone, suavizado para o brilho não tremer.
        val micFresh = System.currentTimeMillis() - JarvisState.micLevelAt < 500
        val micTarget = if (micFresh && mode != "DESLIGADO") JarvisState.micLevel else 0f
        smoothMic += (micTarget - smoothMic) * 0.35f
        val mic = smoothMic

        // ---- Brilho externo em camadas (halo do reator) ----
        val glowR = r * (0.98f + 0.03f * pulse + 0.05f * mic)
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx, cy, glowR,
            intArrayOf(
                withAlpha(accent(), (90 * pulse * dim).toInt()),
                withAlpha(accentDeep(), (34 * pulse * dim).toInt()),
                withAlpha(accent(), 0)
            ),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, glowR, paint)
        paint.shader = null

        // ---- Disco base com profundidade ----
        paint.shader = RadialGradient(
            cx, cy - r * 0.18f, r * 0.86f,
            intArrayOf(
                withAlpha(accentDeep(), (120 * dim).toInt()),
                withAlpha(deep(), (255 * dim).toInt())
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r * 0.80f, paint)
        paint.shader = null

        // ---- Anel segmentado do reator (10 segmentos) ----
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.BUTT
        val segRect = RectF(cx - r * 0.755f, cy - r * 0.755f, cx + r * 0.755f, cy + r * 0.755f)
        paint.strokeWidth = r * 0.085f
        val segSpin = if (mode == "DESLIGADO" || eco) 0f else ((t * 4.5) % 360).toFloat()
        for (i in 0 until 10) {
            val lit = 0.55f + 0.45f * sin(t * 2.2 + i * 0.9).toFloat()
            paint.color = if (i % 2 == 0) accent() else accentSoft()
            paint.alpha = ((120 + 120 * lit * pulse) * dim).toInt().coerceIn(0, 255)
            canvas.drawArc(segRect, segSpin + i * 36f + 3f, 29f, false, paint)
        }
        // Fio de luz sobre o anel segmentado
        paint.strokeWidth = r * 0.014f
        paint.color = Color.WHITE
        paint.alpha = (90 * pulse * dim).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r * 0.80f, paint)
        canvas.drawCircle(cx, cy, r * 0.71f, paint)

        if (mode != "DESLIGADO" && !eco) {
            // ---- Anéis HUD contra-girando ----
            paint.strokeCap = Paint.Cap.ROUND
            val rectOuter = RectF(cx - r * 0.965f, cy - r * 0.965f, cx + r * 0.965f, cy + r * 0.965f)
            paint.strokeWidth = r * 0.016f
            paint.color = accent()
            paint.alpha = (130 * dim).toInt()
            val a1 = ((t * 9) % 360).toFloat()
            canvas.drawArc(rectOuter, a1, 64f, false, paint)
            canvas.drawArc(rectOuter, a1 + 180f, 64f, false, paint)
            paint.alpha = (55 * dim).toInt()
            canvas.drawArc(rectOuter, a1 + 90f, 26f, false, paint)
            canvas.drawArc(rectOuter, a1 + 270f, 26f, false, paint)

            val rectMid = RectF(cx - r * 0.635f, cy - r * 0.635f, cx + r * 0.635f, cy + r * 0.635f)
            paint.strokeWidth = r * 0.020f
            paint.color = accentSoft()
            paint.alpha = (165 * dim).toInt()
            val a2 = (-(t * 15) % 360).toFloat()
            for (k in 0 until 3) canvas.drawArc(rectMid, a2 + k * 120f, 44f, false, paint)

            // ---- Marcas de escala girando devagar ----
            val speed = if (mode == "PENSANDO") 80.0 else 11.0
            val base = (t * speed) % 360.0
            paint.strokeWidth = r * 0.030f
            paint.color = accent()
            paint.strokeCap = Paint.Cap.ROUND
            for (i in 0 until 24) {
                val ang = (base + i * 15.0) * PI / 180.0
                val long = i % 6 == 0
                val r1 = r * 0.865f
                val r2 = r * if (long) 0.925f else 0.895f
                paint.alpha = if (long) 215 else 95
                canvas.drawLine(
                    cx + (r1 * cos(ang)).toFloat(), cy + (r1 * sin(ang)).toFloat(),
                    cx + (r2 * cos(ang)).toFloat(), cy + (r2 * sin(ang)).toFloat(),
                    paint
                )
            }
            paint.strokeCap = Paint.Cap.BUTT
        }

        // ---- Arco de "pensando" ----
        if (mode == "PENSANDO") {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = r * 0.045f
            paint.color = accentSoft()
            paint.alpha = 255
            paint.strokeCap = Paint.Cap.ROUND
            val rect = RectF(cx - r * 0.60f, cy - r * 0.60f, cx + r * 0.60f, cy + r * 0.60f)
            canvas.drawArc(rect, ((t * 210) % 360).toFloat(), 105f, false, paint)
            paint.strokeCap = Paint.Cap.BUTT
        }

        // ---- Onda de voz ao falar ----
        if (mode == "FALANDO" && !eco) {
            paint.style = Paint.Style.FILL
            val bars = 36
            for (i in 0 until bars) {
                val ang = i * 2 * PI / bars
                val amp = 0.5f + 0.5f * sin(t * 10 + i * 1.6).toFloat() *
                    sin(t * 4.8 + i * 0.55).toFloat()
                val rr = r * (0.46f + 0.09f * amp)
                paint.color = if (i % 3 == 0) Color.WHITE else accentSoft()
                paint.alpha = (80 + 160 * amp).toInt().coerceIn(0, 255)
                canvas.drawCircle(
                    cx + (rr * cos(ang)).toFloat(),
                    cy + (rr * sin(ang)).toFloat(),
                    r * (0.016f + 0.012f * amp), paint
                )
            }
        }

        // ---- Anel que expande com a voz do senhor ----
        if (mic > 0.03f && (mode == "ACORDADO" || mode == "SENTINELA")) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = r * 0.028f
            paint.color = accentSoft()
            paint.alpha = (55 + 190 * mic).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, r * (0.34f + 0.18f * mic), paint)
        }

        // ---- Triângulo central original + núcleo ----
        val triR = r * (0.30f + 0.012f * pulse + 0.03f * mic)
        val tri = Path()
        for (i in 0 until 3) {
            val ang = -PI / 2 + i * 2 * PI / 3
            val x = cx + (triR * cos(ang)).toFloat()
            val y = cy + (triR * sin(ang)).toFloat()
            if (i == 0) tri.moveTo(x, y) else tri.lineTo(x, y)
        }
        tri.close()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = r * 0.030f
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = accentSoft()
        paint.alpha = ((150 + 105 * pulse) * dim).toInt().coerceIn(0, 255)
        canvas.drawPath(tri, paint)
        paint.style = Paint.Style.FILL
        paint.color = accent()
        paint.alpha = (42 * pulse * dim).toInt().coerceIn(0, 255)
        canvas.drawPath(tri, paint)

        // Núcleo branco quente no centro
        val coreR = r * (0.115f + 0.014f * pulse + 0.03f * mic)
        paint.shader = RadialGradient(
            cx, cy, coreR * 2.1f,
            intArrayOf(
                withAlpha(Color.WHITE, (235 * dim).toInt()),
                withAlpha(accentSoft(), (150 * pulse * dim).toInt()),
                withAlpha(accent(), 0)
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, coreR * 2.1f, paint)
        paint.shader = null
        paint.color = Color.WHITE
        paint.alpha = ((170 + 85 * pulse) * dim).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, coreR * 0.62f, paint)

        if (mode != "DESLIGADO") postInvalidateDelayed(if (eco) 160 else 33)
    }
}
