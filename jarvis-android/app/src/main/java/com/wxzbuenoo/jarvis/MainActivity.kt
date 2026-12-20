package com.wxzbuenoo.jarvis

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.app.Activity

/**
 * Tela do JARVIS: núcleo azul, botão de plantão e permissões.
 * O trabalho de verdade acontece no JarvisService, em segundo plano.
 */
class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var toggleButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#020812"))
            setPadding(64, 120, 64, 64)
        }

        val core = TextView(this).apply {
            text = "◉"
            textSize = 120f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#9fe8ff"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#06283d"))
                setStroke(4, Color.parseColor("#35c4ff"))
            }
            layoutParams = LinearLayout.LayoutParams(420, 420)
        }
        root.addView(core)

        root.addView(TextView(this).apply {
            text = "J.A.R.V.I.S."
            textSize = 34f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#c9f4ff"))
            setPadding(0, 48, 0, 8)
        })

        statusText = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#7fb8d8"))
            setPadding(0, 0, 0, 56)
        }
        root.addView(statusText)

        toggleButton = Button(this).apply {
            textSize = 18f
            setTextColor(Color.parseColor("#02131f"))
            background = GradientDrawable().apply {
                cornerRadius = 60f
                setColor(Color.parseColor("#35c4ff"))
            }
            setPadding(48, 28, 48, 28)
            setOnClickListener { onToggleClicked() }
        }
        root.addView(toggleButton)

        root.addView(TextView(this).apply {
            text = "Com o plantão ligado, pode fechar o aplicativo:\n" +
                "é só chamar \"JARVIS\" que ele responde, senhor."
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#4d7a99"))
            setPadding(0, 56, 0, 0)
        })

        root.addView(Button(this).apply {
            text = "Liberar bateria sem restrição"
            textSize = 14f
            setTextColor(Color.parseColor("#9fe8ff"))
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { openBatterySettings() }
        })

        setContentView(root)
        requestPermissionsIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun refreshUi() {
        if (JarvisService.running) {
            statusText.text = "DE PLANTÃO — ouvindo em segundo plano"
            toggleButton.text = "Desligar plantão"
        } else {
            statusText.text = "DESLIGADO"
            toggleButton.text = "Ligar plantão"
        }
    }

    private fun onToggleClicked() {
        if (JarvisService.running) {
            startService(Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_STOP))
            toggleButton.postDelayed({ refreshUi() }, 400)
            return
        }
        if (!hasMicPermission()) {
            requestPermissionsIfNeeded()
            statusText.text = "Permita o microfone para ligar o plantão, senhor."
            return
        }
        val intent = Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_START)
        startForegroundService(intent)
        toggleButton.postDelayed({ refreshUi() }, 600)
    }

    private fun hasMicPermission(): Boolean =
        checkSelfPermission( Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsIfNeeded() {
        val needed = mutableListOf<String>()
        if (!hasMicPermission()) needed.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission( Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), 1)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshUi()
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
