// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.net.InetSocketAddress
import java.util.Locale
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Un Home Assistant imitado con el formato de la versión 2026.12.4. */
class HomeAssistantTest {
    private class FakeHa(port: Int = 0) : WebSocketServer(InetSocketAddress("127.0.0.1", port)) {
        val requests = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
        val states = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()
        val devices = JSONArray()
        val entities = JSONArray()
        private val subscribed = java.util.concurrent.ConcurrentHashMap<String, Pair<WebSocket, Int>>()
        private val ready = java.util.concurrent.CountDownLatch(1)

        fun device(id: String, name: String, model: String = "") = devices.put(JSONObject().put("id", id).put("name", name).put("name_by_user", JSONObject.NULL).put("model", model))
        fun entity(device: String, platform: String, id: String, key: String, state: String, unit: String = "", kind: String = "") {
            entities.put(JSONObject().put("ei", id).put("pl", platform).put("di", device).apply { if (key.isNotEmpty()) put("tk", key) })
            state(id, state, unit, kind)
        }
        fun state(id: String, state: String, unit: String = "", kind: String = "", name: String = id) {
            states[id] = JSONObject().put("s", state).put("lc", System.currentTimeMillis() / 1000.0 - 840)
                .put("a", JSONObject().put("unit_of_measurement", unit).put("device_class", kind).put("friendly_name", name))
        }
        /** Un cambio trae solo lo que varió. */
        fun push(id: String, state: String) {
            val (socket, subscription) = subscribed.getValue(id)
            socket.send("""{"id":$subscription,"type":"event","event":{"c":{"$id":{"+":{"s":"$state","lc":${System.currentTimeMillis() / 1000.0}}}}}}""")
        }

        override fun onStart() = ready.countDown()
        override fun onOpen(s: WebSocket, h: ClientHandshake) = s.send("""{"type":"auth_required","ha_version":"2026.12.4"}""")
        override fun onClose(s: WebSocket, code: Int, reason: String?, remote: Boolean) { subscribed.clear() }
        override fun onError(s: WebSocket?, e: Exception) = Unit
        override fun onMessage(s: WebSocket, text: String) {
            val m = JSONObject(text)
            requests += m
            val id = m.optInt("id")
            fun result(value: Any) = s.send(JSONObject().put("id", id).put("type", "result").put("success", true).put("result", value).toString())
            when (m.getString("type")) {
                "auth" -> s.send(if (m.getString("access_token") == "token") """{"type":"auth_ok"}""" else """{"type":"auth_invalid"}""").also { if (m.getString("access_token") != "token") s.close() }
                "config/device_registry/list" -> result(devices)
                "config/entity_registry/list_for_display" -> result(JSONObject().put("entities", entities))
                "history/history_during_period" -> {
                    val now = System.currentTimeMillis() / 1000.0
                    result(JSONObject().put(m.getJSONArray("entity_ids").getString(0), JSONArray().put(JSONObject().put("s", "10").put("lu", now - 3500)).put(JSONObject().put("s", "30").put("lu", now - 1200))))
                }
                "subscribe_entities" -> {
                    val wanted = m.optJSONArray("entity_ids")?.let { a -> List(a.length()) { a.getString(it) } } ?: states.keys.filter { "sensor.panel_" in it }
                    wanted.forEach { subscribed[it] = s to id }
                    result(JSONObject.NULL)
                    s.send(JSONObject().put("id", id).put("type", "event").put("event", JSONObject().put("a", JSONObject(wanted.filter { states.containsKey(it) }.associateWith { states[it] }))).toString())
                }
            }
        }
        fun begin() = apply { isReuseAddr = true; start(); ready.await() }
    }

    private var ha = FakeHa().begin()
    private val client = Sources()
    private val store = Store(Config()) {}
    private val monitor = Monitor(store, client, Probe::run)
    private val api = ConfigApi(store, monitor, client, Probe::run)
    private val locale = Locale.getDefault()

