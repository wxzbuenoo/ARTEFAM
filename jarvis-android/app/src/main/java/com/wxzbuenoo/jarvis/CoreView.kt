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
import kotlin.math.max
import kotlin.math.sin

/**
 * Reator ARC do JARVIS (v28 — painel bonito de verdade).
 *
 * Frente da tela é SÓ ele, sem texto nem botão: quem conta o estado
 * é a LUZ, do jeito que o Lucas pediu ("quando eu falar com ele
 * acenda uma luz pra eu saber que estou falando com ele e não ficar
 * só preto"):
 * - SENTINELA (esperando chamar): azul calmo respirando devagar,
 *   bem visível — dá pra ver que está vivo.
 * - ACORDADO (ouvindo o senhor): luz acende FORTE e reage ao nível
 *   real do microfone — anéis e barras de voz acompanham a fala dele.
 * - PENSANDO: anéis giram rápido e a cor vira ciano/dourado.
 * - FALANDO: núcleo e onda pulsam no ritmo da fala do JARVIS.
 * - RECONECTANDO a escuta: âmbar piscando suave, nunca preto.
 * - DESLIGADO: azul bem fraquinho, ainda desenhado (nunca sumido).
 *
 * Animação leve em Canvas, sem recalcular nada pesado; com a tela
 * apagada o Android nem chama onDraw, então não gasta bateria à toa.
 * Tema armadura troca azul por vermelho/dourado; eco acalma tudo.
 */
class CoreView(context: Context) : View(context) {

    var mode: String = "DESLIGADO"
    var armor: Boolean = false
    var eco: Boolean = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var startNs = System.nanoTime()
    private var smoothMic = 0f
    private var smoothGlow = 0.5f
    private var spin = 0f
    private var lastFrameNs = 0L

    // Cores por estado (a luz É a informação).
    private fun accent(state: String): Int = when {
        armor -> Color.parseColor("#ffcf5c")
        state == "PENSANDO" -> Color.parseColor("#ffd166")
        state == "RECONECTANDO" -> Color.parseColor("#ffb74d")
        state == "ACORDADO" -> Color.parseColor("#4fe3ff")
        else -> Color.parseColor("#2fc7ff")
    }

    private fun accentSoft(state: String): Int = when {
        armor -> Color.parseColor("#ffe3ae")
        state == "PENSANDO" -> Color.parseColor("#ffe9b8")
        state == "RECONECTANDO" -> Color.parseColor("#ffd9a0")
        else -> Color.parseColor("#c9f6ff")
    }

