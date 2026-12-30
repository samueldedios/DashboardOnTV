// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.net.URI
import java.text.Normalizer
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class DeviceConfig(
    val id: String,
    val name: String,
    val type: String,
    val address: String,
    val user: String = "",
    val pass: String = "",
    val every: Int = 30,
    val group: String = "network",
    /** Huella del certificado aceptado la primera vez, para equipos con certificado propio. */
    val cert: String = "",
)

data class Settings(
    val demo: Boolean = true,
    val font: String = "manrope",
    val size: String = "medium",
    val background: String = "mountains",
    val theme: String = "dark",
    val hidden: Set<String> = emptySet(),
    val pinned: List<String> = emptyList(),
    /** Mantiene la web despierta con la pantalla apagada, para poder encenderla desde el celular. */
    val standby: Boolean = true,
    /** Ya se completó el asistente inicial. */
    val welcomed: Boolean = false,
)

/** Otra TV de la casa con esta app. [mac] sirve para encenderla por la red. */
data class Screen(val name: String, val address: String, val mac: String = "")

/** Algo que el servidor del usuario ya vigila. [type] es el widget que tiene en Homepage o la clase de equipo en Home Assistant. */
data class Service(
    val group: String,
    val name: String,
    val type: String = "",
    val index: Int = 0,
    val site: Boolean = false,
    val ping: Boolean = false,
    val container: String = "",
    val server: String = "",
    val href: String = "",
    /** Identificador del equipo en Home Assistant; vacío si viene de Homepage. */
    val key: String = "",
) {
    private val ha get() = key.isNotEmpty()
    val id get() = if (ha) "ha:$key" else "hp:$group/$name"
    /** Widgets de los que mostramos medidas; del resto solo se sabe si responden. */
    val kind get() = if (ha || type in HomepageClient.ENDPOINTS) type else "service"
    val readable get() = kind != "service" || site || ping || container.isNotEmpty() || href.isNotEmpty()
    val place get() = when {
        !readable || ha && type in EXTRAS -> "none"
        // Una máquina virtual llamada "dns" sigue siendo una máquina virtual.
        type in NETWORK || (!ha || type in PLAIN) && NETWORK_NAME.containsMatchIn(name) -> "network"
        else -> "devices"
    }

    /** El nombre sin mayúsculas, tildes ni signos, para compararlo. */
    val plain get() = Normalizer.normalize(name, Normalizer.Form.NFD).filter { it.isLetterOrDigit() }.lowercase()

    private companion object {
        val NETWORK = setOf("mikrotik", "adguard", "pihole", "opnsense", "pfsense", "unifi", "omada", "openwrt", "technitium", "fritzbox", "internet", "router", "node", "nas")
        val PLAIN = setOf("ping", "service")
        /** Home Assistant los conoce, pero llenarían la pantalla: se muestran si el usuario los elige. */
        val EXTRAS = setOf("storage", "other")
        val NETWORK_NAME = Regex("""\b(internet|wan|router|gateway|switch|wifi|dns)\b""", RegexOption.IGNORE_CASE)
    }
}

/** El servidor que hace las consultas por la TV: Homepage o Home Assistant ("ha"). */
data class Server(
    val kind: String = "homepage",
    val on: Boolean = false,
    val address: String = "",
    /** Contraseña de Homepage o token de Home Assistant. */
    val pass: String = "",
    val every: Int = 60,
    val cert: String = "",
    val services: List<Service> = emptyList(),
    /** Sección elegida por el usuario para cada servicio: network, devices o none. */
    val places: Map<String, String> = emptyMap(),
) {
    fun place(s: Service) = places[s.id] ?: s.place

    val devices get() = services.filter { it.readable && place(it) != "none" }
        .map { DeviceConfig(it.id, it.name, it.kind, address, every = every, group = place(it)) }

    companion object {
        /** El servidor al que pertenece un equipo; vacío si la TV lo consulta directamente. */
        fun owner(id: String) = when { id.startsWith("ha:") -> "ha"; id.startsWith("hp:") -> "homepage"; else -> "" }

        /** Fallas del propio servidor, no de un equipo. */
        val ERRORS = setOf("homepage_down", "homepage_login", "homepage_host", "homepage_cert", "not_homepage", "ha_down", "ha_login", "ha_cert", "not_ha")
    }
}

