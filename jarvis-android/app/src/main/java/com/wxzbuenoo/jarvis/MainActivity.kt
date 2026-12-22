package com.wxzbuenoo.jarvis

import android.Manifest
import android.animation.ObjectAnimator
import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.content.Context
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.speech.tts.TextToSpeech
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Painel do JARVIS (v19, limpo): só núcleo, estado em frase simples,
 * agentes e os botões Plantão/Falar/Resumo. Sem "Mais opções" e sem
 * listas de informação — tudo continua funcionando por comando de voz
 * ("JARVIS, comandos" lista falado). Toque só aparece quando é
 * necessário: permitir microfone, autorizar notificações, instalar
 * atualização ou enviar pedido pra Gi.
 * (HUD v6): fundo com grade e brilho, núcleo
 * animado maior reagindo ao estado e ao nível do microfone, medidor de mic
 * ao vivo, telemetria, protocolos, memória, anotações, ajustes de voz,
 * tema armadura, modo econômico, silenciar apito e plantão no boot.
 * O trabalho acontece no JarvisService; a tela lê JarvisState/Prefs.
 */
class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var core: CoreView
    private lateinit var hudBackground: HudBackgroundView
    private lateinit var micMeter: MicMeterView
    private lateinit var micLabel: TextView
    private lateinit var partialText: TextView
    private lateinit var titleText: TextView
    private lateinit var modeText: TextView
    private lateinit var permissionBanner: TextView
    private lateinit var permissionButton: Button
    private var micPermissionRequested = false
    private lateinit var telemetryText: TextView
    private lateinit var heardText: TextView
    private lateinit var replyText: TextView
    private lateinit var protocolsText: TextView
    private lateinit var agentsText: TextView
    private lateinit var agentsLine: TextView
    private lateinit var evolutionLine: TextView
    private lateinit var voiceLine: TextView
    private lateinit var voiceWave: VoiceWaveView
    private lateinit var memoryText: TextView
    private lateinit var logText: TextView
    private lateinit var toggleButton: Button
    private lateinit var armorSwitch: Switch
    private lateinit var ecoSwitch: Switch
    private lateinit var bootSwitch: Switch
    private lateinit var beepSwitch: Switch
    private lateinit var ignoreAppsSwitch: Switch
    private lateinit var proactiveSwitch: Switch
    private lateinit var updateText: TextView
    private lateinit var updateProgressBar: ProgressBar
    private lateinit var updateUrlField: EditText
    private lateinit var apkUrlField: EditText
    private lateinit var updateAutoSwitch: Switch
    private lateinit var sentinelButton: Button
    private lateinit var buttonOnlyButton: Button
    private lateinit var bluetoothText: TextView
    private lateinit var bluetoothDevicesBox: LinearLayout
    private lateinit var giText: TextView
    private lateinit var giReplyField: EditText
    private lateinit var giEndpointField: EditText
    private lateinit var giEndpointSwitch: Switch
    private lateinit var tasksText: TextView
    private lateinit var taskField: EditText
    private lateinit var investText: TextView
    private lateinit var moreBox: LinearLayout
    private lateinit var actionButton: Button
    private var actionKind = ""
    private lateinit var appField: EditText
    private lateinit var phoneText: TextView
    private lateinit var securityText: TextView
    private lateinit var securityFindingsBox: LinearLayout

    companion object {
        const val EXTRA_SHARE_GI = "share_gi"
        const val EXTRA_REQUEST = "request" // vivo | battery | notify
    }
    private lateinit var rootLayout: LinearLayout
    private val panels = mutableListOf<LinearLayout>()
    private val labels = mutableListOf<TextView>()
    private val quickButtons = mutableListOf<Button>()

    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshUi()
            main.postDelayed(this, 400)
        }
    }

    // Paleta (azul JARVIS / vermelho-dourado armadura)
    private fun accent() =
        if (Prefs.armor(this)) Color.parseColor("#ffcf5c") else Color.parseColor("#35c4ff")
    private fun accentSoft() =
        if (Prefs.armor(this)) Color.parseColor("#ffd9a0") else Color.parseColor("#9fe8ff")
    private fun panelColor() =
        if (Prefs.armor(this)) Color.parseColor("#220b04") else Color.parseColor("#04182b")
    private fun panelStroke() =
        if (Prefs.armor(this)) Color.parseColor("#7e3a14") else Color.parseColor("#14557e")
    private fun bgColor() =
        if (Prefs.eco(this)) Color.BLACK
        else if (Prefs.armor(this)) Color.parseColor("#120402")
        else Color.parseColor("#020812")

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun panelBackground(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(panelColor(), bgColor())
    ).apply {
        cornerRadius = dp(24).toFloat()
        setStroke(2, panelStroke())
    }

    /** v17: cores dos 6 agentes (ícone/ponto de cada um). */
    private fun agentColor(index: Int): Int = Color.parseColor(
        arrayOf("#2fc7ff", "#7ee787", "#ffd166", "#ff9f6e", "#c792ff", "#ff7eb6")[index % 6]
    )
    private fun agentIcon(index: Int): String =
        arrayOf("◉", "▣", "✓", "▤", "⬢", "✦")[index % 6]

    /** v17: toque com vida — botão encolhe de leve e volta. */
    private fun pressFx(view: View) {
        view.animate().scaleX(0.965f).scaleY(0.965f).setDuration(70)
            .withEndAction {
                view.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            }.start()
    }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 11.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(accent())
        letterSpacing = 0.22f
    }.also { labels.add(it) }

    private fun valueText(size: Float = 15f): TextView = TextView(this).apply {
        textSize = size
        setTextColor(Color.parseColor("#e8f8ff"))
        setPadding(0, dp(5), 0, 0)
        setLineSpacing(0f, 1.15f)
    }

    private fun panel(title: String, content: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBackground()
            elevation = dp(10).toFloat()
            setPadding(dp(19), dp(16), dp(19), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
            addView(label(title))
            addView(content)
        }.also { panels.add(it) }

    private fun buttonBackground(): RippleDrawable {
        val base = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(panelColor(), bgColor())
        ).apply {
            cornerRadius = dp(20).toFloat()
            setStroke(2, accent())
        }
        return RippleDrawable(ColorStateList.valueOf(accent()), base, null)
    }

    private fun quickButton(text: String, command: String): Button = Button(this).apply {
        this.text = text
        textSize = 13.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = 0.06f
        setTextColor(accentSoft())
        background = buttonBackground()
        stateListAnimator = null
        layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f).apply {
            marginStart = dp(4); marginEnd = dp(4); topMargin = dp(9)
        }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            sendCommand(command)
        }
    }.also { quickButtons.add(it) }

    /** Botão grande do essencial, fácil de tocar rápido (v10). */
    private fun bigButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 15.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(accentSoft())
            background = buttonBackground()
            stateListAnimator = null
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(0, dp(66), 1f).apply {
                marginStart = dp(5); marginEnd = dp(5); topMargin = dp(11)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                pressFx(it)
                onClick()
            }
        }.also { quickButtons.add(it) }

    private fun toggleRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit): Switch =
        Switch(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(Color.parseColor("#e8f8ff"))
            isChecked = checked
            setPadding(0, dp(7), 0, dp(7))
            setOnCheckedChangeListener { view, value ->
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onChange(value)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        JarvisState.armor = Prefs.armor(this)
        JarvisState.eco = Prefs.eco(this)
        restoreMutedStreamsIfIdle()

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(34), dp(22), dp(36))
        }

        core = CoreView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(216), dp(216))
            contentDescription = "Núcleo do JARVIS — toque para falar"
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                talkNow()
            }
            // v21: toque longo no núcleo conecta o servidor do agente
            // (endereço + token só dele, guardados só no aparelho).
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                serverDialog()
                true
            }
        }
        rootLayout.addView(core)

        titleText = TextView(this).apply {
            text = "J.A.R.V.I.S."
            textSize = 31f
            typeface = Typeface.create("sans-serif-light", Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#f2fbff"))
            letterSpacing = 0.30f
            setPadding(dp(10), dp(16), 0, 0)
        }
        rootLayout.addView(titleText)

        // v26: boca/onda de voz bonita sob o título.
        voiceWave = VoiceWaveView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(240), dp(44))
                .apply { topMargin = dp(10); gravity = Gravity.CENTER_HORIZONTAL }
            contentDescription = "Onda de voz do JARVIS"
        }
        rootLayout.addView(voiceWave)

        modeText = TextView(this).apply {
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setTextColor(accentSoft())
            letterSpacing = 0.04f
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(Color.argb(38, 47, 199, 255))
                setStroke(1, Color.argb(90, 47, 199, 255))
            }
            setPadding(dp(18), dp(8), dp(18), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        rootLayout.addView(modeText)

        // v13: aviso claro quando falta permissão de microfone, com
        // botão para conceder — nunca morrer em silêncio.
        permissionBanner = TextView(this).apply {
            text = "Microfone sem permissão, senhor. Sem ela eu não consigo ouvir."
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#ffb74d"))
            setPadding(dp(10), dp(10), dp(10), dp(4))
            visibility = View.GONE
        }
        rootLayout.addView(permissionBanner)
        permissionButton = Button(this).apply {
            text = "PERMITIR MICROFONE"
            textSize = 15f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#02131f"))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#ffb74d"))
            }
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            ).apply { topMargin = dp(8) }
            visibility = View.GONE
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (!micPermissionRequested ||
                    shouldShowRequestPermissionRationale(
                        Manifest.permission.RECORD_AUDIO
                    )
                ) {
                    micPermissionRequested = true
                    requestPermissions(
                        arrayOf(Manifest.permission.RECORD_AUDIO), 1
                    )
                } else {
                    // Negada de vez: só nas configurações do app.
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (_: Exception) { }
                }
            }
        }
        rootLayout.addView(permissionButton)

        // Medidor de nível do microfone + o que ele está ouvindo agora.
        micLabel = label("MICROFONE").apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(6))
            visibility = View.GONE // v15: fora da tela principal
        }
        // v19: diagnóstico do microfone fora da tela.
        micMeter = MicMeterView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38)
            )
            contentDescription = "Nível do microfone"
            visibility = View.GONE // v15: diagnóstico fica em Mais
        }
        partialText = TextView(this).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(accentSoft())
            setPadding(dp(10), dp(6), dp(10), 0)
            minHeight = dp(22)
            visibility = View.GONE // v15: tela principal limpa
        }

        toggleButton = Button(this).apply {
            textSize = 17f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#02131f"))
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(64)
            ).apply { topMargin = dp(24) }
            elevation = dp(12).toFloat()
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                pressFx(it)
                onToggleClicked()
            }
        }
        rootLayout.addView(toggleButton)
        refreshToggleBackground()

        // Essencial bem na cara (v10): botões grandes, sem caçar no painel.
        val essentialRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        essentialRow1.addView(bigButton("◉  FALAR") { talkNow() })
        essentialRow1.addView(bigButton("☀  RESUMO") {
            sendCommand("resumo do dia")
        })
        rootLayout.addView(essentialRow1)
        // v19: frente só com Plantão/Falar/Resumo; o resto é por voz.
        // v17: os 6 agentes como selos coloridos, sem poluir.
        val agentsTitle = TextView(this).apply {
            text = "6 AGENTES NA EQUIPE"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#6fa8c4"))
            letterSpacing = 0.24f
            setPadding(dp(8), dp(20), 0, dp(8))
        }
        rootLayout.addView(agentsTitle)
        for (rowStart in listOf(0, 3)) {
            val chipRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (i in rowStart until rowStart + 3) {
                val agent = JarvisState.namedAgents[i]
                chipRow.addView(TextView(this).apply {
                    text = agentIcon(i) + "  " + agent.name.removePrefix("Agente ")
                    textSize = 12.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    gravity = Gravity.CENTER
                    setTextColor(agentColor(i))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(999).toFloat()
                        val c = agentColor(i)
                        setColor(Color.argb(30, Color.red(c), Color.green(c), Color.blue(c)))
                        setStroke(1, Color.argb(110, Color.red(c), Color.green(c), Color.blue(c)))
                    }
                    setPadding(dp(13), dp(7), dp(13), dp(7))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(4); marginEnd = dp(4); topMargin = dp(7) }
                })
            }
            rootLayout.addView(chipRow)
        }
        agentsLine = TextView(this).apply {
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#9fe8ff"))
            setPadding(dp(8), dp(10), dp(8), 0)
        }
        rootLayout.addView(agentsLine)
        // v25: autoevolução em uma linha curta, sem poluir o painel.
        Evolution.refreshState(this)
        evolutionLine = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#7fd4a8"))
            setPadding(dp(8), dp(6), dp(8), 0)
        }
        rootLayout.addView(evolutionLine)
        // v26: diagnóstico simples da fonte da voz, uma linha só.
        voiceLine = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#9fe8ff"))
            setPadding(dp(8), dp(4), dp(8), 0)
        }
        rootLayout.addView(voiceLine)
        rootLayout.addView(TextView(this).apply {
            text = "É só falar: \"JARVIS, ...\""
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#6fa8c4"))
            setPadding(0, dp(8), 0, 0)
        })

        // v19: sem "Mais opções". Um único botão simples aparece só
        // quando um toque é necessário (autorizar notificações,
        // instalar atualização, enviar pedido pra Gi).
        actionButton = Button(this).apply {
            textSize = 15f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#02131f"))
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#ffb74d"))
            }
            stateListAnimator = null
            elevation = dp(10).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(60)
            ).apply { topMargin = dp(24) }
            visibility = View.GONE
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                pressFx(it)
                when (actionKind) {
                    "update" -> downloadUpdateFromPanel()
                    "vivo" -> requestCallScreeningRole()
                    "battery" -> requestBatteryExemption()
                    "notify" -> PhoneControl.openNotificationAccess(this@MainActivity)
                    "gi" -> shareGiRequests()
                }
            }
        }
        rootLayout.addView(actionButton)

        // Painéis internos antigos: construídos mas NUNCA mostrados
        // (v19). As funções seguem vivas por voz e pelos fluxos de
        // toque necessário acima; nada de lista de informação na tela.
        moreBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        // v15: atalhos que saíram da frente + agentes nomeados.
        val shortcutBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val shortcutRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        shortcutRow1.addView(bigButton("TAREFAS") { sendCommand("minhas tarefas") })
        shortcutRow1.addView(bigButton("PEDIR PRA GI") { talkNow() })
        shortcutBox.addView(shortcutRow1)
        val shortcutRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        shortcutRow2.addView(bigButton("LANTERNA") { sendCommand("lanterna") })
        shortcutRow2.addView(bigButton("NÃO PERTURBE") {
            sendCommand("ativa o nao perturbe")
        })
        shortcutBox.addView(shortcutRow2)
        moreBox.addView(panel("ATALHOS", shortcutBox))

        val namedAgentsText = valueText(14f).apply {
            text = JarvisState.namedAgents.mapIndexed { i, a ->
                agentIcon(i) + " ${a.name} — ativo · ${a.role}"
            }.joinToString("\n") + "\n\nTodos ativos, trabalhando em paralelo. " +
                "Pergunte \"quantos agentes\" para ouvir a lista. " +
                "O JARVIS é a IA própria do Lucas: cérebro, memória e " +
                "agentes dele, funcionando sozinho no celular. A ponte " +
                "pra Gi é só uma função opcional."
        }
        moreBox.addView(panel("MEUS AGENTES (6 ATIVOS)", namedAgentsText))

        telemetryText = valueText(14f).apply { typeface = Typeface.MONOSPACE }
        moreBox.addView(panel("DIAGNÓSTICO", telemetryText))

        heardText = valueText()
        moreBox.addView(panel("ÚLTIMO COMANDO", heardText))

        replyText = valueText()
        moreBox.addView(panel("ÚLTIMA RESPOSTA", replyText))

        protocolsText = valueText(14f).apply { typeface = Typeface.MONOSPACE }
        moreBox.addView(panel("PROTOCOLOS ATIVOS", protocolsText))

        // v13: vários agentes/tarefas ao mesmo tempo, num só lugar.
        agentsText = valueText(13.5f)
        moreBox.addView(panel("AGENTES / TAREFAS EM PARALELO", agentsText))

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(quickButton("BRIEFING", "briefing"))
        row1.addView(quickButton("DIAGNÓSTICO", "diagnostico"))
        moreBox.addView(row1)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(quickButton("TIMER 5 MIN", "timer de 5 minutos"))
        row2.addView(quickButton("COMANDOS", "comandos"))
        moreBox.addView(row2)

        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row3.addView(quickButton("CLIMA", "clima"))
        row3.addView(quickButton("WHATSAPP ARTEFAM", "whatsapp da artefam"))
        moreBox.addView(row3)



        // Controle do celular (v10): botões grandes, limites honestos.
        val phoneBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        phoneText = valueText(13f).apply {
            text = "Por voz: \"liga a lanterna\", \"ativa o não perturbe\", " +
                "\"abre o YouTube\", \"volume pra 50 por cento\", " +
                "\"onde eu estou\", \"ler notificações\". O Android não dá " +
                "acesso total a um app: Wi-Fi, modo avião e Bluetooth abrem " +
                "a tela para o seu toque, e ligar/mandar mensagem sempre " +
                "para na sua confirmação — nada é enviado sozinho."
            setTextColor(Color.parseColor("#8fc3de"))
        }
        phoneBox.addView(phoneText)
        fun phoneRow(vararg buttons: Pair<String, String>): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            buttons.forEach { (label, command) ->
                row.addView(quickButton(label, command))
            }
            return row
        }
        phoneBox.addView(phoneRow(
            "LANTERNA" to "lanterna",
            "NÃO PERTURBE" to "ativa o nao perturbe"
        ))
        phoneBox.addView(phoneRow(
            "VOLUME +" to "aumenta o volume",
            "VOLUME −" to "abaixa o volume"
        ))
        phoneBox.addView(phoneRow(
            "BRILHO +" to "aumenta o brilho",
            "BRILHO −" to "abaixa o brilho"
        ))
        phoneBox.addView(phoneRow(
            "WI-FI" to "abre o wifi",
            "MODO AVIÃO" to "modo aviao"
        ))
        phoneBox.addView(phoneRow(
            "CÂMERA" to "abre a camera",
            "ONDE ESTOU" to "onde eu estou"
        ))
        phoneBox.addView(phoneRow(
            "ALARME" to "despertador",
            "BATERIA E ESPAÇO" to "armazenamento"
        ))
        phoneBox.addView(phoneRow(
            "LIGAR" to "telefone",
            "WHATSAPP" to "abre o whatsapp"
        ))
        phoneBox.addView(phoneRow(
            "LER NOTIFICAÇÕES" to "ler notificacoes",
            "PERMITIR NOTIFICAÇÕES" to "libera as notificacoes"
        ))
        appField = EditText(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#e8f8ff"))
            setHintTextColor(Color.parseColor("#4d7d99"))
            hint = "nome do aplicativo (ex.: YouTube)"
            isSingleLine = true
        }
        phoneBox.addView(appField)
        val appRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        appRow.addView(quickButton("ABRIR APLICATIVO", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val app = appField.text.toString().trim()
                if (app.isNotBlank()) sendCommand("abre o $app")
            }
        })
        appRow.addView(quickButton("PERMITIR CONTATOS E LOCAL", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                requestPhonePermissions()
            }
        })
        phoneBox.addView(appRow)
        phoneBox.addView(valueText(12f).apply {
            text = "Contatos e localização só são usados se você permitir " +
                "aqui. Notificações só são lidas se você autorizar o acesso " +
                "na tela do Android."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        moreBox.addView(panel("CONTROLE DO CELULAR", phoneBox))

        // Segurança do celular (v12): diagnóstico honesto, não é antivírus.
        val securityBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        securityBox.addView(valueText(13f).apply {
            text = "O JARVIS aponta sinais suspeitos: aplicativo fora da " +
                "Play Store, permissão perigosa, acessibilidade, ler " +
                "notificações, sobrepor a tela e administrador do aparelho. " +
                "Quem detecta vírus de verdade é o Play Protect do Google. " +
                "Nada é apagado sozinho: desinstalar sempre confirma na " +
                "tela do sistema, com o seu toque."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        securityText = valueText(14f).apply {
            text = "Ainda não verificado. Toque em VERIFICAR AGORA ou " +
                "fale \"JARVIS, verifica vírus\"."
        }
        securityBox.addView(securityText)
        val securityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        securityRow.addView(quickButton("VERIFICAR AGORA", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                runSecurityScan()
            }
        })
        securityRow.addView(quickButton("PLAY PROTECT", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                SecurityCheck.openPlayProtect(this@MainActivity)
            }
        })
        securityBox.addView(securityRow)
        securityFindingsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        securityBox.addView(securityFindingsBox)
        val cleanRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        cleanRow.addView(quickButton("LIMPAR CACHE DO JARVIS", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val freed = SecurityCheck.clearOwnCache(this@MainActivity)
                Toast.makeText(
                    this@MainActivity,
                    "Cache do JARVIS limpo: $freed MB",
                    Toast.LENGTH_SHORT
                ).show()
                runSecurityScan()
            }
        })
        cleanRow.addView(quickButton("VER DOWNLOADS", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                SecurityCheck.openDownloads(this@MainActivity)
            }
        })
        securityBox.addView(cleanRow)
        moreBox.addView(panel("SEGURANÇA DO CELULAR", securityBox))

        // Privacidade da escuta (v6): sentinela estrito ou só no botão.
        val privacyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        privacyBox.addView(valueText(13f).apply {
            text = "Para acordar pelo nome, o celular precisa escutar só a " +
                "palavra “JARVIS” (igual “Ok Google”). Enquanto você não " +
                "chamar, nada do que for ouvido é processado, guardado ou " +
                "mostrado. Se preferir, o microfone fica totalmente " +
                "desligado e só liga quando você tocar no núcleo."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        val privacyRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        sentinelButton = quickButton("SENTINELA (PELO NOME)", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                setListenMode("sentinela")
            }
        }
        buttonOnlyButton = quickButton("SÓ NO BOTÃO", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                setListenMode("botao")
            }
        }
        privacyRow.addView(sentinelButton)
        privacyRow.addView(buttonOnlyButton)
        privacyBox.addView(privacyRow)
        val talkRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        talkRow.addView(quickButton("FALAR AGORA", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                talkNow()
            }
        })
        privacyBox.addView(talkRow)
        moreBox.addView(panel("PRIVACIDADE DA ESCUTA", privacyBox))

        // Atualização dentro do app (v6)
        val updateBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        updateText = valueText(14f)
        updateBox.addView(updateText)
        updateProgressBar = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(10)
            ).apply { topMargin = dp(8) }
        }
        updateBox.addView(updateProgressBar)
        val updateRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        updateRow.addView(quickButton("VERIFICAR ATUALIZAÇÃO", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                checkUpdateFromPanel()
            }
        })
        updateRow.addView(quickButton("BAIXAR E INSTALAR", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                downloadUpdateFromPanel()
            }
        })
        updateBox.addView(updateRow)
        updateAutoSwitch = toggleRow(
            "Verificar sozinho 1x por dia", Prefs.updateAutoCheck(this)
        ) { value -> Prefs.setUpdateAutoCheck(this, value) }
        updateBox.addView(updateAutoSwitch)
        // v18: baixa sozinho, só pede o toque de instalar.
        updateBox.addView(toggleRow(
            "Baixar sozinho e pedir só o toque de instalar",
            Prefs.updateAutoDownload(this)
        ) { value -> Prefs.setUpdateAutoDownload(this, value) })
        updateBox.addView(valueText(12f).apply {
            text = "Endereço do arquivo de versão (update.json):"
            setTextColor(Color.parseColor("#8fc3de"))
        })
        updateUrlField = EditText(this).apply {
            setText(Prefs.updateManifestUrl(this@MainActivity))
            textSize = 12f
            setTextColor(Color.parseColor("#e8f8ff"))
            setHintTextColor(Color.parseColor("#4d7d99"))
            hint = Updater.DEFAULT_MANIFEST_URL
            isSingleLine = false
        }
        updateBox.addView(updateUrlField)
        updateBox.addView(valueText(12f).apply {
            text = "Link do APK novo (só se a Gi mandar um link direto):"
            setTextColor(Color.parseColor("#8fc3de"))
        })
        apkUrlField = EditText(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#e8f8ff"))
            setHintTextColor(Color.parseColor("#4d7d99"))
            hint = "cole aqui o link .apk que a Gi mandar"
            isSingleLine = false
        }
        updateBox.addView(apkUrlField)
        updateBox.addView(valueText(12f).apply {
            text = "Instalar sempre precisa do seu toque de confirmação: " +
                "o Android não deixa nenhum app se instalar sozinho."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        moreBox.addView(panel("ATUALIZAÇÃO", updateBox))

        // Bluetooth (v6): estado, pareados e conectados.
        val bluetoothBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bluetoothText = valueText(14f)
        bluetoothBox.addView(bluetoothText)
        bluetoothDevicesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        bluetoothBox.addView(bluetoothDevicesBox)
        val bluetoothRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bluetoothRow.addView(quickButton("ABRIR BLUETOOTH", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (!BluetoothHelper.hasPermission(this@MainActivity)) {
                    requestBluetoothPermission()
                } else if (!BluetoothHelper.isEnabled(this@MainActivity)) {
                    BluetoothHelper.requestEnable(this@MainActivity)
                } else {
                    BluetoothHelper.openSettings(this@MainActivity)
                }
            }
        })
        bluetoothRow.addView(quickButton("ATUALIZAR LISTA", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (!BluetoothHelper.hasPermission(this@MainActivity)) {
                    requestBluetoothPermission()
                }
                BluetoothHelper.refreshConnected(this@MainActivity)
                refreshUi()
            }
        })
        bluetoothBox.addView(bluetoothRow)
        bluetoothBox.addView(valueText(12f).apply {
            text = "Toque num aparelho para conectar/desconectar na tela " +
                "do Android: o sistema não deixa outro app fazer isso direto."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        moreBox.addView(panel("BLUETOOTH", bluetoothBox))

        // Conexão com a Gi (v7, etapa 1 da super IA)
        val giBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        giBox.addView(valueText(13f).apply {
            text = "Fale \"JARVIS, pede pra Gi ...\" e o pedido fica guardado " +
                "aqui. Toque em ENVIAR PARA A GI, escolha o aplicativo dela " +
                "e confirme: é você quem envia. Quando ela responder, cole a " +
                "resposta abaixo e o JARVIS fala ela para você. Nada sai do " +
                "celular sozinho."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        giText = valueText(14f)
        giBox.addView(giText)
        val giRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        giRow.addView(quickButton("ENVIAR PARA A GI", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                shareGiRequests()
            }
        })
        giRow.addView(quickButton("VER RESPOSTA", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                sendCommand("resposta da gi")
            }
        })
        giBox.addView(giRow)
        giReplyField = EditText(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#e8f8ff"))
            setHintTextColor(Color.parseColor("#4d7d99"))
            hint = "cole aqui a resposta da Gi"
            isSingleLine = false
        }
        giBox.addView(giReplyField)
        val giReplyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        giReplyRow.addView(quickButton("GUARDAR RESPOSTA", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                saveGiReply()
            }
        })
        giReplyRow.addView(quickButton("LIMPAR RESPONDIDOS", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                GiBridge.clearAnswered(this@MainActivity)
                refreshUi()
            }
        })
        giBox.addView(giReplyRow)
        giEndpointSwitch = toggleRow(
            "Envio automático (só com endereço aprovado)",
            GiBridge.endpointEnabled(this)
        ) { value ->
            GiBridge.setEndpointEnabled(this, value)
            JarvisState.giStatus = if (value)
                "envio automático ligado (precisa do endereço abaixo)"
            else "envio automático desligado"
            refreshUi()
        }
        giBox.addView(giEndpointSwitch)
        giBox.addView(valueText(12f).apply {
            text = "Endereço da ponte (HTTPS), só se a Gi montar um e você " +
                "aprovar. Vazio = desligado, nada é enviado sozinho:"
            setTextColor(Color.parseColor("#8fc3de"))
        })
        giEndpointField = EditText(this).apply {
            setText(GiBridge.endpointUrl(this@MainActivity))
            textSize = 12f
            setTextColor(Color.parseColor("#e8f8ff"))
            setHintTextColor(Color.parseColor("#4d7d99"))
            hint = "https://... (deixe vazio por enquanto)"
            isSingleLine = false
            setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    GiBridge.setEndpointUrl(
                        this@MainActivity, text.toString()
                    )
                }
            }
        }
        giBox.addView(giEndpointField)
        moreBox.addView(panel("CONEXÃO COM A GI", giBox))

        // Funções estilo Gi (v8): tarefas, investimento, atalhos
        val tasksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tasksText = valueText(14f)
        tasksBox.addView(tasksText)
        taskField = EditText(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#e8f8ff"))
            setHintTextColor(Color.parseColor("#4d7d99"))
            hint = "nova tarefa (ex.: mandar orçamento às 18h)"
            isSingleLine = false
        }
        tasksBox.addView(taskField)
        val tasksRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tasksRow.addView(quickButton("ADICIONAR TAREFA", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val raw = taskField.text.toString().trim()
                if (raw.isNotBlank()) {
                    val (text, dueAt) = GiFunctions.extractDue(raw.lowercase())
                    GiFunctions.addTask(
                        this@MainActivity,
                        text.ifBlank { raw }, dueAt
                    )
                    taskField.setText("")
                    refreshUi()
                }
            }
        })
        tasksRow.addView(quickButton("CONCLUIR 1ª", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                GiFunctions.completeTask(this@MainActivity, "")
                refreshUi()
            }
        })
        tasksBox.addView(tasksRow)
        tasksBox.addView(valueText(12f).apply {
            text = "Por voz: \"nova tarefa ... às 18h\", \"minhas tarefas\", " +
                "\"conclui a tarefa ...\". Com hora marcada, ele avisa falando."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        moreBox.addView(panel("TAREFAS", tasksBox))

        val investBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        investText = valueText(14f)
        investBox.addView(investText)
        investBox.addView(valueText(12f).apply {
            text = "Só registro, nunca movimenta dinheiro. Por voz: " +
                "\"registra Pix de 50 reais\" (calcula os 10% pra LIG), " +
                "\"registra aporte de 10 reais\", \"meu investimento\"."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        moreBox.addView(panel("INVESTIMENTO (REGISTRO)", investBox))

        val giFnBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        giFnBox.addView(valueText(13f).apply {
            text = "Resumo do dia, prática de pontuação e atalhos que entram " +
                "na fila da Gi (orçamento Artefam, post da Artefam, resumo " +
                "do Gmail, interessados do Marketplace). Busca rápida abre " +
                "o navegador com a pergunta."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        val giFnRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        giFnRow1.addView(quickButton("RESUMO DO DIA", "resumo do dia"))
        giFnRow1.addView(quickButton("PONTUAÇÃO", "pratica de pontuacao"))
        giFnBox.addView(giFnRow1)
        val giFnRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        giFnRow2.addView(quickButton("ORÇAMENTO ARTEFAM", "orcamento artefam"))
        giFnRow2.addView(quickButton("POST ARTEFAM", "post da artefam"))
        giFnBox.addView(giFnRow2)
        val giFnRow3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        giFnRow3.addView(quickButton("RESUMO GMAIL", "resumo do gmail"))
        giFnRow3.addView(quickButton("INTERESSADOS", "interessados do marketplace"))
        giFnBox.addView(giFnRow3)
        moreBox.addView(panel("FUNÇÕES DA GI", giFnBox))

        // v18: Artefam forte — preço por m², clientes e texto pronto.
        val artefamBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        artefamBox.addView(valueText(13f).apply {
            text = "Por voz: \"orçamento Artefam painel 2,20 por 2,52 " +
                "para William\", \"preço do metro Artefam 900\", " +
                "\"clientes Artefam\". Ele calcula, guarda o cliente e " +
                "deixa o texto pronto — quem envia no WhatsApp é você."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        val priceField = EditText(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#e8f8ff"))
            setHintTextColor(Color.parseColor("#4d7d99"))
            hint = "preço por m² (ex.: 900)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            val saved = ArtefamQuotes.pricePerM2(this@MainActivity)
            if (saved > 0) setText(saved.toInt().toString())
        }
        artefamBox.addView(priceField)
        val artefamRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        artefamRow.addView(quickButton("SALVAR PREÇO DO M²", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val v = priceField.text.toString().replace(",", ".").toDoubleOrNull()
                if (v != null && v > 0) {
                    ArtefamQuotes.setPricePerM2(this@MainActivity, v)
                    Toast.makeText(this@MainActivity,
                        "Preço salvo: ${ArtefamQuotes.money(v)} o m²",
                        Toast.LENGTH_SHORT).show()
                }
            }
        })
        artefamRow.addView(quickButton("CLIENTES", "clientes artefam"))
        artefamBox.addView(artefamRow)
        val artefamRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        artefamRow2.addView(quickButton("RESUMO DA MANHÃ", "resumo da manha"))
        artefamRow2.addView(quickButton("TEXTO NO WHATSAPP", "manda o orcamento no whatsapp"))
        artefamBox.addView(artefamRow2)
        val lastQuote = ArtefamQuotes.quotes(this).lastOrNull()
        artefamBox.addView(valueText(12.5f).apply {
            text = if (lastQuote == null) "Nenhum orçamento guardado ainda."
                else "Último: ${ArtefamQuotes.summaryLine(lastQuote)}"
            setTextColor(Color.parseColor("#8fc3de"))
        })
        moreBox.addView(panel("ARTEFAM FORTE", artefamBox))

        memoryText = valueText(14f)
        moreBox.addView(panel("MEMÓRIA E ANOTAÇÕES", memoryText))

        // Prepara o Pix (v8): nunca executa, só prepara
        val pixBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pixBox.addView(valueText(13f).apply {
            text = "Ele guarda o valor, copia a chave e abre o Inter. " +
                "Quem confere e confirma é você, com biometria. " +
                "Por voz: \"prepara um Pix de 20 reais pra fulano chave ...\"."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        val pixRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pixRow.addView(quickButton("ABRIR INTER", "abrir inter"))
        pixRow.addView(quickButton("REGISTRA PIX", "meu investimento"))
        pixBox.addView(pixRow)
        moreBox.addView(panel("PREPARA O PIX", pixBox))

        // Modos
        val modesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        armorSwitch = toggleRow("Tema armadura", Prefs.armor(this)) { value ->
            Prefs.setArmor(this, value); JarvisState.armor = value; applyTheme()
        }
        ecoSwitch = toggleRow("Modo econômico (tela escura)", Prefs.eco(this)) { value ->
            Prefs.setEco(this, value); JarvisState.eco = value; applyTheme()
        }
        bootSwitch = toggleRow(
            "Religar plantão ao ligar o celular", Prefs.bootStart(this)
        ) { value -> Prefs.setBootStart(this, value) }
        beepSwitch = toggleRow(
            "Silenciar apito do microfone", Prefs.silenceBeep(this)
        ) { value ->
            Prefs.setSilenceBeep(this, value)
            if (JarvisService.running) {
                startService(
                    Intent(this, JarvisService::class.java)
                        .setAction(JarvisService.ACTION_REFRESH_SETTINGS)
                )
            }
        }
        ignoreAppsSwitch = toggleRow(
            "Ignorar quando outro app toca", Prefs.ignoreOtherApps(this)
        ) { value ->
            Prefs.setIgnoreOtherApps(this, value)
            if (JarvisService.running) {
                startService(
                    Intent(this, JarvisService::class.java)
                        .setAction(JarvisService.ACTION_REFRESH_SETTINGS)
                )
            }
        }
        modesBox.addView(armorSwitch)
        modesBox.addView(ecoSwitch)
        modesBox.addView(bootSwitch)
        modesBox.addView(beepSwitch)
        modesBox.addView(ignoreAppsSwitch)
        proactiveSwitch = toggleRow(
            "Modo proativo (decisões úteis com limites)", Prefs.proactive(this)
        ) { value ->
            Prefs.setProactive(this, value)
            if (JarvisService.running) {
                startService(
                    Intent(this, JarvisService::class.java)
                        .setAction(JarvisService.ACTION_REFRESH_SETTINGS)
                )
            }
        }
        modesBox.addView(proactiveSwitch)
        // v17: aviso instantâneo de notificação (só com autorização).
        val notifySwitch = toggleRow(
            "Avisar notificação na hora", Prefs.notifyInstant(this)
        ) { value -> Prefs.setNotifyInstant(this, value) }
        modesBox.addView(notifySwitch)
        // v18: só minha voz, resumo da manhã e bateria inteligente.
        modesBox.addView(toggleRow(
            "Só minha voz (sensibilidade calibrada)", Prefs.onlyMyVoice(this)
        ) { value -> Prefs.setOnlyMyVoice(this, value) })
        val calibRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        calibRow.addView(quickButton("CALIBRAR MINHA VOZ", "calibrar minha voz"))
        modesBox.addView(calibRow)
        modesBox.addView(valueText(12f).apply {
            text = "Não é biometria: ele calibra a sensibilidade pelo " +
                "jeito que você chama JARVIS (3 vezes) e ignora chamado " +
                "fraco/distante. Com barulho pode recusar até você — o " +
                "botão Falar sempre funciona."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        modesBox.addView(toggleRow(
            "Resumo da manhã falado", Prefs.morningEnabled(this)
        ) { value -> Prefs.setMorningEnabled(this, value) })
        val morningField = EditText(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#e8f8ff"))
            setHintTextColor(Color.parseColor("#4d7d99"))
            hint = "horário do resumo (ex.: 7:00)"
            setText("%d:%02d".format(Prefs.morningHour(this@MainActivity),
                Prefs.morningMinute(this@MainActivity)))
        }
        modesBox.addView(morningField)
        val morningRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        morningRow.addView(quickButton("SALVAR HORÁRIO", "").apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val parts = morningField.text.toString().split(":")
                val h = parts.getOrNull(0)?.trim()?.toIntOrNull()
                val m = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                if (h != null) {
                    Prefs.setMorningTime(this@MainActivity, h, m)
                    Prefs.setMorningEnabled(this@MainActivity, true)
                    Toast.makeText(this@MainActivity,
                        "Resumo da manhã às %d:%02d".format(h, m),
                        Toast.LENGTH_SHORT).show()
                }
            }
        })
        morningRow.addView(quickButton("OUVIR AGORA", "resumo da manha"))
        modesBox.addView(morningRow)
        modesBox.addView(toggleRow(
            "Bateria inteligente (escuta leve)", Prefs.smartBattery(this)
        ) { value ->
            Prefs.setSmartBattery(this, value)
            if (JarvisService.running) {
                startService(
                    Intent(this, JarvisService::class.java)
                        .setAction(JarvisService.ACTION_REFRESH_SETTINGS)
                )
            }
        })
        modesBox.addView(valueText(12f).apply {
            text = "Com a tela apagada há muito tempo, a escuta fica " +
                "leve (sessões longas, menos reinícios) sem perder o " +
                "chamado JARVIS. Acordou, volta ao normal."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        val notifyStatus = valueText(12.5f).apply {
            text = if (PhoneControl.notificationAccessGranted(this@MainActivity))
                "Acesso a notificações autorizado. Quando chegar, ele " +
                    "avisa falado na hora, curto, sem ler o conteúdo e " +
                    "sem responder sozinho. Respeita o não perturbe e " +
                    "ignora spam/silenciosas."
            else
                "Para ele avisar na hora, autorize o acesso a " +
                    "notificações do JARVIS na tela do Android. Sem " +
                    "isso ele não vê notificação nenhuma."
            setTextColor(Color.parseColor("#8fc3de"))
        }
        modesBox.addView(notifyStatus)
        if (!PhoneControl.notificationAccessGranted(this)) {
            val authRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            authRow.addView(quickButton("AUTORIZAR NOTIFICAÇÕES", "").apply {
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    pressFx(it)
                    PhoneControl.openNotificationAccess(this@MainActivity)
                }
            })
            modesBox.addView(authRow)
        }
        modesBox.addView(valueText(12f).apply {
            text = "Proativo: a partir das tarefas/compromissos que você " +
                "anotou no app, ele agenda lembrete 30 min antes sozinho, " +
                "sugere alarme (pergunta antes), avisa bateria baixa, " +
                "tarefa vencendo e pedido pra Gi parado. Nunca gasta, " +
                "nunca manda mensagem a terceiros, nunca mexe em conta. " +
                "Agenda do celular só se você autorizar (não lida agora)."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        modesBox.addView(valueText(12f).apply {
            text = "Com isso ligado, se o YouTube ou outro app estiver " +
                "tocando, o JARVIS pausa a escuta para não ouvir o vídeo " +
                "e volta sozinho quando o som parar."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        modesBox.addView(valueText(12f).apply {
            text = "Silenciar apito muta os sons de sistema/notificação " +
                "durante o plantão (alarme e a voz do JARVIS continuam). " +
                "Tudo volta ao normal ao desligar o plantão."
            setTextColor(Color.parseColor("#8fc3de"))
        })
        moreBox.addView(panel("MODOS", modesBox))

        logText = valueText(12.5f).apply {
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#8fc3de"))
        }
        moreBox.addView(panel("REGISTRO", logText))

        moreBox.addView(Button(this).apply {
            text = "Liberar bateria sem restrição"
            textSize = 14f
            setTextColor(accentSoft())
            setBackgroundColor(Color.TRANSPARENT)
            stateListAnimator = null
            setOnClickListener { openBatterySettings() }
        })

        // v27 ordem do Lucas: frente SÓ o reator ARC, grande, sem
        // nada em volta — sem botões, selos, linhas ou textos. Tudo
        // por voz; toque no reator fala, toque longo conecta o
        // servidor (gestos escondidos, nada visível além do reator).
        // v28: o fundo bonito VOLTA (na v27 ele ficou escondido e a
        // tela virou preto chapado — o Lucas reclamou, com razão).
        // Frente continua só o reator: fundo é luz, não é texto/botão.
        hudBackground = HudBackgroundView(this).apply {
            armor = Prefs.armor(this@MainActivity)
            eco = Prefs.eco(this@MainActivity)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        (core.parent as? android.view.ViewGroup)?.removeView(core)
        val metrics = resources.displayMetrics
        val coreSize = (minOf(metrics.widthPixels, metrics.heightPixels) * 0.94f).toInt()
        core.layoutParams = FrameLayout.LayoutParams(coreSize, coreSize)
            .apply { gravity = Gravity.CENTER }
        val frame = FrameLayout(this).apply {
            addView(hudBackground)
            addView(core)
        }
        setContentView(frame)
        core.alpha = 0f
        core.animate().alpha(1f).setDuration(650)
            .setInterpolator(DecelerateInterpolator()).start()

        requestPermissionsIfNeeded()
        if (intent?.getBooleanExtra(EXTRA_SHARE_GI, false) == true) {
            main.postDelayed({ shareGiRequests() }, 400)
        }
        handleRequestExtra(intent)
        // v19: sem seletor de voz; a voz atual fica fixa e quieta.
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_SHARE_GI, false) == true) {
            main.postDelayed({ shareGiRequests() }, 300)
        }
        handleRequestExtra(intent)
        // v19: sem seletor de voz; a voz atual fica fixa e quieta.
    }

    /** Autorizações do Android só como tela do sistema, quando ele
     *  liga a função por voz — nenhum botão permanente no painel. */
    private fun handleRequestExtra(intent: Intent?) {
        when (intent?.getStringExtra(EXTRA_REQUEST)) {
            "vivo" -> main.postDelayed({ requestCallScreeningRole() }, 350)
            "battery" -> main.postDelayed({ requestBatteryExemption() }, 350)
            "notify" -> main.postDelayed(
                { PhoneControl.openNotificationAccess(this) }, 350
            )
            // v31: contatos + telefone pra ligação por voz
            "call" -> main.postDelayed({ requestPhonePermissions() }, 350)
            // v31: acessibilidade opcional (agir dentro dos apps)
            "accessibility" -> main.postDelayed({
                try {
                    startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    )
                } catch (_: Exception) { }
            }, 350)
            // v28: autorização única pra autoevolução instalar sozinho
            "install" -> main.postDelayed({
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Exception) { }
            }, 350)
        }
    }

    override fun onResume() {
        super.onResume()
        BluetoothHelper.refreshConnected(this)
        // v13: se o Android matou o plantão (ele estava ligado e o
        // Lucas não desligou), abrir o app religa sozinho. Se a
        // permissão voltou com o plantão vivo, retoma a escuta.
        if (hasMicPermission()) {
            // v14: abrir o app liga o plantão sozinho, sem apertar
            // nada e sem falar. Já ligado mas surdo: religa a escuta.
            try {
                startForegroundService(
                    Intent(this, JarvisService::class.java)
                        .setAction(JarvisService.ACTION_AUTO_START)
                )
            } catch (_: Exception) { }
            if (JarvisService.running && !JarvisState.micPermissionOk) {
                try {
                    startForegroundService(
                        Intent(this, JarvisService::class.java)
                            .setAction(JarvisService.ACTION_REFRESH_SETTINGS)
                    )
                } catch (_: Exception) { }
            }
        }
        main.removeCallbacks(pollRunnable)
        main.post(pollRunnable)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // v13: concedeu o microfone -> volta a ouvir na hora, sem o
        // Lucas precisar desligar e ligar o plantão.
        if (hasMicPermission()) {
            JarvisState.micPermissionOk = true
            JarvisState.lastError = ""
            try {
                startForegroundService(
                    Intent(this, JarvisService::class.java)
                        .setAction(JarvisService.ACTION_LISTEN_ONCE)
                )
            } catch (_: Exception) { }
        }
        refreshUi()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(pollRunnable)
    }

    private fun refreshToggleBackground() {
        val base = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(accentDeep(), accent(), accentSoft())
        ).apply { cornerRadius = dp(999).toFloat() }
        toggleButton.background =
            RippleDrawable(ColorStateList.valueOf(Color.WHITE), base, null)
    }

    private fun accentDeep(): Int =
        if (Prefs.armor(this)) Color.parseColor("#ff7a2f")
        else Color.parseColor("#0b7fc4")

    private fun applyTheme() {
        hudBackground.armor = Prefs.armor(this)
        hudBackground.eco = Prefs.eco(this)
        hudBackground.invalidate()
        panels.forEach { it.background = panelBackground() }
        labels.forEach { it.setTextColor(accent()) }
        quickButtons.forEach {
            it.background = buttonBackground()
            it.setTextColor(accentSoft())
        }
        modeText.setTextColor(accent())
        refreshToggleBackground()
        refreshUi()
    }

    private fun refreshUi() {
        // v27: frente só o reator — atualiza só o estado dele
        // (ouvindo/pensando/falando pelo brilho e animação), sem
        // recalcular lista nenhuma. Leve e fluido.
        core.mode = if (JarvisService.running) JarvisState.mode else "DESLIGADO"
        // v32: consumo pedido por voz aparece na linha de estado
        // por 90s; depois volta ao estado da escuta.
        val usageFresh = JarvisState.usageLine.isNotBlank() &&
            System.currentTimeMillis() - JarvisState.usageAt < 90_000
        modeText.text = when {
            usageFresh -> JarvisState.usageLine
            JarvisService.running && !JarvisState.micPermissionOk ->
                "PERMITA O MICROFONE, SENHOR"
            JarvisService.running -> "DIGA JARVIS"
            else -> "DESLIGADO"
        }
        core.armor = Prefs.armor(this)
        core.eco = Prefs.eco(this)
        if (::hudBackground.isInitialized &&
            (hudBackground.armor != core.armor || hudBackground.eco != core.eco)
        ) {
            hudBackground.armor = core.armor
            hudBackground.eco = core.eco
            hudBackground.invalidate()
        }
    }

    private fun hasCallScreeningRole(): Boolean = try {
        val rm = getSystemService(android.app.role.RoleManager::class.java)
        rm?.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING) == true
    } catch (_: Exception) {
        false
    }

    private fun requestCallScreeningRole() {
        try {
            val rm = getSystemService(android.app.role.RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(
                    android.app.role.RoleManager.ROLE_CALL_SCREENING
                )
            ) {
                startActivityForResult(
                    rm.createRequestRoleIntent(
                        android.app.role.RoleManager.ROLE_CALL_SCREENING
                    ), 27
                )
            } else {
                Toast.makeText(
                    this,
                    "Este aparelho não oferece triagem de chamadas.",
                    Toast.LENGTH_LONG
                ).show()
            }
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Não consegui abrir a autorização de triagem.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean = try {
        val pm = getSystemService(Context.POWER_SERVICE)
            as android.os.PowerManager
        pm.isIgnoringBatteryOptimizations(packageName)
    } catch (_: Exception) {
        true
    }

    private fun requestBatteryExemption() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Exception) {
            try {
                startActivity(
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                )
            } catch (_: Exception) { }
        }
    }

    private fun restoreMutedStreamsIfIdle() {
        if (JarvisService.running) return
        val muted = Prefs.mutedStreams(this)
        if (muted.isEmpty()) return
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            muted.forEach { am.adjustStreamVolume(it, AudioManager.ADJUST_UNMUTE, 0) }
        } catch (_: Exception) {}
        Prefs.setMutedStreams(this, emptySet())
    }

    private fun setListenMode(mode: String) {
        Prefs.setListenMode(this, mode)
        if (JarvisService.running) {
            startService(
                Intent(this, JarvisService::class.java)
                    .setAction(JarvisService.ACTION_REFRESH_SETTINGS)
            )
        }
        refreshUi()
    }

    /** Toque no núcleo: abre o microfone por uma janela de conversa. */
    private fun talkNow() {
        if (!hasMicPermission()) {
            requestPermissionsIfNeeded()
            modeText.text = "PERMITA O MICROFONE, SENHOR"
            return
        }
        startForegroundService(
            Intent(this, JarvisService::class.java)
                .setAction(JarvisService.ACTION_LISTEN_ONCE)
        )
    }

    private fun checkUpdateFromPanel() {
        Prefs.setUpdateManifestUrl(
            this, updateUrlField.text.toString().trim()
                .ifBlank { Updater.DEFAULT_MANIFEST_URL }
        )
        JarvisState.updateStatus = "verificando…"
        refreshUi()
        Updater.check(this) { runOnUiThread { refreshUi() } }
    }

    private fun downloadUpdateFromPanel() {
        val pasted = apkUrlField.text.toString().trim()
        JarvisState.updateStatus = "baixando atualização…"
        refreshUi()
        Updater.downloadAndInstall(this, pasted) { _, _ ->
            runOnUiThread { refreshUi() }
        }
    }

    /** Abre o compartilhar do Android com os pedidos pendentes para a Gi. */
    private fun shareGiRequests() {
        GiBridge.setEndpointUrl(this, giEndpointField.text.toString())
        val pend = GiBridge.pending(this)
        if (pend.isEmpty()) {
            JarvisState.giStatus = "nenhum pedido pendente para a Gi"
            refreshUi()
            return
        }
        if (GiBridge.endpointEnabled(this) &&
            GiBridge.endpointUrl(this).startsWith("https://")
        ) {
            JarvisState.giStatus = "enviando à Gi…"
            refreshUi()
            GiBridge.sendPendingToEndpoint(this) { sent, error ->
                runOnUiThread {
                    JarvisState.giStatus = when {
                        error != null -> "envio automático falhou: $error"
                        sent > 0 -> "$sent pedido(s) enviado(s) à Gi"
                        else -> "nada pendente para a Gi"
                    }
                    refreshUi()
                }
            }
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, GiBridge.shareText(pend))
        }
        // Marca como enviado ao abrir o compartilhar: o Lucas escolhe o
        // aplicativo da Gi e confirma lá. Se desistir, o pedido continua
        // na fila como aguardando e dá para pedir de novo.
        GiBridge.markSent(this, pend.map { it.id })
        JarvisState.giStatus = "pedido(s) a caminho da Gi"
        startActivity(Intent.createChooser(send, "Enviar para a Gi"))
        refreshUi()
    }

    private fun saveGiReply() {
        val reply = giReplyField.text.toString().trim()
        if (reply.isBlank()) {
            JarvisState.giStatus = "cole a resposta da Gi primeiro"
            refreshUi()
            return
        }
        val target = GiBridge.setReply(this, reply)
        giReplyField.setText("")
        JarvisState.giStatus = if (target != null)
            "resposta da Gi guardada" else "nenhum pedido para responder"
        refreshUi()
        if (target != null) sendCommand("resposta da gi")
    }

    /** v12: roda o diagnóstico de segurança e monta a lista no painel. */
    private fun runSecurityScan() {
        securityText.text = "Verificando, senhor..."
        securityFindingsBox.removeAllViews()
        thread(name = "jarvis-seguranca-painel") {
            val report = try {
                SecurityCheck.scan(this)
            } catch (_: Exception) {
                null
            }
            main.post {
                if (report == null) {
                    securityText.text = "Não consegui verificar agora."
                    return@post
                }
                val header = if (report.findings.isEmpty()) {
                    "Nenhum sinal suspeito encontrado."
                } else {
                    "${report.findings.size} ponto(s) de atenção:"
                }
                securityText.text = header + "\n" +
                    report.summaryLines.joinToString("\n") +
                    "\nCache do JARVIS: ${report.cacheMb} MB"
                report.findings.forEach { finding ->
                    securityFindingsBox.addView(valueText(14f).apply {
                        text = "• ${finding.title}\n${finding.detail}"
                        setPadding(0, dp(10), 0, 0)
                    })
                    val pkg = finding.packageName
                    if (pkg != null) {
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                        }
                        row.addView(quickButton("CONFIGURAÇÕES", "").apply {
                            setOnClickListener {
                                it.performHapticFeedback(
                                    HapticFeedbackConstants.VIRTUAL_KEY
                                )
                                SecurityCheck.openAppSettings(
                                    this@MainActivity, pkg
                                )
                            }
                        })
                        row.addView(quickButton("DESINSTALAR", "").apply {
                            setOnClickListener {
                                it.performHapticFeedback(
                                    HapticFeedbackConstants.VIRTUAL_KEY
                                )
                                SecurityCheck.openUninstall(
                                    this@MainActivity, pkg
                                )
                            }
                        })
                        securityFindingsBox.addView(row)
                    }
                }
                if (report.downloads.isNotEmpty()) {
                    securityFindingsBox.addView(valueText(14f).apply {
                        text = "Arquivos grandes ou antigos nos Downloads " +
                            "(você decide, nada é apagado sozinho):\n" +
                            report.downloads.joinToString("\n") {
                                "• ${it.name} — ${it.sizeMb} MB, ${it.dateText}"
                            }
                        setPadding(0, dp(12), 0, 0)
                    })
                }
            }
        }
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

    /** Contatos + localização, só quando o Lucas toca para permitir. */
    private fun requestPhonePermissions() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) needed.add(Manifest.permission.READ_CONTACTS)
        // v31: ligar por voz (só após autorização falada na hora)
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) !=
            PackageManager.PERMISSION_GRANTED
        ) needed.add(Manifest.permission.CALL_PHONE)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), 3)
        }
    }

    private fun requestBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 2)
        }
    }

    private fun requestPermissionsIfNeeded() {
        val needed = mutableListOf<String>()
        // v14: microfone pedido automaticamente uma vez só, de forma
        // clara; depois disso o botão PERMITIR MICROFONE resolve.
        if (!hasMicPermission() && !Prefs.micAsked(this)) {
            Prefs.setMicAsked(this)
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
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

    /** v21: conectar o servidor do agente (super IA). */
    private fun serverDialog() {
        val urlField = EditText(this).apply {
            hint = "Endereço do servidor (https://...)"
            setText(Prefs.serverUrl(this@MainActivity))
        }
        val tokenField = EditText(this).apply {
            hint = "Token (segredo só seu)"
            setText(Prefs.serverToken(this@MainActivity))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(urlField); addView(tokenField)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Servidor do agente")
            .setMessage("Cérebro fora do celular. Sem servidor, o JARVIS usa a nuvem direto.")
            .setView(box)
            .setPositiveButton("Salvar") { _, _ ->
                Prefs.setServer(this, urlField.text.toString(),
                    tokenField.text.toString())
                Toast.makeText(this, "Servidor salvo, senhor.",
                    Toast.LENGTH_SHORT).show()
                // v33: conectou (celular novo?) = sincroniza na
                // hora: baixa voz/apelidos/calibração/aprendizados.
                Thread {
                    try { Sync.syncNow(this@MainActivity) }
                    catch (_: Exception) { }
                }.apply { isDaemon = true; start() }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