    @Before fun fill() {
        Locale.setDefault(Locale.US)
        ha.device("r1", "MikroTik Router", "RB4011")
        ha.entity("r1", "mikrotik", "sensor.r1_cpu", "cpu_load", "8.4", "%")
        ha.entity("r1", "mikrotik", "sensor.r1_memory", "memory_usage", "11", "%")
        ha.entity("r1", "mikrotik", "sensor.r1_boot", "", utc(-32 * 3600 - 60), kind = "uptime")
        ha.entity("r1", "mikrotik", "binary_sensor.r1_ether5", "", "off", kind = "connectivity")
        ha.device("vm", "web", "VM")
        ha.entity("vm", "proxmoxve", "sensor.web_status", "vm_status", "stopped")
        ha.entity("vm", "proxmoxve", "sensor.web_cpu", "vm_cpu", "0", "%")
        ha.device("ct", "dns", "Container")
        ha.entity("ct", "proxmoxve", "sensor.dns_cpu", "container_cpu", "2", "%")
        ha.entity("ct", "proxmoxve", "sensor.dns_bytes", "container_memory", "512", "MiB")
        ha.device("st", "Storage (local)", "Storage")
        ha.entity("st", "proxmoxve", "sensor.local", "storage_used_percentage", "40", "%")
        ha.device("cam", "Cámara principal")
        ha.entity("cam", "onvif", "camera.main", "", "unavailable")
        ha.entity("cam", "onvif", "binary_sensor.motion", "", "off", kind = "motion")
        ha.device("dns", "AdGuard Home")
        ha.entity("dns", "adguard", "sensor.q", "dns_queries", "1757962", "queries")
        ha.entity("dns", "adguard", "sensor.s", "average_processing_speed", "28.31", "ms")
        ha.device("ping", "NVR")
        ha.entity("ping", "ping", "binary_sensor.nvr", "", "off", kind = "connectivity")
        ha.device("phone", "Celular")
        ha.entity("phone", "mobile_app", "sensor.phone_battery_level", "", "80", "%")
        ha.device("docker", "local", "Endpoint")
        ha.entity("docker", "portainer", "sensor.running", "containers_running", "11")
        ha.entity("docker", "portainer", "sensor.count", "containers_count", "12")
        ha.state("sensor.panel_internet_descarga", "48.26", "Mbit/s", name = "Panel Internet descarga")
        ha.state("sensor.panel_internet_subida", "7.04", "Mbit/s", name = "Panel Internet subida")
        ha.state("sensor.panel_nas_asustor_cpu", "9", "%", name = "Panel NAS Asustor CPU")
        ha.state("sensor.panel_nas_asustor_disco", "62.3", "%", name = "Panel NAS Asustor disco")
    }

    @After fun stop() { monitor.stop(); ha.stop(200); Locale.setDefault(locale) }

    private fun utc(seconds: Int) = java.time.Instant.now().plusSeconds(seconds.toLong()).toString().take(19) + "+00:00"
    private fun connect(pass: String = "token") = api.handle("POST homepage", mapOf("kind" to "ha", "address" to "127.0.0.1:${ha.port}", "pass" to pass))
    private fun service(name: String) = store.config.ha.services.first { it.name == name }
    private fun read(name: String) = client.read(store.config.ha, service(name))
    private fun Reading.text() = metrics.map { "${it.label}=${it.value}" }

    @Test fun ordenaLosEquipos() {
        connect()
        assertFalse(store.config.settings.demo)
        assertEquals(listOf("Internet", "AdGuard Home", "MikroTik Router", "NAS Asustor"), monitor.devices().filter { it.group == "network" }.map { it.name })
        assertEquals("lo que llenaría la pantalla queda oculto", listOf("web", "dns", "local", "Cámara principal", "NVR"), monitor.devices().filter { it.group == "devices" }.map { it.name })
        assertTrue(store.config.ha.services.any { it.name == "Storage (local)" })
        assertFalse(store.config.ha.services.any { it.name == "Celular" })
        assertEquals(store.config, Config.parse(store.config.toJson { it.reversed() }) { it.reversed() })
        assertFalse("no devuelve el token", api.handle("GET config", emptyMap())!!.contains("\"token\""))
    }

    @Test fun leeCadaEquipo() {
        connect()
        ha.requests.clear()
        assertEquals(listOf("uptime=1d 8h", "cpu=8 %", "memory=11 %"), read("MikroTik Router").text())
        assertEquals("un puerto sin cable no es una falla del router", State.OK, read("MikroTik Router").state)
        assertEquals(State.STOPPED, read("web").state)
        assertEquals(listOf("cpu=2 %"), read("dns").text())
        assertEquals(listOf("queries=1,757,962", "latency=28 ms"), read("AdGuard Home").text())
        assertEquals(listOf("containers=11 / 12"), read("local").text())
        assertEquals(listOf("cpu=9 %", "disk=62 %"), read("NAS Asustor").text())
        read("Cámara principal").run { assertEquals(State.DOWN, state); assertEquals("14m", HomeAssistantClient.duration(System.currentTimeMillis() / 1000 - since)) }
        assertEquals(State.DOWN, read("NVR").state)
        assertEquals("pide todos los equipos visibles de una vez", 2, ha.requests.count { it.getString("type") == "subscribe_entities" })
    }

