// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface

/** Encendido: el de esta TV y el de las demás por la red. */
class Power(private val context: Context) {
    private val manager = context.getSystemService(PowerManager::class.java)
    private val cpu = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dashboardontv:web").apply { setReferenceCounted(false) }
    @Suppress("DEPRECATION")
    private val wifi = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
        ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "dashboardontv:web")?.apply { setReferenceCounted(false) }

    /** La pantalla está encendida. */
    val on get() = manager.isInteractive

    /** En reposo, la web solo puede responder si el procesador y la red no se duermen. */
    @SuppressLint("WakelockTimeout") // dura mientras el usuario deje activa la opción
    fun keepAwake(yes: Boolean) {
        runCatching { if (yes) cpu.acquire() else cpu.release() }
        runCatching { if (yes) wifi?.acquire() else wifi?.release() }
    }

    /** Enciende la pantalla de esta TV sin el servicio de Google. */
    @Suppress("DEPRECATION")
    fun wake() = manager.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "dashboardontv:encender").acquire(3000)

    companion object {
        fun mac(raw: String): String {
            val digits = raw.filter { it.isLetterOrDigit() }.uppercase()
            if (digits.isEmpty()) return ""
            if (!digits.matches(Regex("[0-9A-F]{12}"))) throw Fail("bad_mac")
            return digits.chunked(2).joinToString(":")
        }

        /** El paquete de Wake on LAN: seis bytes 255 y la dirección física dieciséis veces. */
        fun packet(mac: String): ByteArray {
            val address = mac.split(":").map { it.toInt(16).toByte() }.toByteArray()
            return ByteArray(6) { -1 } + (1..16).map { address }.reduce { a, b -> a + b }
        }

        /** Despierta otra TV de la misma red. No hay respuesta: solo se sabe si encendió al mirarla. */
        fun wakeOther(mac: String) {
            val data = packet(mac)
            val nets = runCatching {
                NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }
            }.getOrDefault(emptyList())
            DatagramSocket().use { socket ->
                socket.broadcast = true
                val sent = (nets + InetAddress.getByName("255.255.255.255")).distinct().count { runCatching { socket.send(DatagramPacket(data, data.size, it, 9)) }.isSuccess }
                if (sent == 0) throw Fail("unknown")
            }
        }
    }
}
