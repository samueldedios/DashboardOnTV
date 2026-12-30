// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelTest {
    private var saved = ""
    private val client = HomepageClient()
    private val store = Store(Config()) { saved = it.toJson { p -> p.reversed() } }
    private val api = ConfigApi(store, Monitor(store, client, Probe::run), client, Probe::run)
    /** Imita las respuestas de los equipos. */
    private val http = FakeHttp { r ->
        when (r.path.substringBefore("?")) {
            "/rest/system/resource" -> if (r.header("Authorization") != "Basic YTpow7Fv") Triple(401, "{}", "") else
                Triple(200, """{"cpu-load":"8","free-memory":"900","total-memory":"1000","uptime":"1w2d3h4m5s"}""", "")
            "/rest/ip/dhcp-server/lease" -> Triple(200, """[{"address":"1"},{"address":"2"}]""", "")
            "/control/stats" -> Triple(200, """{"num_dns_queries":1234567,"num_blocked_filtering":89,"avg_processing_time":0.028344}""", "")
            "/api/v2/auth/login" -> Triple(200, "Ok.", "Set-Cookie: SID=abc; HttpOnly\r\n")
            "/api/v2/torrents/info" -> if (r.header("Cookie") != "SID=abc") Triple(403, "", "") else Triple(200, """[{"dlspeed":2500000,"upspeed":40000}]""", "")
            "/mudado/rest/system/resource" -> Triple(302, "", "Location: /rest/system/resource\r\n")
            else -> Triple(200, "<html>", "")
        }
    }
    private val base = "http://127.0.0.1:${http.port}"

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
        assertEquals(State.OK, Probe.run(device("port", "127.0.0.1:${http.port}")).state)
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
        api.handle("POST settings", mapOf("font" to "lexend", "size" to "enorme", "hidden" to "apps,x"))
        assertEquals("lexend", store.config.settings.font)
        assertEquals("medium", store.config.settings.size)
        assertEquals(setOf("apps"), store.config.settings.hidden)
        api.handle("POST pin", mapOf("id" to "app:x", "on" to "true"))
        assertEquals(listOf("app:x"), store.config.settings.pinned)
    }

    @Test fun guardaOtrasPantallas() {
        api.handle("POST screen", mapOf("name" to "Sala", "address" to "192.168.1.21", "mac" to "aa-bb-cc-dd-ee-0f"))
        assertEquals(Screen("Sala", "http://192.168.1.21:8787", "AA:BB:CC:DD:EE:0F"), store.config.screens.single())
        assertEquals(store.config, Config.parse(saved) { it.reversed() })
        assertThrows(Fail::class.java) { api.handle("POST screen", mapOf("name" to "X", "address" to "1.1.1.1", "mac" to "aa")) }
        api.handle("POST screen/delete", mapOf("address" to "http://192.168.1.21:8787"))
        assertTrue(store.config.screens.isEmpty())
        val packet = Power.packet("AA:BB:CC:DD:EE:0F")
        assertEquals(102, packet.size)
        assertEquals(0x0F.toByte(), packet[101])
    }

    @Test fun guardaElServidorDeVideoSoloSiAceptaLaClave() {
        val server = java.net.ServerSocket(0)
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) server.accept().use { s ->
                val lines = generateSequence(s.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
                val ok = lines.any { it == "Authorization: Basic " + java.util.Base64.getEncoder().encodeToString("tv:buena".toByteArray()) }
                s.getOutputStream().write("RTSP/1.0 ${if (ok) "200 OK" else "401 Unauthorized"}\r\n\r\n".toByteArray())
            }
        }
        val address = "127.0.0.1:${server.localPort}"
        fun save(pass: String, to: String = address) = api.handle("POST cameras", mapOf("address" to to, "pass" to pass))
        assertEquals("camera_login", assertThrows(Fail::class.java) { save("mala") }.code)
        assertEquals("", store.config.cameras.address)
        save("buena"); save("")
        assertEquals(CameraServer("rtsp://$address", "buena"), store.config.cameras)
        assertFalse(api.handle("GET config", emptyMap())!!.contains("buena"))
        assertFalse(saved.contains("buena"))
        assertEquals(store.config, Config.parse(saved) { it.reversed() })
        assertEquals("camera_down", assertThrows(Fail::class.java) { save("buena", "127.0.0.1:1") }.code)
        save("", ""); assertEquals(CameraServer(), store.config.cameras)
        server.close()
    }

    /** El asistente guarda la dirección solo si allí responde el servidor elegido. */
    @Test fun elAsistenteEncuentraElServidor() {
        FakeHttp { r -> if (r.path == "/manifest.json") Triple(200, """{"name":"Home Assistant"}""", "") else Triple(200, "up", "") }.use { server ->
            val address = "127.0.0.1:${server.port}"
            api.handle("POST homepage/find", mapOf("kind" to "ha", "address" to address))
            assertEquals("http://$address", store.config.ha.address)
            assertFalse(store.config.ha.on)
            api.handle("POST homepage/find", mapOf("kind" to "homepage", "address" to address))
            assertEquals("http://$address", store.config.homepage.address)
        }
        val before = store.config
        for ((address, code) in listOf(base to "not_ha", "127.0.0.1:1" to "ha_down"))
            assertEquals(code, assertThrows(Fail::class.java) { api.handle("POST homepage/find", mapOf("kind" to "ha", "address" to address)) }.code)
        assertEquals(before, store.config)
    }

    @Test fun recuerdaDesdeCuandoEstaCaido() {
        var state = State.DOWN
        val monitor = Monitor(store, client) { Reading(state) }
        api.handle("POST device", mapOf("type" to "ping", "name" to "A", "address" to "1.1.1.1"))
        val id = store.config.devices.single().id
        fun next(s: State): Reading { state = s; monitor.refresh(id); Thread.sleep(1500); return monitor.reading(id) }
        monitor.start(); Thread.sleep(300)
        assertEquals("si ya estaba caído no se sabe desde cuándo", 0L, monitor.reading(id).since)
        next(State.OK)
        val since = next(State.DOWN).since
        assertTrue(System.currentTimeMillis() / 1000 - since in 0..5)
        assertEquals(since, next(State.DOWN).since)
        monitor.stop()
    }

    @Test fun elMonitorActualizaYSeDetiene() {
        var count = 0
        val monitor = Monitor(store, client) { count++; Reading(State.OK) }
        api.handle("POST device", mapOf("type" to "ping", "name" to "A", "address" to "1.1.1.1"))
        val id = store.config.devices.single().id
        monitor.start(); Thread.sleep(300)
        assertEquals(State.OK, monitor.reading(id).state)
        assertEquals(1, count)
        monitor.refresh(id); Thread.sleep(1500)
        assertTrue(count == 2)
        monitor.stop(); monitor.refresh(id); Thread.sleep(1500)
        assertEquals(2, count)
    }
}