data class Config(
    val settings: Settings = Settings(),
    val devices: List<DeviceConfig> = emptyList(),
    val homepage: Server = Server("homepage"),
    val ha: Server = Server("ha"),
    val screens: List<Screen> = emptyList(),
    val cameras: CameraServer = CameraServer(),
) {
    /** Los servidores en uso. Pueden ser los dos a la vez. */
    val active get() = listOf(ha, homepage).filter { it.on }

    fun server(kind: String) = if (kind == "ha") ha else homepage

    fun with(s: Server) = if (s.kind == "ha") copy(ha = s) else copy(homepage = s)

    /** Equipos que parecen estar en los dos servidores: el que sobra y el que se muestra. */
    val twins: Map<String, String> by lazy(::pair)

    /** Los que se unen en una sola tarjeta. Si el usuario eligió una sección para el que sobra, se muestran los dos. */
    val joined: Map<String, String> by lazy { twins.filterKeys { it !in ha.places && it !in homepage.places } }

    /** Lo que se muestra cuando no responden los servidores [down]: un equipo repetido se lee del que sigue en pie. */
    fun shown(down: Set<String>): List<DeviceConfig> {
        val spare = joined.entries.associate { it.value to it.key }
        val all = active.flatMap { it.devices }.associateBy { it.id }
        return all.values.filter { it.id !in joined }.map { d ->
            val other = spare[d.id]?.let(all::get)
            if (other == null || Server.owner(d.id) !in down || Server.owner(other.id) in down) d
            else other.copy(name = d.name, group = d.group)
        }
    }

    private fun pair(): Map<String, String> {
        if (!ha.on || !homepage.on) return emptyMap()
        fun visible(h: Server) = h.services.filter { it.readable && h.place(it) != "none" }
        val mine = visible(ha)
        val theirs = visible(homepage)
        val free = mine.toMutableList()
        val found = LinkedHashMap<String, String>()
        fun join(a: Service, b: Service) {
            free -= a
            // Un ping de Home Assistant dice menos que un widget de Homepage; en lo demás, Home Assistant sabe más.
            if (b.kind != "service" && a.type in BASIC) found[a.id] = b.id else found[b.id] = a.id
        }
        val rest = theirs.filter { b ->
            val a = free.find { it.plain == b.plain && (b.kind == "service" || it.type == b.kind || it.type in BASIC) }
            if (a != null) join(a, b)
            a == null
        }
        // Con otro nombre, pero es el único de su clase en cada servidor.
        for (b in rest) if (b.kind != "service" && theirs.count { it.kind == b.kind } == 1)
            mine.filter { it.type == b.kind && it.group.startsWith(b.kind, true) }.singleOrNull()?.takeIf { it in free }?.let { join(it, b) }
        return found
    }

    /** [seal] cifra la contraseña antes de guardarla. */
    fun toJson(seal: (String) -> String): String = JSONObject()
        .put("settings", settingsJson(settings))
        .put("devices", JSONArray(devices.map { d ->
            deviceJson(d).put("pass", if (d.pass.isEmpty()) "" else seal(d.pass)).put("cert", d.cert)
        }))
        .put("homepage", serverJson(homepage, seal)).put("ha", serverJson(ha, seal)).put("screens", screensJson(screens))
        .put("cameras", JSONObject().put("address", cameras.address).put("pass", if (cameras.pass.isEmpty()) "" else seal(cameras.pass))).toString()

    private fun serverJson(h: Server, seal: (String) -> String) = JSONObject().put("on", h.on).put("address", h.address).put("every", h.every)
        .put("pass", if (h.pass.isEmpty()) "" else seal(h.pass)).put("cert", h.cert)
        .put("places", JSONObject(h.places as Map<*, *>))
        .put("services", JSONArray(h.services.map { s ->
            JSONObject().put("group", s.group).put("name", s.name).put("type", s.type).put("index", s.index).put("site", s.site)
                .put("ping", s.ping).put("container", s.container).put("server", s.server).put("href", s.href).put("key", s.key)
        }))

    companion object {
        /** Equipos de Home Assistant de los que solo se sabe si responden. */
        private val BASIC = setOf("ping", "service")
        val TYPES = setOf("mikrotik", "adguard", "qbittorrent", "ping", "port")
        val GROUPS = setOf("network", "devices")
        val SECTIONS = setOf("inputs", "apps", "cameras", "network", "devices")
        private val OPTIONS = mapOf(
            "font" to setOf("manrope", "inter", "lexend", "outfit", "sans"),
            "size" to setOf("small", "medium", "large"),
            "background" to setOf("mountains", "plain"),
            "theme" to setOf("dark", "light"),
        )

        fun option(name: String, value: String, current: String) = if (value in OPTIONS.getValue(name)) value else current

        fun screensJson(list: List<Screen>) = JSONArray(list.map { JSONObject().put("name", it.name).put("address", it.address).put("mac", it.mac) })

        fun settingsJson(s: Settings): JSONObject = JSONObject().put("demo", s.demo).put("font", s.font).put("size", s.size)
            .put("background", s.background).put("theme", s.theme)
            .put("hidden", JSONArray(s.hidden.toList())).put("pinned", JSONArray(s.pinned)).put("standby", s.standby).put("welcomed", s.welcomed)

        fun deviceJson(d: DeviceConfig): JSONObject = JSONObject().put("id", d.id).put("name", d.name).put("type", d.type)
            .put("address", d.address).put("user", d.user).put("every", d.every).put("group", d.group)

        fun parse(text: String, open: (String) -> String): Config {
            val root = JSONObject(text)
            val s = root.getJSONObject("settings")
            fun strings(key: String) = s.getJSONArray(key).let { a -> List(a.length()) { a.getString(it) } }
            val list = root.getJSONArray("devices")
            return Config(
                Settings(s.getBoolean("demo"), option("font", s.getString("font"), "manrope"), s.getString("size"), s.getString("background"),
                    s.getString("theme"), strings("hidden").toSet(), strings("pinned"), s.optBoolean("standby", true),
                    s.optBoolean("welcomed", true) /* quien ya usaba la app no repite el asistente */),
                List(list.length()) { i ->
                    val d = list.getJSONObject(i)
                    DeviceConfig(d.getString("id"), d.getString("name"), d.getString("type"), d.getString("address"),
                        d.getString("user"), d.getString("pass").let { if (it.isEmpty()) "" else open(it) },
                        d.getInt("every"), d.getString("group"), d.getString("cert"))
                },
                // Las versiones anteriores a la 0.5 no guardaban Homepage; las anteriores a la 0.6, Home Assistant.
                server("homepage", root.optJSONObject("homepage"), open), server("ha", root.optJSONObject("ha"), open),
                root.optJSONArray("screens")?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
                    .map { Screen(it.getString("name"), it.getString("address"), it.getString("mac")) },
                root.optJSONObject("cameras")?.run { CameraServer(getString("address"), getString("pass").let { if (it.isEmpty()) "" else open(it) }) } ?: CameraServer(),
            )
        }

        private fun server(kind: String, h: JSONObject?, open: (String) -> String): Server {
            if (h == null) return Server(kind)
            val services = h.getJSONArray("services")
            val places = h.getJSONObject("places")
            return Server(kind, h.getBoolean("on"), h.getString("address"), h.getString("pass").let { if (it.isEmpty()) "" else open(it) },
                h.getInt("every"), h.getString("cert"),
                List(services.length()) { i ->
                    val s = services.getJSONObject(i)
                    Service(s.getString("group"), s.getString("name"), s.getString("type"), s.getInt("index"), s.getBoolean("site"),
                        s.getBoolean("ping"), s.getString("container"), s.getString("server"), s.getString("href"), s.optString("key"))
                },
                places.keys().asSequence().associateWith { places.getString(it) })
        }

        /** Revisa y normaliza la dirección según el tipo de equipo. */
        fun address(type: String, raw: String): String {
            val text = raw.trim().trimEnd('/')
            fun host(h: String) = h.matches(Regex("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?"))
            when (type) {
                "ping" -> if (host(text)) return text
                "port" -> if (host(text.substringBeforeLast(':')) && text.substringAfterLast(':', "").toIntOrNull() in 1..65535) return text
                else -> {
                    val url = if ("://" in text) text else (if (type == "mikrotik") "https://" else "http://") + text
                    val uri = runCatching { URI(url) }.getOrNull()
                    if (uri?.host != null && uri.scheme in setOf("http", "https") && uri.userInfo == null && uri.query == null) return url
                }
            }
            throw Fail("bad_address")
        }
    }
}

