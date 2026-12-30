// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Un Homepage imitado con respuestas copiadas de las versiones 1.4.6 y 2.11.0. */
class HomepageTest {
    private var password = ""
    private var allowed = true
    private val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val down = """{"error":{"message":"HTTP Error","data":{"error":{"rawError":{"code":"ECONNREFUSED"}}}}}"""
    private val http = FakeHttp { r ->
        requests += r.path
        fun widget(name: String, endpoint: String) = "service=$name" in r.path && "endpoint=$endpoint" in r.path
        when {
            !allowed -> Triple(400, """{"error":"Host validation failed. See logs for more details."}""", "")
            r.path == "/api/auth/csrf" -> Triple(200, """{"csrfToken":"abc"}""", "Set-Cookie: csrf=1; Path=/\r\n")
            r.path == "/api/auth/callback/credentials" -> if (r.header("Cookie") == "csrf=1" && r.body == "csrfToken=abc&password=$password&json=true")
                Triple(200, "{}", "Set-Cookie: sesion=2; HttpOnly\r\n") else Triple(401, "{}", "")
            password.isNotEmpty() && "sesion=2" !in r.header("Cookie") -> Triple(307, "", "Location: /auth/signin\r\n")
            r.path == "/api/services" -> Triple(200, """[{"name":"Red local","services":[
                {"name":"MikroTik Router","widgets":[{"type":"mikrotik","index":0}]},{"name":"MikroTik 02","widgets":[{"type":"mikrotik","index":0}]},
                {"name":"Router apagado","widgets":[{"type":"mikrotik","index":0}]},{"name":"Internet","ping":"1.1.1.1","widgets":[]}],"groups":[]},
                {"name":"Equipos","services":[{"name":"NAS/1 ñ","siteMonitor":"http://a/","widgets":[]},{"name":"Docker","container":"web","server":"local"},
                {"name":"Cámara","href":"${base()}"},{"name":"Nota","widgets":[]}],
                "groups":[{"name":"Descargas","services":[{"name":"qBittorrent","widgets":[{"type":"qbittorrent","index":0}]}]}]}]""", "")
            widget("MikroTik%20Router", "system") -> Triple(200, """{"cpu-load":"8","free-memory":"900","total-memory":"1000","uptime":"1w2d3h"}""", "")
            widget("MikroTik%20Router", "leases") -> Triple(200, """[{"address":"1"}]""", "")
            widget("MikroTik%2002", "system") -> Triple(401, """{"error":{"message":"HTTP Error","data":"{\"error\": 401}"}}""", "")
            widget("Router%20apagado", "system") -> Triple(500, down, "")
            widget("qBittorrent", "torrents") -> Triple(200, """[{"dlspeed":2500000,"upspeed":40000}]""", "")
            r.path == "/api/ping?groupName=Red%20local&serviceName=Internet" -> Triple(200, """{"alive":true,"time":12.4}""", "")
            r.path == "/api/siteMonitor?groupName=Equipos&serviceName=NAS%2F1%20%C3%B1" -> Triple(200, """{"status":500,"latency":1}""", "")
            r.path == "/api/docker/status/web/local" -> Triple(200, """{"status":"running","health":"healthy"}""", "")
            else -> Triple(404, "<html>", "")
        }
    }
    private fun base(): String = "http://127.0.0.1:${http.port}"
    private val client = HomepageClient()
    private val store = Store(Config()) {}
    private val monitor = Monitor(store, client, Probe::run)
    private val api = ConfigApi(store, monitor, client, Probe::run)

    @After fun stop() { monitor.stop(); http.close() }

    private fun connect(pass: String = "") = api.handle("POST homepage", mapOf("address" to base(), "pass" to pass))
    private fun read(name: String) = store.config.homepage.run { client.read(this, services.first { it.name == name }) }

