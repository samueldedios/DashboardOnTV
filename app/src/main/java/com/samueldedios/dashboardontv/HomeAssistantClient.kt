// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.net.URI
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLParameters
import org.java_websocket.client.WebSocketClient
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ServerHandshake
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Lee los equipos de Home Assistant (home-assistant.io) por su WebSocket. Home Assistant avisa cada cambio,
 * así que la TV mantiene una sola conexión y no consulta nada por su cuenta.
 */
class HomeAssistantClient : Source {
    @Volatile override var pushed: (String?) -> Unit = {}
    @Volatile private var live: Link? = null
    @Volatile private var closings = 0
    private val opening = Any()

    override fun services(h: Server): Pair<List<Service>, String> {
        val link = link(h)
        link.load()
        return link.units.values.map { it.service }.sortedWith(compareBy({ ORDER.indexOf(it.type) }, { it.name.lowercase() })).take(150) to
            link.trust.accepted.ifEmpty { h.cert }
    }

    override fun read(h: Server, s: Service): Reading = try {
        val link = link(h)
        val unit = link.units[s.key]
        if (unit == null) Reading(State.ERROR, error = "missing") else {
            link.watch(h.devices.mapNotNull { d -> link.units[d.id.removePrefix("ha:")] } + unit)
            evaluate(link, unit)
        }
    } catch (e: Fail) {
        Reading(State.ERROR, error = e.code)
    } catch (e: JSONException) {
        Reading(State.ERROR, error = "bad_answer")
    }

    override fun close() {
        closings++
        val link = live ?: return
        live = null
        link.pushed = {}
        link.close()
    }

    private fun link(h: Server): Link = synchronized(opening) {
        live?.takeIf { it.isOpen && it.serves(h) }?.let { return it }
        close()
        val turn = closings
        val link = Link(h)
        try {
            link.enter()
            link.load()
        } catch (e: InterruptedException) {
            link.close()
            throw Fail("ha_down")
        } catch (e: Fail) {
            link.close()
            throw e
        }
        link.pushed = { pushed(it) }
        live = link
        // El panel dejó la pantalla mientras se conectaba.
        if (turn != closings) { close(); throw Fail("ha_down") }
        link
    }

    /** Una entidad de Home Assistant, con la clave que le puso su integración. */
    private class Entity(val id: String, val platform: String, val key: String)

    private class Device(val service: Service, val entities: List<Entity>)

    private data class Value(val state: String, val since: Long, val unit: String, val kind: String, val name: String) {
        val gone get() = state == "unavailable" || state == "unknown"
    }

