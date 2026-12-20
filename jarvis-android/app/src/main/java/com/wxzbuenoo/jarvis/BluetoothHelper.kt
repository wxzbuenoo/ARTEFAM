package com.wxzbuenoo.jarvis

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

/**
 * Bluetooth básico (v6): estado, aparelhos pareados e quais estão
 * conectados no perfil de áudio (fone/caixinha).
 *
 * Limite honesto do Android: não existe API pública para um app comum
 * conectar/desconectar um fone A2DP direto — isso é do sistema. Então o
 * toque num aparelho (ou o comando de voz) abre a tela Bluetooth do
 * Android já no lugar certo, e o Lucas confirma lá. Ligar o Bluetooth
 * também passa pela confirmação do sistema.
 */
object BluetoothHelper {

    data class DeviceInfo(val name: String, val address: String, val connected: Boolean)

    @Volatile var connectedAddresses: Set<String> = emptySet()
        private set
    @Volatile var profileReady = false
        private set

    private var proxyRequested = false

    fun hasPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    fun adapter(ctx: Context): BluetoothAdapter? = try {
        (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    } catch (_: Exception) { null }

    fun isEnabled(ctx: Context): Boolean = adapter(ctx)?.isEnabled == true

    /** Pede o proxy do perfil de áudio para saber quem está conectado. */
    fun refreshConnected(ctx: Context) {
        val adapter = adapter(ctx) ?: return
        if (!hasPermission(ctx) || proxyRequested) return
        proxyRequested = true
        try {
            adapter.getProfileProxy(
                ctx.applicationContext,
                object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                        try {
                            connectedAddresses =
                                proxy?.connectedDevices?.map { it.address }?.toSet()
                                    ?: emptySet()
                            profileReady = true
                        } catch (_: SecurityException) {
                            connectedAddresses = emptySet()
                        }
                        try { adapter.closeProfileProxy(profile, proxy) } catch (_: Exception) {}
                        proxyRequested = false
                    }
                    override fun onServiceDisconnected(profile: Int) {
                        proxyRequested = false
                    }
                },
                BluetoothProfile.A2DP
            )
        } catch (_: Exception) {
            proxyRequested = false
        }
    }

    fun pairedDevices(ctx: Context): List<DeviceInfo> {
        if (!hasPermission(ctx)) return emptyList()
        val adapter = adapter(ctx) ?: return emptyList()
        return try {
            adapter.bondedDevices.orEmpty().map { device: BluetoothDevice ->
                DeviceInfo(
                    name = try { device.name ?: "Aparelho sem nome" }
                    catch (_: SecurityException) { "Aparelho sem nome" },
                    address = device.address,
                    connected = device.address in connectedAddresses
                )
            }.sortedWith(compareByDescending<DeviceInfo> { it.connected }
                .thenBy { it.name.lowercase() })
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    fun statusText(ctx: Context): String {
        val adapter = adapter(ctx) ?: return "sem Bluetooth neste aparelho"
        if (!adapter.isEnabled) return "desligado"
        if (!hasPermission(ctx)) return "ligado (falta permissão para ver aparelhos)"
        val paired = pairedDevices(ctx)
        val connected = paired.filter { it.connected }
        return buildString {
            append("ligado · ${paired.size} pareado(s)")
            if (connected.isNotEmpty()) {
                append(" · conectado: " + connected.joinToString(", ") { it.name })
            }
        }
    }

    /** Abre a tela Bluetooth do sistema (conectar/desconectar é lá). */
    fun openSettings(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) { /* sem tela disponível */ }
    }

    /** Pede ao sistema para ligar o Bluetooth (Lucas confirma). */
    fun requestEnable(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            openSettings(ctx)
        }
    }
}