    private fun accentDeep(state: String): Int = when {
        armor -> Color.parseColor("#ff7a2f")
        state == "PENSANDO" -> Color.parseColor("#e08a1e")
        state == "RECONECTANDO" -> Color.parseColor("#c46a12")
        else -> Color.parseColor("#0e9fe8")
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    /** Estado visual real: reconectando manda mais que o modo. */
    private fun visualState(): String = when {
        mode == "DESLIGADO" -> "DESLIGADO"
        JarvisState.recovering -> "RECONECTANDO"
        mode == "ACORDADO" || mode == "BOTAO" -> "ACORDADO"
        mode == "PENSANDO" -> "PENSANDO"
        mode == "FALANDO" -> "FALANDO"
        else -> "SENTINELA"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f
        if (r <= 0f) return
        val nowNs = System.nanoTime()
        val t = (nowNs - startNs) / 1e9
        val dt = if (lastFrameNs == 0L) 0.033f
            else ((nowNs - lastFrameNs) / 1e9).toFloat().coerceIn(0f, 0.1f)
        lastFrameNs = nowNs

        val state = visualState()
        val listening = state == "ACORDADO"

        // Nível real do microfone (só depois do chamado, privacidade
        // da sentinela continua: antes do "JARVIS" nada reage à voz).
        val micFresh = System.currentTimeMillis() - JarvisState.micLevelAt < 600
        val micTarget = if (micFresh && listening) JarvisState.micLevel else 0f
        smoothMic += (micTarget - smoothMic) * 0.45f
        val mic = smoothMic
        val hearingBoost = if (listening && JarvisState.hearing) 0.25f else 0f

        // Brilho-alvo de cada estado, com transição suave (sem tranco).
        val pulse = when (state) {
            "SENTINELA" -> 0.62f + 0.20f * sin(t * 1.6).toFloat()
            "ACORDADO" -> 0.95f + 0.05f * sin(t * 4.0).toFloat()
            "FALANDO" -> 0.88f + 0.12f * sin(t * 7.5).toFloat()
            "PENSANDO" -> 0.80f + 0.14f * sin(t * 5.5).toFloat()
            "RECONECTANDO" -> 0.55f + 0.35f * sin(t * 3.2).toFloat()
            else -> 0.34f + 0.06f * sin(t * 1.1).toFloat()
        }
        val glowTarget = (pulse + mic * 0.55f + hearingBoost)
            .coerceIn(0f, 1.45f) * if (eco) 0.55f else 1f
        smoothGlow += (glowTarget - smoothGlow) * 0.18f
        val glow = smoothGlow

        // Giro dos anéis: calmo esperando, rápido pensando.
        val spinSpeed = when (state) {
            "PENSANDO" -> 95f
            "ACORDADO" -> 26f
            "FALANDO" -> 34f
            "RECONECTANDO" -> 14f
            "DESLIGADO" -> 3f
            else -> 9f
        } * if (eco) 0.4f else 1f
        spin = (spin + spinSpeed * dt) % 360f

        val acc = accent(state)
        val soft = accentSoft(state)
        val deep = accentDeep(state)

        // ---- Halo de luz em camadas (a "luz acesa" da tela) ----
        val haloR = r * (1.02f + 0.10f * glow + 0.10f * mic)
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx, cy, haloR,
            intArrayOf(
                withAlpha(acc, (150 * glow).toInt()),
                withAlpha(deep, (70 * glow).toInt()),
                withAlpha(acc, 0)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, haloR, paint)
        paint.shader = null

        // ---- Disco base com profundidade (azul, nunca preto) ----
        paint.shader = RadialGradient(
            cx, cy - r * 0.20f, r * 0.92f,
            intArrayOf(
                withAlpha(deep, (105 + 90 * glow).toInt()),
                Color.parseColor(if (armor) "#331106" else "#062a47"),
                Color.parseColor(if (armor) "#1c0702" else "#041a2e")
            ),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r * 0.82f, paint)
        paint.shader = null

        // ---- Partículas de luz orbitando devagar ----
        if (!eco) {
            paint.style = Paint.Style.FILL
            for (i in 0 until 26) {
                val ang = (spin * 0.35f + i * 137.5f) * PI / 180.0
                val rr = r * (0.86f + 0.10f * ((i * 29 % 10) / 10f))
                val tw = 0.5f + 0.5f * sin(t * 2.4 + i * 1.7).toFloat()
                paint.color = soft
                paint.alpha = ((30 + 110 * tw) * glow).toInt().coerceIn(0, 255)
                canvas.drawCircle(
                    cx + (rr * cos(ang)).toFloat(),
                    cy + (rr * sin(ang)).toFloat(),
                    r * (0.008f + 0.010f * tw), paint
                )
            }
        }

        // ---- Anel segmentado do reator (10 segmentos acesos) ----
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.BUTT
        val segRect = RectF(cx - r * 0.755f, cy - r * 0.755f, cx + r * 0.755f, cy + r * 0.755f)
        paint.strokeWidth = r * 0.092f
        for (i in 0 until 10) {
            val lit = 0.60f + 0.40f * sin(t * 2.4 + i * 0.9).toFloat()
            paint.color = if (i % 2 == 0) acc else soft
            paint.alpha = ((110 + 145 * lit * glow)).toInt().coerceIn(0, 255)
            canvas.drawArc(segRect, spin + i * 36f + 3f, 29f, false, paint)
        }
        // Fios de luz nas bordas do anel
        paint.strokeWidth = r * 0.016f
        paint.color = Color.WHITE
        paint.alpha = (130 * glow).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r * 0.81f, paint)
        paint.alpha = (90 * glow).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r * 0.70f, paint)

        // ---- Anéis HUD contra-girando ----
        paint.strokeCap = Paint.Cap.ROUND
        val rectOuter = RectF(cx - r * 0.965f, cy - r * 0.965f, cx + r * 0.965f, cy + r * 0.965f)
        paint.strokeWidth = r * 0.020f
        paint.color = acc
        paint.alpha = (185 * glow).toInt().coerceIn(0, 255)
        canvas.drawArc(rectOuter, spin * 1.6f, 68f, false, paint)
        canvas.drawArc(rectOuter, spin * 1.6f + 180f, 68f, false, paint)
        paint.alpha = (80 * glow).toInt().coerceIn(0, 255)
        canvas.drawArc(rectOuter, spin * 1.6f + 90f, 28f, false, paint)
        canvas.drawArc(rectOuter, spin * 1.6f + 270f, 28f, false, paint)

        val rectMid = RectF(cx - r * 0.635f, cy - r * 0.635f, cx + r * 0.635f, cy + r * 0.635f)
        paint.strokeWidth = r * 0.024f
        paint.color = soft
        paint.alpha = (215 * glow).toInt().coerceIn(0, 255)
        for (k in 0 until 3) {
            canvas.drawArc(rectMid, -spin * 2.2f + k * 120f, 46f, false, paint)
        }

        // ---- Marcas de escala ----
        paint.strokeWidth = r * 0.032f
        paint.color = acc
        for (i in 0 until 24) {
            val ang = (spin * 1.2f + i * 15f) * PI / 180.0
            val long = i % 6 == 0
            val r1 = r * 0.865f
            val r2 = r * if (long) 0.928f else 0.898f
            paint.alpha = ((if (long) 235 else 115) * glow).toInt().coerceIn(0, 255)
            canvas.drawLine(
                cx + (r1 * cos(ang)).toFloat(), cy + (r1 * sin(ang)).toFloat(),
                cx + (r2 * cos(ang)).toFloat(), cy + (r2 * sin(ang)).toFloat(),
                paint
            )
        }
        paint.strokeCap = Paint.Cap.BUTT

