package com.wxzbuenoo.jarvis

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler

/**
 * v33 FONE COMO MICROFONE — pedido do Lucas: conectar um fone e o
 * fone virar o microfone do JARVIS.
 *
 * Como funciona de verdade no Android:
 *  - Fone com fio/USB: o sistema já entrega o mic dele como entrada
 *    padrão; a gente detecta, confirma a rota de comunicação e
 *    mostra/fala qual mic está em uso.
 *  - Fone Bluetooth: o microfone só abre pela rota de chamada
 *    (SCO/BLE). Sem abrir o SCO, o reconhecedor continua ouvindo o
 *    mic do celular e o fone é só saída. Aqui o plantão abre o SCO
 *    e mantém enquanto o fone estiver conectado, pra acordar e
 *    conversar pelo fone. Preço honesto: com o SCO aberto, música
 *    no fone cai pra qualidade de ligação — comando "usar
 *    microfone do celular" desliga isso e devolve o fone pra
 *    música; "usar microfone do fone" religa.
 *  - Desconectou: rota volta pro mic do celular sozinha e a escuta
 *    reinicia na hora (nada de ficar surdo esperando o watchdog).
 *  - Eco: modo de comunicação liga o cancelamento de eco do
 *    sistema e a voz do JARVIS sai no fone; somado à sentinela
 *    estrita (eco da própria voz ignorado), ele não se acorda
 *    sozinho falando.
 */
object HeadsetMic {

    @Volatile var activeLabel: String = "microfone do celular"
        private set
    @Volatile var headsetConnected: Boolean = false
        private set
    @Volatile private var scoOn = false
    @Volatile private var scoConnected = false
    private var callback: AudioDeviceCallback? = null
    private var scoReceiver: BroadcastReceiver? = null

    private fun am(ctx: Context): AudioManager =
        ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private fun isHeadsetType(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET -> true
        else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            type == AudioDeviceInfo.TYPE_BLE_HEADSET
    }

    private fun isBluetoothType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    /** Fone com microfone conectado agora (Bluetooth primeiro). */
    fun connectedHeadset(ctx: Context): AudioDeviceInfo? = try {
        val inputs = am(ctx).getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { isHeadsetType(it.type) }
        inputs.firstOrNull { isBluetoothType(it.type) }
            ?: inputs.firstOrNull()
    } catch (_: Exception) {
        null
    }

    private fun labelFor(device: AudioDeviceInfo?): String {
        if (device == null) return "microfone do celular"
        val name = try {
            device.productName?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        val kind = when {
            isBluetoothType(device.type) -> "fone Bluetooth"
            device.type == AudioDeviceInfo.TYPE_USB_HEADSET -> "fone USB"
            else -> "fone com fio"
        }
        return if (name.isNotBlank() && !name.equals("headset", true))
            "microfone do $kind $name"
        else "microfone do $kind"
    }

    /**
     * Ajusta a rota pro fone (ou de volta pro celular). Chamado ao
     * ligar o plantão, a cada início de escuta e quando um aparelho
     * de áudio entra/sai. Devolve true se a rota mudou (quem chama
     * reinicia a sessão de escuta pra valer na hora).
     */
    fun refreshRoute(ctx: Context): Boolean {
        val device = connectedHeadset(ctx)
        headsetConnected = device != null
        val wantHeadset = device != null && Prefs.headsetMic(ctx)
        val newLabel = if (wantHeadset) labelFor(device)
            else "microfone do celular"
        val changed = newLabel != activeLabel
        activeLabel = newLabel
        JarvisState.micDevice = newLabel
        try {
            val audio = am(ctx)
            if (wantHeadset && device != null) {
                // Rota de comunicação = mic do fone + eco cancelado
                // pelo sistema + voz dele saindo no fone.
                audio.mode = AudioManager.MODE_IN_COMMUNICATION
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val comm = audio.availableCommunicationDevices
                        .firstOrNull { it.id == device.id }
                        ?: audio.availableCommunicationDevices
                            .firstOrNull { isHeadsetType(it.type) }
                    if (comm != null) audio.setCommunicationDevice(comm)
                }
                if (isBluetoothType(device.type) && !scoOn) {
                    @Suppress("DEPRECATION")
                    audio.startBluetoothSco()
                    @Suppress("DEPRECATION")
                    audio.isBluetoothScoOn = true
                    scoOn = true
                    JarvisState.addLog(
                        "Fone Bluetooth: abrindo microfone do fone (SCO)")
                }
            } else {
                releaseRoute(ctx)
            }
        } catch (e: Exception) {
            JarvisState.addLog("Rota do fone falhou: ${e.message}")
        }
        if (changed) {
            JarvisState.addLog("Microfone em uso: $newLabel")
        }
        return changed
    }

