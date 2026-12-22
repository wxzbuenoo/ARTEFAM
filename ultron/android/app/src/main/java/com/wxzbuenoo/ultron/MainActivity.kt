package com.wxzbuenoo.ultron

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** ULTRON: reator limpo, um botao, endereco+chave do notebook. */
class MainActivity : Activity() {
    private lateinit var reator: ReatorView
    private lateinit var status: TextView
    private lateinit var endereco: EditText
    private lateinit var token: EditText
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("ultron", Context.MODE_PRIVATE)
        val raiz = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(48, 48, 48, 48)
        }
        reator = ReatorView(this)
        raiz.addView(reator, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        status = TextView(this).apply {
            text = "diga ULTRON"
            setTextColor(Color.rgb(56, 189, 248))
            textSize = 18f
            gravity = android.view.Gravity.CENTER
        }
        raiz.addView(status)
        val botao = Button(this).apply {
            text = if (UltronService.running) "Parar de ouvir"
                   else "Ligar escuta em segundo plano"
            setOnClickListener {
                if (UltronService.running) {
                    stopService(Intent(this@MainActivity,
                        UltronService::class.java))
                    text = "Ligar escuta em segundo plano"
                } else {
                    salvar()
                    pedirPermissoesELigar()
                    text = "Parar de ouvir"
                }
            }
        }
        raiz.addView(botao)
        endereco = EditText(this).apply {
            hint = "Endereço do notebook (https://...ts.net)"
            setText(prefs.getString("endereco", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        raiz.addView(endereco)
        token = EditText(this).apply {
            hint = "Chave do ULTRON (arquivo token.txt do notebook)"
            setText(prefs.getString("token", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        raiz.addView(token)
        val salvarBtn = Button(this).apply {
            text = "Salvar endereço e chave"
            setOnClickListener { salvar() }
        }
        raiz.addView(salvarBtn)
        setContentView(raiz)
        atualizar()
        checarAtualizacao()
    }

    private fun salvar() {
        getSharedPreferences("ultron", Context.MODE_PRIVATE).edit()
            .putString("endereco", endereco.text.toString().trim())
            .putString("token", token.text.toString().trim())
            .apply()
        status.text = "salvo, senhor"
    }

    private fun pedirPermissoesELigar() {
        val faltando = arrayOf(Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS).filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (faltando.isNotEmpty()) {
            requestPermissions(faltando.toTypedArray(), 1)
        } else {
            startForegroundService(Intent(this, UltronService::class.java))
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            startForegroundService(Intent(this, UltronService::class.java))
        } else {
            status.text = "preciso do microfone, senhor"
        }
    }

    private fun atualizar() {
        handler.postDelayed({
            reator.estado = UltronService.estado
            reator.invalidate()
            status.text = when (UltronService.estado) {
                "ouvindo" -> "ouvindo, senhor"
                "pensando" -> "trabalhando"
                "falando" -> ""
                else -> if (UltronService.running) "diga ULTRON"
                        else "escuta desligada"
            } + if (UltronService.ultimoTexto.isNotEmpty())
                "\nouvi: ${UltronService.ultimoTexto}" else ""
            atualizar()
        }, 700)
    }

    /** Autoatualizacao: update.json no repositorio do Lu. */
    private fun checarAtualizacao() {
        thread {
            try {
                val url = "https://raw.githubusercontent.com/" +
                    "wxzbuenoo/ARTEFAM/main/ultron/update.json"
                val texto = URL(url).openStream().bufferedReader().readText()
                val dados = JSONObject(texto)
                val versao = dados.optInt("versionCode", 1)
                val atual = packageManager
                    .getPackageInfo(packageName, 0).longVersionCode
                if (versao <= atual) return@thread
                val apkUrl = dados.optString("apkUrl")
                if (apkUrl.isEmpty()) return@thread
                val pasta = File(cacheDir, "updates").apply { mkdirs() }
                val arquivo = File(pasta, "jarvis-update.apk")
                val conn = URL(apkUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.inputStream.use { entrada ->
                    arquivo.outputStream().use { entrada.copyTo(it) }
                }
                val uri = Uri.parse(
                    "content://com.wxzbuenoo.ultron.fileprovider/update.apk")
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri,
                        "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runOnUiThread {
                    status.text = "atualização baixada, senhor"
                    startActivity(intent)
                }
            } catch (e: Exception) {
                // sem internet/sem atualizacao: segue ouvindo
            }
        }
    }
}

class ReatorView(context: Context) : View(context) {
    var estado = "esperando"
    private val tinta = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) * 0.21f
        val t = System.currentTimeMillis()
        val cor = when (estado) {
            "ouvindo" -> Color.rgb(34, 211, 238)
            "pensando" -> Color.rgb(251, 191, 36)
            "falando" -> Color.rgb(248, 113, 113)
            else -> Color.rgb(56, 189, 248)
        }
        val pulso = when (estado) {
            "falando" -> 0.55f + 0.45f * abs(sin(t / 130.0)).toFloat()
            "ouvindo" -> 0.7f + 0.3f * sin(t / 300.0).toFloat()
            else -> 0.45f + 0.25f * sin(t / 900.0).toFloat()
        }
        tinta.shader = RadialGradient(cx, cy, r * 2.6f,
            intArrayOf(cor, Color.argb(140, 20, 60, 90), Color.TRANSPARENT),
            floatArrayOf(0f, 0.25f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r * 2.6f, tinta)
        tinta.shader = null
        tinta.style = Paint.Style.STROKE
        tinta.color = cor
        for (i in 0..2) {
            tinta.strokeWidth = 2f + i
            val inicio = (t / (900f + i * 500) + i) * 57.3f
            canvas.drawArc(cx - r * (1 + i * 0.22f), cy - r * (1 + i * 0.22f),
                cx + r * (1 + i * 0.22f), cy + r * (1 + i * 0.22f),
                inicio, 240f, false, tinta)
        }
        tinta.style = Paint.Style.FILL
        tinta.color = cor
        tinta.alpha = 140
        canvas.drawCircle(cx, cy, r * 0.5f * (0.8f + pulso * 0.4f), tinta)
        tinta.alpha = 255
        tinta.color = Color.WHITE
        canvas.drawCircle(cx, cy, r * 0.34f * (0.8f + pulso * 0.45f), tinta)
        postInvalidateDelayed(50)
    }
}