/** Guarda la configuración y avisa cuando cambia. */
class Store(initial: Config, private val save: (Config) -> Unit) {
    @Volatile var config = initial
        private set
    @Volatile var changed: () -> Unit = {}

    @Synchronized fun update(change: (Config) -> Config) {
        val next = change(config)
        if (next == config) return
        save(next)
        config = next
        changed()
    }
}

/** La parte de la web que lee y cambia la configuración. Nunca devuelve contraseñas. */
class ConfigApi(
    private val store: Store,
    private val monitor: Monitor,
    private val client: Source,
    private val probe: (DeviceConfig) -> Reading,
) {
    private fun find(kind: String, address: String) {
        val ha = kind == "ha"
        val (_, body) = try { Probe.exchange(address, if (ha) "/manifest.json" else "/api/healthcheck", Probe.Trust("")) }
            catch (e: java.io.IOException) { throw Fail(if (ha) "ha_down" else "homepage_down") }
        if (ha && "Home Assistant" !in body) throw Fail("not_ha")
        if (!ha && "up" !in body) throw Fail("not_homepage")
    }

    private fun state(id: String) = monitor.reading(id).let { it.error ?: it.state.name.lowercase() }

    private fun serverJson(h: Server) = JSONObject().put("on", h.on).put("address", h.address).put("every", h.every).put("hasPass", h.pass.isNotEmpty())
        .put("problem", monitor.problem(h.kind)?.takeIf { h.on } ?: JSONObject.NULL).put("fallback", h.on && monitor.fallback)
        .put("services", JSONArray(h.services.map { s ->
            JSONObject().put("id", s.id).put("group", s.group).put("name", s.name).put("readable", s.readable)
                .put("place", h.place(s)).put("state", state(s.id))
                .put("twin", store.config.twins[s.id]?.let(Server::owner) ?: JSONObject.NULL).put("joined", s.id in store.config.joined)
        }))

    fun handle(route: String, form: Map<String, String>): String? {
        when (route) {
            "GET config" -> return JSONObject()
                .put("settings", Config.settingsJson(store.config.settings))
                .put("devices", JSONArray(store.config.devices.map { d ->
                    Config.deviceJson(d).put("hasPass", d.pass.isNotEmpty()).put("state", state(d.id))
                }))
                .put("cameras", JSONObject().put("address", store.config.cameras.address).put("hasPass", store.config.cameras.pass.isNotEmpty()))
                .put("homepage", serverJson(store.config.homepage)).put("ha", serverJson(store.config.ha)).toString()
            "POST settings" -> store.update { c ->
                val s = c.settings
                fun pick(name: String, now: String) = Config.option(name, form[name] ?: now, now)
                c.copy(settings = s.copy(
                    standby = form["standby"]?.let { it == "true" } ?: s.standby,
                    demo = form["demo"]?.let { it == "true" } ?: s.demo,
                    font = pick("font", s.font), size = pick("size", s.size),
                    background = pick("background", s.background), theme = pick("theme", s.theme),
                    hidden = form["hidden"]?.split(",")?.filter { it in Config.SECTIONS }?.toSet() ?: s.hidden,
                ))
            }
            "POST homepage" -> {
                val old = store.config.server(form["kind"].orEmpty())
                val address = Config.address("homepage", form["address"].orEmpty())
                val same = address == old.address
                val wanted = Server(old.kind, true, address, form["pass"].orEmpty().ifEmpty { if (same) old.pass else "" },
                    (form["every"]?.toIntOrNull() ?: 60).coerceIn(15, 3600), if (same && form["resetCert"] != "true") old.cert else "",
                    places = if (same) old.places else emptyMap())
                // Solo se guarda si el servidor respondió con su lista.
                val (services, cert) = try { client.services(wanted) } finally { monitor.rest() }
                store.update { c -> c.copy(settings = c.settings.copy(demo = false)).with(wanted.copy(services = services, cert = cert)) }
                monitor.refreshAll()
            }
            // Desde el asistente de la TV: guarda la dirección si allí hay un servidor. El token se pega después en la web.
            "POST homepage/find" -> {
                val kind = form["kind"].orEmpty()
                val address = Config.address("homepage", form["address"].orEmpty())
                find(kind, address)
                store.update { c -> if (c.server(kind).address == address) c else c.with(Server(kind, address = address)) }
            }
            "POST homepage/source" -> {
                store.update { c ->
                    val h = c.server(form["kind"].orEmpty())
                    val on = form["on"] == "true" && h.address.isNotEmpty()
                    c.copy(settings = if (on) c.settings.copy(demo = false) else c.settings).with(h.copy(on = on))
                }
                monitor.refreshAll()
            }
            "POST homepage/place" -> store.update { c ->
                val id = form["id"].orEmpty()
                val place = form["place"].orEmpty()
                val h = listOf(c.homepage, c.ha).find { h -> h.services.any { it.id == id } }
                when {
                    h == null -> c
                    // Vuelve a unir un equipo que está en los dos servidores.
                    place == "auto" -> c.with(h.copy(places = h.places - id))
                    place != "none" && place !in Config.GROUPS -> c
                    else -> c.with(h.copy(places = h.places + (id to place)))
                }
            }
            "POST cameras" -> {
                val old = store.config.cameras
                val raw = form["address"].orEmpty().trim().removePrefix("rtsp://")
                if (raw.isEmpty()) store.update { c -> c.copy(cameras = CameraServer()) }
                else {
                    val address = "rtsp://" + Config.address("port", if (":" in raw) raw else "$raw:8554")
                    // Si cambia la dirección, la clave guardada no se envía al servidor nuevo.
                    val next = CameraServer(address, form["pass"].orEmpty().ifEmpty { if (address == old.address) old.pass else "" })
                    Probe.cameras(next)
                    store.update { c -> c.copy(cameras = next) }
                }
            }
            "POST screen" -> {
                val name = form["name"].orEmpty().trim().take(40).ifEmpty { throw Fail("need_name") }
                val address = Config.address("screen", form["address"].orEmpty()).let { if (URI(it).port < 0) "$it:8787" else it }
                val screen = Screen(name, address, Power.mac(form["mac"].orEmpty()))
                store.update { c ->
                    if (c.screens.size >= 12 && c.screens.none { it.address == address }) throw Fail("too_many")
                    c.copy(screens = c.screens.filter { it.address != address } + screen)
                }
            }
            "POST screen/delete" -> store.update { c -> c.copy(screens = c.screens.filter { it.address != form["address"] }) }
            "POST pin" -> store.update { c ->
                val id = form["id"].orEmpty()
                val rest = c.settings.pinned - id
                c.copy(settings = c.settings.copy(pinned = if (form["on"] == "true" && id.length in 1..300) (rest + id).takeLast(12) else rest))
            }
            "POST device" -> {
                val device = device(form)
                // Con el primer equipo real se apagan los datos de ejemplo.
                store.update { c ->
                    val known = c.devices.any { it.id == device.id }
                    if (!known && c.devices.size >= 24) throw Fail("too_many")
                    c.copy(settings = c.settings.copy(demo = c.settings.demo && known),
                        devices = if (known) c.devices.map { if (it.id == device.id) device else it } else c.devices + device)
                }
            }
            "POST device/test" -> return probe(device(form)).let {
                JSONObject().put("state", it.state.name.lowercase()).put("error", it.error ?: JSONObject.NULL).toString()
            }
            "POST device/delete" -> store.update { c -> c.copy(devices = c.devices.filter { it.id != form["id"] }) }
            "POST device/move" -> store.update { c ->
                val from = c.devices.indexOfFirst { it.id == form["id"] }
                val to = from + if (form["up"] == "true") -1 else 1
                if (from < 0 || to !in c.devices.indices) c
                else c.copy(devices = c.devices.toMutableList().apply { add(to, removeAt(from)) })
            }
            else -> return null
        }
        return """{"ok":true}"""
    }

    private fun device(form: Map<String, String>): DeviceConfig {
        val old = store.config.devices.find { it.id == form["id"] }
        val type = form["type"].orEmpty()
        if (type !in Config.TYPES) throw Fail("bad_address")
        val address = Config.address(type, form["address"].orEmpty())
        val user = form["user"].orEmpty().trim()
        val name = form["name"].orEmpty().trim().take(40).ifEmpty { throw Fail("need_name") }
        val same = old != null && old.address == address && old.type == type
        // Si cambia la dirección, la contraseña guardada no se envía al equipo nuevo.
        val pass = form["pass"].orEmpty().ifEmpty { if (same && user == old!!.user) old.pass else "" }
        return DeviceConfig(
            old?.id ?: UUID.randomUUID().toString(), name, type, address, user, pass,
            (form["every"]?.toIntOrNull() ?: 30).coerceIn(5, 3600),
            form["group"]?.takeIf { it in Config.GROUPS } ?: "network",
            if (same && form["resetCert"] != "true") old!!.cert else "",
        )
    }
}