    /** Devolve a rota pro celular (desconectou ou ele mandou). */
    fun releaseRoute(ctx: Context) {
        try {
            val audio = am(ctx)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audio.clearCommunicationDevice()
            }
            if (scoOn) {
                @Suppress("DEPRECATION")
                audio.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                audio.stopBluetoothSco()
                scoOn = false
                scoConnected = false
            }
            if (audio.mode == AudioManager.MODE_IN_COMMUNICATION) {
                audio.mode = AudioManager.MODE_NORMAL
            }
        } catch (_: Exception) { }
        if (!headsetConnected || !Prefs.headsetMic(ctx)) {
            activeLabel = "microfone do celular"
            JarvisState.micDevice = activeLabel
        }
    }

    /**
     * Escuta entrada/saída de fone e o estado do SCO. onChange roda
     * na thread principal quando a rota muda — o serviço reinicia a
     * sessão de escuta pra o mic novo valer sem esperar.
     */
    fun register(ctx: Context, handler: Handler, onChange: () -> Unit) {
        unregister(ctx)
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(
                addedDevices: Array<out AudioDeviceInfo>
            ) {
                if (addedDevices.any { isHeadsetType(it.type) } &&
                    refreshRoute(ctx)
                ) onChange()
            }

            override fun onAudioDevicesRemoved(
                removedDevices: Array<out AudioDeviceInfo>
            ) {
                if (removedDevices.any { isHeadsetType(it.type) }) {
                    headsetConnected = connectedHeadset(ctx) != null
                    if (!headsetConnected) releaseRoute(ctx)
                    if (refreshRoute(ctx)) onChange()
                }
            }
        }
        callback = cb
        try {
            am(ctx).registerAudioDeviceCallback(cb, handler)
        } catch (_: Exception) { }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val state = intent?.getIntExtra(
                    AudioManager.EXTRA_SCO_AUDIO_STATE, -1) ?: -1
                val was = scoConnected
                scoConnected =
                    state == AudioManager.SCO_AUDIO_STATE_CONNECTED
                if (scoConnected && !was) {
                    JarvisState.addLog(
                        "Microfone do fone Bluetooth aberto e ouvindo")
                    onChange()
                }
            }
        }
        scoReceiver = receiver
        try {
            ctx.registerReceiver(
                receiver,
                IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        } catch (_: Exception) { }
    }

    fun unregister(ctx: Context) {
        callback?.let {
            try { am(ctx).unregisterAudioDeviceCallback(it) }
            catch (_: Exception) { }
        }
        callback = null
        scoReceiver?.let {
            try { ctx.unregisterReceiver(it) } catch (_: Exception) { }
        }
        scoReceiver = null
    }

    /** Fala curta e honesta de qual microfone tá em uso. */
    fun statusSpeech(ctx: Context): String {
        val device = connectedHeadset(ctx)
        return when {
            device == null ->
                "Estou usando o microfone do celular, senhor. " +
                    "Nenhum fone com microfone conectado."
            !Prefs.headsetMic(ctx) ->
                "Tem fone conectado, senhor, mas você mandou usar " +
                    "o microfone do celular. Diga usar microfone " +
                    "do fone pra trocar."
            isBluetoothType(device.type) && !scoConnected ->
                "Estou abrindo o microfone do fone Bluetooth, " +
                    "senhor. Se não abrir, confira se o fone " +
                    "permite chamadas."
            else -> "Estou usando o $activeLabel, senhor. " +
                "Pode chamar pelo fone."
        }
    }
}
