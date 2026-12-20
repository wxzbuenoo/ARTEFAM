package com.wxzbuenoo.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View

/**
 * Fundo HUD do painel: degradê profundo, grade sutil e brilho radial atrás
 * do núcleo. Desenhado uma vez (sem animação) para não gastar bateria.
 * Tema armadura troca o azul por vermelho/dourado; eco vira preto puro.
 */
class HudBackgroundView(context: Context) : View(context) {

    var armor: Boolean = false
    var eco: Boolean = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        if (eco) {
            canvas.drawColor(Color.BLACK)
            return
        }

        val top = if (armor) Color.parseColor("#1c0501") else Color.parseColor("#03101f")
        val bottom = if (armor) Color.parseColor("#0d0201") else Color.parseColor("#01050d")
        paint.shader = LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP)
        paint.style = Paint.Style.FILL
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        // Brilho radial atrás do núcleo (topo da tela).
        val glow = if (armor) Color.parseColor("#ff8a3d") else Color.parseColor("#1d9fe0")
        paint.shader = RadialGradient(
            w / 2f, h * 0.16f, w * 0.85f,
            intArrayOf(
                Color.argb(64, Color.red(glow), Color.green(glow), Color.blue(glow)),
                Color.argb(0, Color.red(glow), Color.green(glow), Color.blue(glow))
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h * 0.62f, paint)
        paint.shader = null

        // Grade sutil estilo HUD.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = glow
        paint.alpha = 14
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
        paint.alpha = 255
    }
}
