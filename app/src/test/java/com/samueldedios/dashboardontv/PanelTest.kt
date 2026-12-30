// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelTest {
    private var saved = ""
    private val store = Store(Config()) { saved = it.toJson { p -> p.reversed() } }
    private val api = ConfigApi(store, Monitor(store, Probe::run), Probe::run)
    private val http = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { server ->
        thread(isDaemon = true) { while (true) { val c = try { server.accept() } catch (e: Exception) { break }; runCatching { c.use(::answer) } } }
    }

    /** Imita las respuestas de los equipos. */
    private fun answer(client: java.net.Socket) {
        val lines = generateSequence(client.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return
        fun header(name: String) = lines.find { it.startsWith("$name: ", true) }?.substringAfter(": ")
        val (code, body, extra) = when (lines[0].split(" ")[1].substringBefore("?")) {
            "/rest/system/resource" -> if (header("Authorization") != "Basic YTpow7Fv") Triple(401, "{}", "") else
                Triple(200, """{"cpu-load":"8","free-memory":"900","total-memory":"1000","uptime":"1w2d3h4m5s"}""", "")
            "/rest/ip/dhcp-server/lease" -> Triple(200, """[{"address":"1"},{"address":"2"}]""", "")
            "/control/stats" -> Triple(200, """{"num_dns_queries":1234567,"num_blocked_filtering":89,"avg_processing_time":0.028344}""", "")
            "/api/v2/auth/login" -> Triple(200, "Ok.", "Set-Cookie: SID=abc; HttpOnly\r\n")
            "/api/v2/torrents/info" -> if (header("Cookie") != "SID=abc") Triple(403, "", "") else Triple(200, """[{"dlspeed":2500000,"upspeed":40000}]""", "")
            "/mudado/rest/system/resource" -> Triple(302, "", "Location: /rest/system/resource\r\n")
            else -> Triple(200, "<html>", "")
        }
        client.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${body.length}\r\n${extra}Connection: close\r\n\r\n$body".toByteArray())
        client.shutdownOutput()
        client.getInputStream().readBytes()
    }

    private val base = "http://127.0.0.1:${http.localPort}"

    @After fun stop() = http.close()

    private fun device(type: String, address: String, user: String = "", pass: String = "") = DeviceConfig("1", "n", type, address, user, pass)
    private fun values(r: Reading) = r.metrics.associate { it.label to it.value }

    @Test fun leeMikrotik() {
        val r = Probe.run(device("mikrotik", base, "a", "hño"))
        assertEquals(mapOf("uptime" to "1w 2d", "cpu" to "8 %", "memory" to "10 %", "leases" to "2"), values(r))
        assertEquals("bad_login", Probe.run(device("mikrotik", base, "a", "otra")).error)
        assertEquals("no sigue redirecciones con la contraseña", "bad_answer", Probe.run(device("mikrotik", "$base/mudado", "a", "hño")).error)
    }

    @Test fun leeAdguardYQbittorrent() {
        assertEquals("28 ms", values(Probe.run(device("adguard", base)))["latency"])
        assertEquals(mapOf("torrents" to "1", "download" to "2 MB/s", "upload" to "40 kB/s"), values(Probe.run(device("qbittorrent", base, "u", "p"))))
        assertEquals("bad_login", Probe.run(device("qbittorrent", base)).error)
        assertEquals("bad_answer", Probe.run(device("adguard", "$base/otra")).error)
    }

    @Test fun pruebaPuertosYEquiposApagados() {
        assertEquals(State.OK, Probe.run(device("port", "127.0.0.1:${http.localPort}")).state)
        assertEquals(State.DOWN, Probe.run(device("port", "127.0.0.1:1")).state)
        assertEquals(State.DOWN, Probe.run(device("adguard", "http://127.0.0.1:1")).state)
    }

    @Test fun guardaEquiposSinMostrarContrasenas() {
        api.handle("POST device", mapOf("type" to "mikrotik", "name" to "R", "address" to "10.0.0.1/", "user" to "a", "pass" to "secreta"))
        val d = store.config.devices.single()
        assertEquals("https://10.0.0.1", d.address)
        assertFalse("apaga los datos de ejemplo", store.config.settings.demo)
        assertFalse(api.handle("GET config", emptyMap())!!.contains("secreta"))
        assertFalse(saved.contains("secreta"))
        assertEquals(store.config, Config.parse(saved) { it.reversed() })
        val same = mapOf("id" to d.id, "type" to "mikrotik", "name" to "R2", "address" to "https://10.0.0.1", "user" to "a", "pass" to "")
        api.handle("POST device", same)
        assertEquals("secreta", store.config.devices.single().pass)
        api.handle("POST device", same + ("address" to "https://10.0.0.9"))
        assertEquals("no envía la contraseña a otra dirección", "", store.config.devices.single().pass)
    }

    @Test fun rechazaDireccionesInvalidas() {
        for ((type, address) in listOf("ping" to "-f", "ping" to "a b", "port" to "a", "port" to "a:99999", "mikrotik" to "ftp://a", "adguard" to "http://u:p@a", "adguard" to ""))
            assertThrows("$type $address", Fail::class.java) { Config.address(type, address) }
        assertEquals("nas.lan:80", Config.address("port", " nas.lan:80 "))
    }

    @Test fun ordenaFijaYCambiaApariencia() {
        for (n in listOf("A", "B")) api.handle("POST device", mapOf("type" to "ping", "name" to n, "address" to "1.1.1.1"))
        api.handle("POST device/move", mapOf("id" to store.config.devices[1].id, "up" to "true"))
        assertEquals(listOf("B", "A"), store.config.devices.map { it.name })
        api.handle("POST settings", mapOf("font" to "serif", "size" to "enorme", "hidden" to "apps,x"))
        assertEquals("serif", store.config.settings.font)
        assertEquals("medium", store.config.settings.size)
        assertEquals(setOf("apps"), store.config.settings.hidden)
        api.handle("POST pin", mapOf("id" to "app:x", "on" to "true"))
        assertEquals(listOf("app:x"), store.config.settings.pinned)
    }

    @Test fun elMonitorActualizaYSeDetiene() {
        var count = 0
        val monitor = Monitor(store) { count++; Reading(State.OK) }
        api.handle("POST device", mapOf("type" to "ping", "name" to "A", "address" to "1.1.1.1"))
        val id = store.config.devices.single().id
        monitor.start(); Thread.sleep(300)
        assertEquals(State.OK, monitor.reading(id).state)
        assertEquals(1, count)
        monitor.refresh(id); Thread.sleep(700)
        assertTrue(count == 2)
        monitor.stop(); monitor.refresh(id); Thread.sleep(700)
        assertEquals(2, count)
    }
}