        // ---- Pensando: arco dourado girando rápido ----
        if (state == "PENSANDO") {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = r * 0.050f
            paint.color = soft
            paint.alpha = 255
            paint.strokeCap = Paint.Cap.ROUND
            val rect = RectF(cx - r * 0.58f, cy - r * 0.58f, cx + r * 0.58f, cy + r * 0.58f)
            canvas.drawArc(rect, (t * 240 % 360).toFloat(), 110f, false, paint)
            paint.alpha = 140
            canvas.drawArc(rect, (t * 240 % 360).toFloat() + 180f, 60f, false, paint)
            paint.strokeCap = Paint.Cap.BUTT
        }

        // ---- Ouvindo o senhor: barras de voz REAIS ao redor ----
        // É aqui que ele VÊ que está falando com o JARVIS: a luz
        // sobe e desce com a voz dele, barra por barra.
        if (listening && !eco) {
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            val bars = 48
            for (i in 0 until bars) {
                val ang = i * 2 * PI / bars
                val wave = 0.5f + 0.5f * sin(i * 1.35 + t * 6.0).toFloat()
                val amp = (0.16f + mic * (0.55f + 0.45f * wave) +
                    hearingBoost * 0.35f * wave).coerceIn(0f, 1f)
                val r1 = r * 0.455f
                val r2 = r * (0.455f + 0.16f * amp)
                paint.strokeWidth = r * 0.020f
                paint.color = if (i % 4 == 0) Color.WHITE else soft
                paint.alpha = (90 + 165 * amp).toInt().coerceIn(0, 255)
                canvas.drawLine(
                    cx + (r1 * cos(ang)).toFloat(), cy + (r1 * sin(ang)).toFloat(),
                    cx + (r2 * cos(ang)).toFloat(), cy + (r2 * sin(ang)).toFloat(),
                    paint
                )
            }
            paint.strokeCap = Paint.Cap.BUTT
            // Anel que expande com a força da voz
            if (mic > 0.03f) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = r * 0.030f
                paint.color = soft
                paint.alpha = (70 + 185 * mic).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, r * (0.36f + 0.22f * mic), paint)
            }
        }

        // ---- JARVIS falando: onda pulsando no ritmo da fala ----
        if (state == "FALANDO" && !eco) {
            paint.style = Paint.Style.FILL
            val bars = 40
            for (i in 0 until bars) {
                val ang = i * 2 * PI / bars
                val amp = 0.5f + 0.5f * sin(t * 11 + i * 1.6).toFloat() *
                    sin(t * 5.2 + i * 0.55).toFloat()
                val rr = r * (0.45f + 0.11f * amp)
                paint.color = if (i % 3 == 0) Color.WHITE else soft
                paint.alpha = (100 + 155 * amp).toInt().coerceIn(0, 255)
                canvas.drawCircle(
                    cx + (rr * cos(ang)).toFloat(),
                    cy + (rr * sin(ang)).toFloat(),
                    r * (0.018f + 0.014f * amp), paint
                )
            }
        }

        // ---- Triângulo central + núcleo branco quente ----
        val triR = r * (0.315f + 0.016f * glow + 0.035f * mic)
        val tri = Path()
        for (i in 0 until 3) {
            val ang = -PI / 2 + i * 2 * PI / 3
            val x = cx + (triR * cos(ang)).toFloat()
            val y = cy + (triR * sin(ang)).toFloat()
            if (i == 0) tri.moveTo(x, y) else tri.lineTo(x, y)
        }
        tri.close()
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx, cy, triR * 1.25f,
            intArrayOf(
                withAlpha(soft, (150 * glow).toInt()),
                withAlpha(acc, (55 * glow).toInt()),
                withAlpha(acc, 0)
            ),
            floatArrayOf(0f, 0.7f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, triR * 1.25f, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = r * 0.034f
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = soft
        paint.alpha = (165 + 90 * glow).toInt().coerceIn(0, 255)
        canvas.drawPath(tri, paint)
        paint.style = Paint.Style.FILL
        paint.color = acc
        paint.alpha = (60 * glow).toInt().coerceIn(0, 255)
        canvas.drawPath(tri, paint)

        val coreR = r * (0.125f + 0.020f * glow + 0.035f * mic)
        paint.shader = RadialGradient(
            cx, cy, coreR * 2.4f,
            intArrayOf(
                withAlpha(Color.WHITE, 255),
                withAlpha(soft, (190 * glow).toInt()),
                withAlpha(acc, 0)
            ),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, coreR * 2.4f, paint)
        paint.shader = null
        paint.color = Color.WHITE
        paint.alpha = (200 + 55 * glow).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, max(coreR * 0.62f, 2f), paint)

        // Próximo quadro só se a tela está visível (bateria).
        if (isShown) postInvalidateDelayed(if (eco) 120 else 33)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            lastFrameNs = 0L
            invalidate()
        }
    }
}
