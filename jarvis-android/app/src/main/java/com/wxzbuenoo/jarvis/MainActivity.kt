package com.wxzbuenoo.jarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Painel de controle do JARVIS (HUD): estado do plantão, telemetria,
 * protocolos ativos, botões rápidos e registro das últimas interações.
 * O trabalho de verdade acontece no JarvisService, em segundo plano;
 * a tela lê o estado compartilhado (JarvisState) em polling curto.
 */
class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var coreText: TextView
    private lateinit var modeText: TextView
    private lateinit var telemetryText: TextView
    private lateinit var heardText: TextView
    private lateinit var replyText: TextView
    private lateinit var protocolsText: TextView
    private lateinit var logText: TextView
    private lateinit var toggleButton: Button

    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshUi()
            main.postDelayed(this, 700)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun panelBackground(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(14).toFloat()
        setColor(Color.parseColor("#04182b"))
        setStroke(2, Color.parseColor("#14557e"))
    }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 11f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        setTextColor(Color.parseColor("#35c4ff"))
        letterSpacing = 0.18f
    }

    private fun valueText(size: Float = 15f): TextView = TextView(this).apply {
        textSize = size
        setTextColor(Color.parseColor("#c9f4ff"))
        setPadding(0, dp(4), 0, 0)
    }

    private fun panel(title: String, content: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBackground()
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            addView(label(title))
            addView(content)
        }

    private fun quickButton(text: String, command: String): Button = Button(this).apply {
        this.text = text
        textSize = 14f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        setTextColor(Color.parseColor("#9fe8ff"))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor("#06283d"))
            setStroke(2, Color.parseColor("#35c4ff"))
        }
        layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply {
            marginStart = dp(4); marginEnd = dp(4); topMargin = dp(8)
        }
        setOnClickListener { sendCommand(command) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#020812"))
            setPadding(dp(20), dp(36), dp(20), dp(32))
        }

        coreText = TextView(this).apply {
            text = "◉"
            textSize = 64f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#9fe8ff"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#06283d"))
                setStroke(4, Color.parseColor("#35c4ff"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(150), dp(150))
        }
        root.addView(coreText)

        root.addView(TextView(this).apply {
            text = "J.A.R.V.I.S."
            textSize = 30f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#c9f4ff"))
            letterSpacing = 0.12f
            setPadding(0, dp(16), 0, 0)
        })

        modeText = TextView(this).apply {
            textSize = 14f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#35c4ff"))
            letterSpacing = 0.2f
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(modeText)

        telemetryText = valueText(14f).apply {
            typeface = Typeface.MONOSPACE
        }
        root.addView(panel("TELEMETRIA", telemetryText))

        heardText = valueText()
        root.addView(panel("ÚLTIMO COMANDO", heardText))

        replyText = valueText()
        root.addView(panel("ÚLTIMA RESPOSTA", replyText))

        protocolsText = valueText(14f).apply { typeface = Typeface.MONOSPACE }
        root.addView(panel("PROTOCOLOS ATIVOS", protocolsText))

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(quickButton("BRIEFING", "briefing"))
        row1.addView(quickButton("DIAGNÓSTICO", "diagnostico"))
        root.addView(row1)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(quickButton("TIMER 5 MIN", "timer de 5 minutos"))
        row2.addView(quickButton("COMANDOS", "comandos"))
        root.addView(row2)

        toggleButton = Button(this).apply {
            textSize = 17f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#02131f"))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#35c4ff"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(58)
            ).apply { topMargin = dp(20) }
            setOnClickListener { onToggleClicked() }
        }
        root.addView(toggleButton)

        logText = valueText(12.5f).apply {
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#7fb8d8"))
        }
        root.addView(panel("REGISTRO", logText))

        root.addView(Button(this).apply {
            text = "Liberar bateria sem restrição"
            textSize = 14f
            setTextColor(Color.parseColor("#9fe8ff"))
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { openBatterySettings() }
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#020812"))
            addView(root)
        })
        requestPermissionsIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        main.removeCallbacks(pollRunnable)
        main.post(pollRunnable)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(pollRunnable)
    }

    private fun refreshUi() {
        val running = JarvisService.running
        val mode = if (running) JarvisState.mode else "DESLIGADO"
        modeText.text = when (mode) {
            "SENTINELA" -> "● SENTINELA — esperando o chamado"
            "ACORDADO" -> "● ACORDADO — ouvindo o senhor"
            "FALANDO" -> "● FALANDO"
            "PENSANDO" -> "● PENSANDO"
            else -> "○ DESLIGADO"
        }
        coreText.setTextColor(
            Color.parseColor(if (running) "#9fe8ff" else "#2c5a78")
        )
        toggleButton.text = if (running) "DESLIGAR PLANTÃO" else "LIGAR PLANTÃO"

        val level = batteryLevel()
        telemetryText.text = buildString {
            append("ESTADO   $mode\n")
            append("BATERIA  ${if (level >= 0) "$level%" else "—"}\n")
            append("MIC      ${JarvisState.micStatus}\n")
            append("CÉREBRO  online (Kilo :free)")
        }
        heardText.text = JarvisState.lastHeard
        replyText.text = JarvisState.lastReply

        val now = System.currentTimeMillis()
        val protocols = synchronized(JarvisState.protocols) { JarvisState.protocols.toList() }
        protocolsText.text = if (protocols.isEmpty()) {
            "nenhum"
        } else {
            protocols.joinToString("\n") { p ->
                val left = maxOf(0L, (p.endsAt - now) / 1000)
                "${p.label} — ${left / 60}:${"%02d".format(left % 60)}"
            }
        }

        val entries = synchronized(JarvisState.log) { JarvisState.log.toList() }
        logText.text = if (entries.isEmpty()) "sem interações ainda" else entries.joinToString("\n")
    }

    private fun sendCommand(command: String) {
        if (!hasMicPermission()) {
            requestPermissionsIfNeeded()
            modeText.text = "PERMITA O MICROFONE, SENHOR"
            return
        }
        val intent = Intent(this, JarvisService::class.java)
            .setAction(JarvisService.ACTION_COMMAND)
            .putExtra(JarvisService.EXTRA_COMMAND, command)
        startForegroundService(intent)
    }

    private fun onToggleClicked() {
        if (JarvisService.running) {
            startService(Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_STOP))
            return
        }
        if (!hasMicPermission()) {
            requestPermissionsIfNeeded()
            modeText.text = "PERMITA O MICROFONE, SENHOR"
            return
        }
        startForegroundService(
            Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_START)
        )
    }

    private fun batteryLevel(): Int {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return -1
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) level * 100 / scale else -1
    }

    private fun hasMicPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsIfNeeded() {
        val needed = mutableListOf<String>()
        if (!hasMicPermission()) needed.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), 1)
        }
    }

    /** Abre a tela do sistema para tirar o app da economia de bateria. */
    private fun openBatterySettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) { /* sem tela disponível neste aparelho */ }
        }
    }
}