    private class Link(private val h: Server, val trust: Probe.Trust = Probe.Trust(h.cert)) :
        WebSocketClient(URI(h.address.replaceFirst("http", "ws") + "/api/websocket"), Draft_6455(emptyList(), 16_000_000)) {
        val states: MutableMap<String, Value> = ConcurrentHashMap() // con el tipo general: el de Java 8 falla en Android 6
        @Volatile var units: Map<String, Device> = emptyMap()
        @Volatile var pushed: (String?) -> Unit = {}
        private val answers = ConcurrentHashMap<Int, BlockingQueue<JSONObject>>()
        private val greetings = ArrayBlockingQueue<String>(4)
        private val watched = HashSet<String>()
        private val owners = ConcurrentHashMap<String, String>()
        private val history = ConcurrentHashMap<String, ArrayDeque<Pair<Long, Double>>>()
        private var last = 0
        private var panels = false
        @Volatile private var failure = ""

        init {
            isDaemon = true
            connectionLostTimeout = 20
            if (h.address.startsWith("https")) setSocketFactory(trust.factory)
        }

        fun serves(h: Server) = h.address == this.h.address && h.pass == this.h.pass && (h.cert == trust.expected || h.cert == trust.accepted)

        /** Conecta y entra con el token. */
        fun enter() {
            if (h.pass.isEmpty()) throw Fail("ha_login")
            if (!connectBlocking(5, TimeUnit.SECONDS)) throw Fail(failure.ifEmpty { "ha_down" })
            // El nombre del certificado se revisa antes de enviar el token. Uno propio se reconoce por su huella.
            if (hasSSLSupport() && trust.accepted.isEmpty() && !HttpsURLConnection.getDefaultHostnameVerifier().verify(uri.host, sslSession)) throw Fail("ha_cert")
            if (greetings.poll(8, TimeUnit.SECONDS) != "auth_required") throw Fail("not_ha")
            send(JSONObject().put("type", "auth").put("access_token", h.pass).toString())
            when (greetings.poll(8, TimeUnit.SECONDS)) {
                "auth_ok" -> Unit
                "auth_invalid" -> throw Fail("ha_login")
                else -> throw Fail(failure.ifEmpty { "ha_down" })
            }
        }

        // La versión original exige Android 7.
        override fun onSetSSLParameters(parameters: SSLParameters) = Unit

        override fun onOpen(handshake: ServerHandshake) = Unit

        override fun onError(e: Exception) {
            if (failure.isEmpty()) failure = when {
                e is java.io.IOException && Probe.certChanged(e) -> "ha_cert"
                else -> "ha_down"
            }
        }

        override fun onClose(code: Int, reason: String?, remote: Boolean) {
            // Respondió, pero no con un WebSocket.
            if (failure.isEmpty()) failure = if (code == 1002) "not_ha" else "ha_down"
            greetings.offer("closed")
            answers.values.forEach { it.offer(JSONObject()) }
            pushed(null)
        }

        override fun onMessage(text: String) {
            val m = try { JSONObject(text) } catch (e: JSONException) { return }
            when (val type = m.optString("type")) {
                "auth_required", "auth_ok", "auth_invalid" -> greetings.offer(type)
                "result" -> answers[m.optInt("id")]?.offer(m)
                "event" -> m.optJSONObject("event")?.let { event ->
                    val changed = apply(event)
                    answers[-m.optInt("id")]?.offer(m)
                    changed.mapNotNullTo(HashSet()) { owners[it] }.forEach { pushed(it) }
                }
            }
        }

        /** Junta los cambios con lo que ya se sabía y devuelve las entidades que cambiaron. */
        private fun apply(event: JSONObject): List<String> {
            val changed = mutableListOf<String>()
            event.optJSONObject("a")?.let { all ->
                for (id in all.keys()) all.optJSONObject(id)?.let { put(id, merge(null, it)); changed += id }
            }
            event.optJSONObject("c")?.let { all ->
                for (id in all.keys()) all.optJSONObject(id)?.optJSONObject("+")?.let { put(id, merge(states[id], it)); changed += id }
            }
            event.optJSONArray("r")?.let { all -> for (i in 0 until all.length()) { states.remove(all.getString(i)); changed += all.getString(i) } }
            return changed
        }

        private fun merge(old: Value?, s: JSONObject): Value {
            val a = s.optJSONObject("a") ?: JSONObject()
            fun attribute(key: String, now: String?) = if (a.has(key)) a.optString(key) else now.orEmpty()
            return Value(s.optString("s", old?.state ?: "unknown"), s.optDouble("lc", old?.since?.toDouble() ?: s.optDouble("lu", 0.0)).toLong(),
                attribute("unit_of_measurement", old?.unit), attribute("device_class", old?.kind), attribute("friendly_name", old?.name))
        }

        private fun put(id: String, value: Value) {
            states[id] = value
            history[id]?.let { synchronized(it) { it.addLast(now() to (value.state.toDoubleOrNull() ?: Double.NaN)) } }
        }

        private fun request(type: String, fields: JSONObject = JSONObject(), event: Boolean = false): JSONObject {
            val queue = ArrayBlockingQueue<JSONObject>(2)
            val first = ArrayBlockingQueue<JSONObject>(1)
            // Home Assistant exige que los números lleguen en orden.
            val id = synchronized(answers) {
                val id = ++last
                answers[id] = queue
                if (event) answers[-id] = first
                try { send(fields.put("id", id).put("type", type).toString()) } catch (e: RuntimeException) { throw Fail("ha_down") }
                id
            }
            try {
                val answer = queue.poll(10, TimeUnit.SECONDS) ?: throw Fail("ha_down")
                if (!answer.has("success")) throw Fail("ha_down")
                if (!answer.getBoolean("success")) throw Fail("bad_answer")
                if (event) first.poll(10, TimeUnit.SECONDS)
                return answer
            } catch (e: InterruptedException) {
                throw Fail("ha_down")
            } finally { answers.remove(id); answers.remove(-id) }
        }

        /** Arma la lista de equipos con los registros de Home Assistant y los sensores "Panel …". */
        @Synchronized fun load() {
            if (!panels) {
                request("subscribe_entities", JSONObject().put("include", JSONObject().put("entity_globs", JSONArray(listOf("sensor.panel_*", "binary_sensor.panel_*")))), true)
                panels = true
            }
            val devices = request("config/device_registry/list").getJSONArray("result")
            val entries = request("config/entity_registry/list_for_display").getJSONObject("result").getJSONArray("entities")
            val byDevice = HashMap<String, MutableList<Entity>>()
            for (i in 0 until entries.length()) {
                val e = entries.getJSONObject(i)
                val id = e.getString("ei")
                val device = e.optString("di")
                if (device.isEmpty() || e.optBoolean("hb") || PANEL.matches(id) || id.substringBefore('.') !in DOMAINS) continue
                byDevice.getOrPut(device) { mutableListOf() } += Entity(id, e.optString("pl"), e.optString("tk"))
            }
            val found = LinkedHashMap<String, Device>()
            for (i in 0 until devices.length()) {
                val d = devices.getJSONObject(i)
                val id = d.getString("id")
                fun text(key: String) = if (d.isNull(key)) "" else d.optString(key)
                val all = byDevice[id] ?: continue
                val platform = (all.find { it.platform in PLATFORMS } ?: all.first()).platform
                val type = type(platform, text("model"))
                val useful = all.filter { useful(it, type) }
                if (useful.isEmpty()) continue
                val name = text("name_by_user").ifEmpty { text("name") }.ifEmpty { platform }
                found[id] = Device(Service(PLATFORMS[platform]?.second ?: platform, name.take(60), type, key = id), useful)
            }
            states.keys.mapNotNull { PANEL.matchEntire(it) }.groupBy({ it.groupValues[1] }, { Entity(it.value, "panel", LABELS.getValue(it.groupValues[2])) })
                .toSortedMap().forEach { (card, list) ->
                    val type = when {
                        Regex("internet|wan").containsMatchIn(card) -> "internet"
                        card.startsWith("nas") -> "nas"
                        CAMERA.containsMatchIn(card) -> "camera"
                        else -> "service"
                    }
                    found["panel:$card"] = Device(Service("Panel", title(states[list.first().id]?.name.orEmpty(), card), type, key = "panel:$card"), list)
                }
            units = found
            owners.clear()
            found.forEach { (key, device) -> device.entities.forEach { owners[it.id] = "ha:$key" } }
        }

        /** "Panel NAS Asustor CPU" se muestra como "NAS Asustor". */
        private fun title(name: String, card: String) =
            name.trim().split(Regex("\\s+")).drop(1).dropLast(1).joinToString(" ").ifEmpty { card.replace('_', ' ') }

        /** Pide los valores de estos equipos la primera vez; después llegan solos. */
        @Synchronized fun watch(devices: List<Device>) {
            val fresh = devices.flatMap { it.entities }.filter { it.platform != "panel" }.map { it.id }.distinct() - watched
            if (fresh.isEmpty()) return
            request("subscribe_entities", JSONObject().put("entity_ids", JSONArray(fresh)), true)
            watched += fresh
        }

        /** La última hora de un sensor, un valor por minuto. La primera vez la entrega Home Assistant; luego se completa aquí. */
        @Synchronized fun lastHour(id: String): List<Float> {
            val series = history[id] ?: ArrayDeque<Pair<Long, Double>>().also { series ->
                history[id] = series
                val start = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date((now() - 3600) * 1000))
                val fields = JSONObject().put("start_time", start).put("entity_ids", JSONArray(listOf(id)))
                    .put("minimal_response", true).put("no_attributes", true).put("significant_changes_only", false)
                // Sin el historial de Home Assistant, el gráfico se llena con lo que vaya llegando.
                val past = try { request("history/history_during_period", fields).getJSONObject("result").optJSONArray(id) } catch (e: Fail) { null } ?: JSONArray()
                val points = List(past.length()) { past.getJSONObject(it).run { optDouble("lu").toLong() to (optString("s").toDoubleOrNull() ?: Double.NaN) } }
                synchronized(series) { series.addAll(0, points) }
            }
            val first = now() / 60 - 59
            synchronized(series) {
                // Se conserva un valor anterior a la hora: vale hasta que cambie.
                while (series.size > 1 && series[1].first / 60 < first) series.removeFirst()
                var value = Double.NaN
                val minutes = series.groupBy({ it.first / 60 }, { it.second })
                minutes[minutes.keys.filter { it < first }.maxOrNull()]?.let { value = it.last() }
                return List(60) { i ->
                    val here = minutes[first + i]
                    if (here != null) value = here.last()
                    (here?.filterNot { it.isNaN() }?.takeIf { it.isNotEmpty() }?.average() ?: value).toFloat()
                }
            }
        }
    }

    private fun evaluate(link: Link, device: Device): Reading {
        val known = device.entities.mapNotNull { e -> link.states[e.id]?.let { e to it } }
        if (known.isEmpty()) return Reading(State.WAITING)
        val type = device.service.type
        // En una cámara manda la imagen: sus sensores de movimiento pueden no tener valor.
        val signs = known.filter { it.first.id.startsWith("camera.") }.ifEmpty { known }
        if (signs.all { it.second.gone }) return Reading(State.DOWN, since = signs.maxOf { it.second.since })
        val metrics = LinkedHashMap<String, Metric>()
        val series = HashMap<String, String>()
        var stopped = 0L
        for ((e, v) in known) {
            if (v.gone) continue
            val label = label(e, v, type) ?: continue
            if (label == "status") {
                val state = v.state.lowercase()
                if (state in ALIVE) continue
                if (state == "offline" || state == "off" && type !in MACHINES) return Reading(State.DOWN, since = v.since)
                stopped = maxOf(stopped, v.since, 1)
            } else if (label !in metrics) {
                metrics[label] = Metric(label, format(label, v) ?: continue)
                series[label] = e.id
            }
        }
        if (stopped > 0) return Reading(State.STOPPED, since = stopped)
        metrics.remove("running")?.let { r -> metrics["containers"] = Metric("containers", metrics["containers"]?.let { "${r.value} / ${it.value}" } ?: r.value) }
        val order = if (type == "mikrotik") ROUTER else METRICS
        val trend = if (type != "internet") emptyMap() else series.filterKeys { it == "download" || it == "upload" }.mapValues { link.lastHour(it.value) }
        return Reading(State.OK, metrics.values.filter { it.label in order }.sortedBy { order.indexOf(it.label) }.take(4), trend = trend)
    }

    companion object {
        private val DOMAINS = setOf("sensor", "binary_sensor", "camera")
        private val MACHINES = setOf("vm", "container")
        private val ALIVE = setOf("on", "online", "running", "up", "healthy")
        private val CAMERA = Regex("cam|nvr|dvr")
        /** Orden de la lista. Lo que no está aquí no existe. */
        private val ORDER = listOf("internet", "adguard", "mikrotik", "router", "node", "nas", "vm", "container", "docker", "camera", "qbittorrent", "ping", "service", "storage", "other")
        private val METRICS = listOf("download", "upload", "torrents", "queries", "blocked", "containers", "cpu", "memory", "disk", "temperature", "latency", "uptime")
        private val ROUTER = listOf("uptime", "cpu", "memory", "temperature", "latency")

        /** Integraciones de Home Assistant que sabemos mostrar: cómo se ven y su nombre. */
        private val PLATFORMS = mapOf(
            "mikrotik" to ("mikrotik" to "MikroTik"), "adguard" to ("adguard" to "AdGuard Home"), "pi_hole" to ("adguard" to "Pi-hole"),
            "qbittorrent" to ("qbittorrent" to "qBittorrent"), "transmission" to ("qbittorrent" to "Transmission"),
            "proxmoxve" to ("node" to "Proxmox"), "portainer" to ("docker" to "Portainer"), "ping" to ("ping" to "Ping"),
            "opnsense" to ("router" to "OPNsense"), "unifi" to ("router" to "UniFi"), "tplink_omada" to ("router" to "Omada"),
            "fritz" to ("router" to "FRITZ!Box"), "asuswrt" to ("router" to "ASUSWRT"), "openwrt" to ("router" to "OpenWrt"),
            "synology_dsm" to ("nas" to "Synology"), "qnap" to ("nas" to "QNAP"), "truenas" to ("nas" to "TrueNAS"),
            "systemmonitor" to ("node" to "System Monitor"), "glances" to ("node" to "Glances"),
            "onvif" to ("camera" to "ONVIF"), "dahua" to ("camera" to "Dahua"), "hikvision" to ("camera" to "Hikvision"),
            "reolink" to ("camera" to "Reolink"), "frigate" to ("camera" to "Frigate"), "generic" to ("camera" to "Cámara IP"),
            "speedtestdotnet" to ("internet" to "Speedtest"), "uptimerobot" to ("service" to "UptimeRobot"), "uptime_kuma" to ("service" to "Uptime Kuma"),
        )

        private fun type(platform: String, model: String) = when {
            platform == "proxmoxve" -> when (model) { "VM" -> "vm"; "Container" -> "container"; "Storage" -> "storage"; else -> "node" }
            platform == "portainer" && model != "Endpoint" && model != "Server" -> "other"
            else -> PLATFORMS[platform]?.first ?: "other"
        }

        /** Claves de cada integración que ya sabemos qué miden. */
        private val KEYS = mapOf(
            "cpu_load" to "cpu", "node_cpu" to "cpu", "vm_cpu" to "cpu", "container_cpu" to "cpu", "cpu_usage_total" to "cpu", "cpu_total_load" to "cpu", "processor_use" to "cpu", "cpu_usage" to "cpu",
            "memory_usage" to "memory", "node_memory_percentage" to "memory", "vm_memory_percentage" to "memory", "container_memory_percentage" to "memory",
            "memory_usage_percentage" to "memory", "memory_real_usage" to "memory", "memory_use_percent" to "memory", "memory_percent_used" to "memory",
            "disk_usage" to "disk", "storage_used_percentage" to "disk", "disk_use_percent" to "disk", "volume_percentage_used" to "disk",
            "cpu_temperature" to "temperature", "cpu_temp" to "temperature", "dns_queries" to "queries", "dns_queries_today" to "queries",
            "dns_queries_blocked" to "blocked", "ads_blocked" to "blocked", "ads_blocked_today" to "blocked",
            "average_processing_speed" to "latency", "round_trip_time_avg" to "latency", "all_torrents" to "torrents", "total_torrents" to "torrents",
            "download_speed" to "download", "upload_speed" to "upload", "download" to "download", "upload" to "upload", "ping" to "latency",
            "containers_running" to "running", "containers_count" to "containers",
            "node_status" to "status", "vm_status" to "status", "container_status" to "status", "container_state" to "status",
        )

        /** La última palabra de los sensores "Panel …" dice qué miden. */
        private val LABELS = mapOf(
            "cpu" to "cpu", "memory" to "memory", "memoria" to "memory", "ram" to "memory", "disk" to "disk", "disco" to "disk", "espacio" to "disk",
            "temperature" to "temperature", "temperatura" to "temperature", "download" to "download", "descarga" to "download", "bajada" to "download",
            "upload" to "upload", "subida" to "upload", "latency" to "latency", "latencia" to "latency", "uptime" to "uptime", "activo" to "uptime",
            "status" to "status", "estado" to "status",
        )
        private val PANEL = Regex("(?:binary_)?sensor\\.panel_(.+)_(${LABELS.keys.joinToString("|")})")
        private val HINTS = listOf("cpu" to Regex("(^|_)(cpu|processor|procesador)"), "memory" to Regex("(^|_)(mem|ram)"), "disk" to Regex("(^|_)(dis[ck]|volum|storage|almacenamiento)"))

        /** ¿Vale la pena pedir esta entidad? De una integración desconocida, solo lo que se reconoce por su nombre. */
        private fun useful(e: Entity, type: String) = when {
            e.id.startsWith("camera.") -> type == "camera"
            e.key in KEYS -> true
            type == "camera" -> false
            type != "other" && e.key.isEmpty() -> true
            else -> HINTS.any { it.second.containsMatchIn(e.id.substringAfter('.')) }
        }

        private fun label(e: Entity, v: Value, type: String): String? = when {
            e.platform == "panel" -> e.key
            e.id.startsWith("binary_sensor.") -> if (e.platform != "mikrotik" && v.kind in setOf("connectivity", "running")) "status" else null
            e.id.startsWith("camera.") -> null
            // Una clave igual puede medir bytes en otra integración.
            KEYS[e.key] in setOf("cpu", "memory", "disk") && v.unit != "%" -> null
            e.key in KEYS -> KEYS[e.key]
            v.kind == "uptime" -> "uptime"
            v.kind == "temperature" -> if (type == "camera") null else "temperature"
            v.unit == "%" -> HINTS.find { it.second.containsMatchIn(e.id.substringAfter('.')) }?.first
            else -> null
        }

        private fun now() = System.currentTimeMillis() / 1000

        private fun format(label: String, v: Value): String? {
            if (label == "uptime") return uptime(v)
            val number = v.state.toDoubleOrNull() ?: return null
            return when (label) {
                "queries", "blocked", "torrents", "running", "containers" -> Probe.count(Math.round(number))
                "download", "upload" -> number(number, if (number < 10) 1 else 0) + " " + v.unit.replace("bit/s", "b/s").ifEmpty { "Mb/s" }
                "latency" -> number(number, 0) + " " + v.unit.ifEmpty { "ms" }
                "temperature" -> number(number, 0) + " " + v.unit.ifEmpty { "°C" }
                else -> number(number, 0) + " %"
            }
        }

        private fun number(value: Double, decimals: Int) =
            NumberFormat.getNumberInstance().apply { maximumFractionDigits = decimals; minimumFractionDigits = 0 }.format(value)

        /** Home Assistant da la fecha de arranque, o una duración con su unidad. */
        private fun uptime(v: Value): String? {
            val unit = when (v.unit) { "s" -> 1; "min" -> 60; "h" -> 3600; "d" -> 86400; else -> 0 }
            val seconds = if (unit > 0) ((v.state.toDoubleOrNull() ?: return null) * unit).toLong() else {
                val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                now() - (runCatching { format.parse(v.state) }.getOrNull() ?: return null).time / 1000
            }
            return duration(maxOf(0, seconds))
        }

        /** Las dos unidades mayores: "1d 8h". */
        fun duration(seconds: Long) = listOf("d" to seconds / 86400, "h" to seconds / 3600 % 24, "m" to seconds / 60 % 60)
            .dropWhile { it.second == 0L }.take(2).filter { it.second > 0 }.joinToString(" ") { "${it.second}${it.first}" }.ifEmpty { "0m" }
    }
}