    @Test fun muestraLaUltimaHora() {
        connect()
        val r = read("Internet")
        assertEquals(listOf("download=48 Mb/s", "upload=7 Mb/s"), r.text())
        val down = r.trend.getValue("download")
        assertEquals(60, down.size)
        assertEquals("conserva el valor hasta que cambia", 10f, down[20])
        assertEquals(30f, down[55])
    }

    @Test fun mantieneUnaConexionYRecibeLosCambios() {
        connect()
        monitor.start(); wait { monitor.reading(service("MikroTik Router").id).state == State.OK }
        val asked = ha.requests.size
        ha.push("sensor.r1_cpu", "93")
        wait { monitor.reading(service("MikroTik Router").id).metrics.any { it.value == "93 %" } }
        assertEquals("no volvió a preguntar", asked, ha.requests.size)
        assertEquals(1, ha.connections.size)
        monitor.stop(); wait { ha.connections.isEmpty() }
    }

    @Test fun conservaLosDatosSiElServidorSeApaga() {
        connect()
        val id = service("MikroTik Router").id
        monitor.start(); wait { monitor.reading(id).state == State.OK }
        val port = ha.port
        ha.stop(200)
        wait { monitor.reading(id).state == State.STALE }
        assertEquals("ha_down", monitor.problem)
        assertEquals("8 %", monitor.reading(id).metrics.first { it.label == "cpu" }.value)
        val old = ha
        ha = FakeHa(port).also { n -> for (i in 0 until old.devices.length()) n.devices.put(old.devices.get(i)); for (i in 0 until old.entities.length()) n.entities.put(old.entities.get(i)); n.states.putAll(old.states) }.begin()
        monitor.refreshAll(); wait { monitor.reading(id).state == State.OK }
    }

    @Test fun explicaPorQueNoConecta() {
        fun code(run: () -> Unit) = assertThrows(Fail::class.java) { run() }.code
        assertEquals("ha_login", code { connect("otro") })
        assertEquals("ha_login", code { connect("") })
        assertFalse("no guarda una conexión que falló", store.config.ha.on)
        assertEquals("ha_down", code { api.handle("POST homepage", mapOf("kind" to "ha", "address" to "http://127.0.0.1:1", "pass" to "token")) })
        val web = FakeHttp { Triple(404, "", "") }
        assertEquals("not_ha", code { api.handle("POST homepage", mapOf("kind" to "ha", "address" to "http://127.0.0.1:${web.port}", "pass" to "token")) })
        web.close()
        connect(); wait { ha.connections.isEmpty() } // sin el panel en pantalla no deja la conexión abierta
        assertEquals("el token guardado no viaja a otra dirección", "ha_login", code { api.handle("POST homepage", mapOf("kind" to "ha", "address" to "http://localhost:${ha.port}")) })
    }

    @Test fun soloUnServidorQuedaActivo() {
        connect()
        store.update { it.with(it.homepage.copy(on = true, address = "http://a")) }
        assertFalse(store.config.ha.on)
        api.handle("POST homepage/source", mapOf("kind" to "ha", "on" to "true"))
        assertTrue(store.config.ha.on && !store.config.homepage.on)
        api.handle("POST homepage/source", mapOf("kind" to "ha", "on" to "false"))
        assertFalse(store.config.server.on)
    }

    /** Con HA_REAL=dirección y HA_TOKEN se prueba contra un Home Assistant de verdad. */
    @Test fun leeUnHomeAssistantReal() {
        val address = System.getenv("HA_REAL") ?: return
        api.handle("POST homepage", mapOf("kind" to "ha", "address" to address, "pass" to System.getenv("HA_TOKEN").orEmpty()))
        store.config.ha.run { services.forEach { println("REAL ${it.group} / ${it.name} [${it.type}, ${place(it)}]: ${client.read(this, it)}") } }
        assertTrue(store.config.ha.devices.isNotEmpty())
    }

    private fun wait(done: () -> Boolean) { repeat(120) { if (done()) return; Thread.sleep(50) }; assertTrue("tardó demasiado", done()) }
}
