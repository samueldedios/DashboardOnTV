// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.net.URI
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
)

data class Config(val settings: Settings = Settings(), val devices: List<DeviceConfig> = emptyList()) {
    /** [seal] cifra la contraseña antes de guardarla. */
    fun toJson(seal: (String) -> String): String = JSONObject()
        .put("settings", settingsJson(settings))
        .put("devices", JSONArray(devices.map { d ->
            deviceJson(d).put("pass", if (d.pass.isEmpty()) "" else seal(d.pass)).put("cert", d.cert)
        })).toString()

    companion object {
        val TYPES = setOf("mikrotik", "adguard", "qbittorrent", "ping", "port")
        val GROUPS = setOf("network", "devices")
        val SECTIONS = setOf("inputs", "apps", "network", "devices")
        private val OPTIONS = mapOf(
            "font" to setOf("manrope", "sans", "condensed", "serif", "mono"),
            "size" to setOf("small", "medium", "large"),
            "background" to setOf("mountains", "plain"),
            "theme" to setOf("dark", "light"),
        )

        fun option(name: String, value: String, current: String) = if (value in OPTIONS.getValue(name)) value else current

        fun settingsJson(s: Settings): JSONObject = JSONObject().put("demo", s.demo).put("font", s.font).put("size", s.size)
            .put("background", s.background).put("theme", s.theme)
            .put("hidden", JSONArray(s.hidden.toList())).put("pinned", JSONArray(s.pinned))

        fun deviceJson(d: DeviceConfig): JSONObject = JSONObject().put("id", d.id).put("name", d.name).put("type", d.type)
            .put("address", d.address).put("user", d.user).put("every", d.every).put("group", d.group)

        fun parse(text: String, open: (String) -> String): Config {
            val root = JSONObject(text)
            val s = root.getJSONObject("settings")
            fun strings(key: String) = s.getJSONArray(key).let { a -> List(a.length()) { a.getString(it) } }
            val list = root.getJSONArray("devices")
            return Config(
                Settings(s.getBoolean("demo"), s.getString("font"), s.getString("size"), s.getString("background"),
                    s.getString("theme"), strings("hidden").toSet(), strings("pinned")),
                List(list.length()) { i ->
                    val d = list.getJSONObject(i)
                    DeviceConfig(d.getString("id"), d.getString("name"), d.getString("type"), d.getString("address"),
                        d.getString("user"), d.getString("pass").let { if (it.isEmpty()) "" else open(it) },
                        d.getInt("every"), d.getString("group"), d.getString("cert"))
                },
            )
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
class ConfigApi(private val store: Store, private val monitor: Monitor, private val probe: (DeviceConfig) -> Reading) {
    fun handle(route: String, form: Map<String, String>): String? {
        when (route) {
            "GET config" -> return JSONObject()
                .put("settings", Config.settingsJson(store.config.settings))
                .put("devices", JSONArray(store.config.devices.map { d ->
                    Config.deviceJson(d).put("hasPass", d.pass.isNotEmpty()).put("state", monitor.reading(d.id).let { it.error ?: it.state.name.lowercase() })
                })).toString()
            "POST settings" -> store.update { c ->
                val s = c.settings
                fun pick(name: String, now: String) = Config.option(name, form[name] ?: now, now)
                c.copy(settings = s.copy(
                    demo = form["demo"]?.let { it == "true" } ?: s.demo,
                    font = pick("font", s.font), size = pick("size", s.size),
                    background = pick("background", s.background), theme = pick("theme", s.theme),
                    hidden = form["hidden"]?.split(",")?.filter { it in Config.SECTIONS }?.toSet() ?: s.hidden,
                ))
            }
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
