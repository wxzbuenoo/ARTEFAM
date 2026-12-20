package com.wxzbuenoo.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.math.sin

/**
 * Fundo elegante do painel (v17): degradê profundo azul-petróleo,
 * brilho radial atrás do núcleo, anéis concêntricos bem fracos,
 * grade HUD quase invisível, partículas de luz e vinheta nas bordas.
 * Desenhado uma vez (sem animação) para não gastar bateria.
 * Tema armadura troca o azul por vermelho/dourado; eco vira preto.
 */
class HudBackgroundView(context: Context) : View(context) {

    var armor: Boolean = false
    var eco: Boolean = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Partículas fixas (pseudo-aleatórias determinísticas): x, y, raio, brilho.
    private val stars: List<FloatArray> = (0 until 46).map { i ->
        val x = ((i * 37.7f + 13f) % 100f) / 100f
        val y = ((i * 53.3f + 7f) % 100f) / 100f
        val r = 0.8f + (i % 3) * 0.7f
        val a = 22f + (i % 5) * 13f
        floatArrayOf(x, y, r, a)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        if (eco) {
            canvas.drawColor(Color.BLACK)
            return
        }

        val top = if (armor) Color.parseColor("#200601") else Color.parseColor("#041426")
        val mid = if (armor) Color.parseColor("#140301") else Color.parseColor("#020b18")
        val bottom = if (armor) Color.parseColor("#0a0101") else Color.parseColor("#01040a")
        paint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(top, mid, bottom),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.style = Paint.Style.FILL
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        val glow = if (armor) Color.parseColor("#ff8a3d") else Color.parseColor("#1da9e8")

        // Brilho radial atrás do núcleo (topo da tela).
        paint.shader = RadialGradient(
            w / 2f, h * 0.15f, w * 0.92f,
            intArrayOf(
                Color.argb(78, Color.red(glow), Color.green(glow), Color.blue(glow)),
                Color.argb(26, Color.red(glow), Color.green(glow), Color.blue(glow)),
                Color.argb(0, Color.red(glow), Color.green(glow), Color.blue(glow))
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h * 0.66f, paint)
        paint.shader = null

        // Segundo brilho discreto no rodapé, para profundidade.
        paint.shader = RadialGradient(
            w / 2f, h * 1.02f, w * 0.85f,
            intArrayOf(
                Color.argb(34, Color.red(glow), Color.green(glow), Color.blue(glow)),
                Color.argb(0, Color.red(glow), Color.green(glow), Color.blue(glow))
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, h * 0.55f, w, h, paint)
        paint.shader = null

        // Anéis concêntricos fracos centrados no núcleo.
        paint.style = Paint.Style.STROKE
        paint.color = glow
        for (i in 1..4) {
            paint.strokeWidth = 1.2f
            paint.alpha = 16 - i * 3
            canvas.drawCircle(w / 2f, h * 0.15f, w * (0.30f + i * 0.17f), paint)
        }

        // Grade HUD quase invisível.
        paint.strokeWidth = 1f
        paint.alpha = 9
        val step = w / 9f
        var x = step
        while (x < w) {
            canvas.drawLine(x, 0f, x, h, paint)
            x += step
        }
        var y = step
        while (y < h) {
            canvas.drawLine(0f, y, w, y, paint)
            y += step
        }

        // Partículas de luz.
        paint.style = Paint.Style.FILL
        paint.color = if (armor) Color.parseColor("#ffd9a0") else Color.parseColor("#b8f1ff")
        for (s in stars) {
            paint.alpha = s[3].toInt()
            canvas.drawCircle(s[0] * w, s[1] * h, s[2] * resources.displayMetrics.density, paint)
        }

        // Vinheta: escurece as bordas e foca no centro.
        paint.shader = RadialGradient(
            w / 2f, h * 0.42f, maxOf(w, h) * 0.78f,
            intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(120, 0, 0, 0)),
            floatArrayOf(0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        paint.alpha = 255
    }
}