    @Test fun leeLosServicios() {
        connect()
        assertEquals(listOf("uptime=1w 2d", "cpu=8 %", "memory=10 %", "leases=1"), read("MikroTik Router").metrics.map { "${it.label}=${it.value}" })
        assertEquals("bad_login", read("MikroTik 02").error)
        assertEquals(State.DOWN, read("Router apagado").state)
        assertEquals("12 ms", read("Internet").metrics.single().value)
        assertEquals(State.DOWN, read("NAS/1 ñ").state)
        assertEquals(State.OK, read("Docker").state)
        assertEquals("comprueba el enlace desde la TV", State.OK, read("Cámara").state)
        assertEquals("2 MB/s", read("qBittorrent").metrics.first { it.label == "download" }.value)
    }

    @Test fun ordenaPorSeccionYRecuerdaLoElegido() {
        connect()
        assertFalse(store.config.settings.demo)
        fun names(group: String) = monitor.devices().filter { it.group == group }.map { it.name }
        assertEquals(listOf("MikroTik Router", "MikroTik 02", "Router apagado", "Internet"), names("network"))
        assertEquals("sin nada que consultar no se muestra", listOf("NAS/1 ñ", "Docker", "Cámara", "qBittorrent"), names("devices"))
        api.handle("POST homepage/place", mapOf("id" to "hp:Equipos/Docker", "place" to "none"))
        connect()
        assertEquals(listOf("NAS/1 ñ", "Cámara", "qBittorrent"), names("devices"))
        assertEquals(store.config, Config.parse(store.config.toJson { it.reversed() }) { it.reversed() })
    }

    @Test fun entraConContrasenaYNoLaDevuelve() {
        password = "secreta"
        assertEquals("homepage_login", assertThrows(Fail::class.java) { connect() }.code)
        assertEquals("homepage_login", assertThrows(Fail::class.java) { connect("otra") }.code)
        assertFalse("no guarda una conexión que falló", store.config.homepage.on)
        connect("secreta")
        assertEquals("12 ms", read("Internet").metrics.single().value)
        assertFalse(api.handle("GET config", emptyMap())!!.contains("secreta"))
    }

    @Test fun explicaPorQueNoConecta() {
        allowed = false
        assertEquals("homepage_host", assertThrows(Fail::class.java) { connect() }.code)
        assertEquals("homepage_down", assertThrows(Fail::class.java) { api.handle("POST homepage", mapOf("address" to "http://127.0.0.1:1")) }.code)
    }

    @Test fun usaLaConsultaDirectaSiHomepageCae() {
        api.handle("POST device", mapOf("type" to "ping", "name" to "Directo", "address" to "127.0.0.1"))
        connect()
        requests.clear()
        monitor.start(); wait { monitor.reading("hp:Red local/Internet").state == State.OK }
        assertFalse(monitor.devices().any { it.name == "Directo" })
        val seen = requests.size
        Thread.sleep(2500)
        assertEquals("no repite consultas antes de tiempo", seen, requests.size)
        http.close()
        monitor.refresh("hp:Red local/Internet"); wait { monitor.fallback }
        assertEquals("homepage_down", monitor.problem("homepage"))
        assertEquals(listOf("Directo"), monitor.devices().map { it.name })
        api.handle("POST homepage/source", mapOf("on" to "false"))
        assertFalse(monitor.fallback)
    }

    @Test fun abreLaConfiguracionAnterior() {
        val old = org.json.JSONObject(Config().toJson { it }).apply { remove("homepage") }.toString()
        assertEquals(Server(), Config.parse(old) { it }.homepage)
        assertNull(monitor.problem("homepage"))
    }

    /** Con HOMEPAGE_REAL=dirección se prueba contra un Homepage de verdad. */
    @Test fun leeUnHomepageReal() {
        val address = System.getenv("HOMEPAGE_REAL") ?: return
        api.handle("POST homepage", mapOf("address" to address, "pass" to System.getenv("HOMEPAGE_CLAVE").orEmpty()))
        println("REAL $address"); store.config.homepage.run { services.forEach { println("REAL ${it.name}: ${client.read(this, it)}") } }
        assertTrue(store.config.homepage.devices.isNotEmpty())
    }

    private fun wait(done: () -> Boolean) { repeat(80) { if (done()) return; Thread.sleep(50) }; assertTrue("tardó demasiado", done()) }
}
