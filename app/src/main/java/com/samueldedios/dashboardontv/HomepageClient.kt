// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Un servidor que ya tiene los datos. La pantalla y la web solo conocen esto, así que puede cambiarse por otro. */
interface Source {
    fun services(h: Server): Pair<List<Service>, String>
    fun read(h: Server, s: Service): Reading
    /** Avisa que llegó un dato nuevo de un servicio; null si cambió todo. Solo lo usan los servidores que avisan. */
    var pushed: (String?) -> Unit
    /** Suelta la conexión mientras el panel no está en pantalla. */
    fun close()
}

/** Deriva cada pedido al servidor que eligió el usuario. */
class Sources(private val homepage: Source = HomepageClient(), private val ha: Source = HomeAssistantClient()) : Source {
    private fun of(h: Server) = if (h.kind == "ha") ha else homepage
    override fun services(h: Server) = of(h).services(h)
    override fun read(h: Server, s: Service) = of(h).read(h, s)
    override var pushed: (String?) -> Unit = {}
        set(value) { field = value; homepage.pushed = value; ha.pushed = value }
    override fun close() { homepage.close(); ha.close() }
}

/**
 * Pide los datos al Homepage del usuario (gethomepage.dev), que consulta los equipos y guarda sus claves.
 * Así la TV hace pocas peticiones pequeñas a un solo servidor.
 */
class HomepageClient : Source {
    override var pushed: (String?) -> Unit = {}
    private var trust = Probe.Trust("")
    private var trustOwner = ""
    @Volatile private var cookie = ""
    private var cookieOwner = ""

    /** Los servicios configurados y la huella del certificado, si es propio. */
    override fun services(h: Server): Pair<List<Service>, String> {
        val (code, body) = try { get(h, "/api/services") } catch (e: Fail) { throw if (e.code == "down") Fail("homepage_down") else e }
        if (code != 200) throw Fail("not_homepage")
        val found = mutableListOf<Service>()
        fun walk(groups: JSONArray) {
            for (i in 0 until groups.length()) {
                val group = groups.getJSONObject(i)
                val list = group.optJSONArray("services") ?: JSONArray()
                for (j in 0 until list.length()) found += service(group.getString("name"), list.getJSONObject(j))
                group.optJSONArray("groups")?.let(::walk)
            }
        }
        try { walk(JSONArray(body)) } catch (e: JSONException) { throw Fail("not_homepage") }
        return found.distinctBy { it.id }.take(60) to trustFor(h).accepted.ifEmpty { h.cert }
    }

    override fun close() = Unit

    private fun service(group: String, s: JSONObject): Service {
        val list = s.optJSONArray("widgets") ?: JSONArray()
        val widgets = List(list.length()) { list.getJSONObject(it) }
        val widget = widgets.find { it.optString("type") in ENDPOINTS } ?: widgets.firstOrNull()
        return Service(
            group, s.getString("name"), widget?.optString("type").orEmpty(), widget?.optInt("index") ?: 0,
            s.text("siteMonitor").isNotEmpty(), s.text("ping").isNotEmpty(), s.text("container"), s.text("server"), s.text("href"),
        )
    }

    private fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)

    override fun read(h: Server, s: Service): Reading = try {
        when {
            s.type == "mikrotik" -> {
                val system = widget(h, s, "system")
                val leases = try { widget(h, s, "leases") } catch (e: Fail) { if (e.code in Server.ERRORS) throw e else null }
                Reading(State.OK, Probe.mikrotikMetrics(system, leases))
            }
            s.type == "adguard" -> Reading(State.OK, Probe.adguardMetrics(widget(h, s, "stats")))
            s.type == "qbittorrent" -> Reading(State.OK, Probe.torrentMetrics(widget(h, s, "torrents")))
            s.site -> {
                val (code, body) = get(h, "/api/siteMonitor?" + query("groupName" to s.group, "serviceName" to s.name))
                val r = JSONObject(body)
                // El mismo criterio que usa Homepage: 401 y 403 también indican que el equipo está vivo.
                if (code == 200 && r.getInt("status") <= 403) latency(r.getDouble("latency")) else Reading(State.DOWN)
            }
            s.ping -> {
                val (code, body) = get(h, "/api/ping?" + query("groupName" to s.group, "serviceName" to s.name))
                val r = JSONObject(body)
                if (code == 200 && r.getBoolean("alive")) latency(r.optDouble("time", 0.0)) else Reading(State.DOWN)
            }
            s.container.isNotEmpty() -> container(h, s)
            else -> direct(s.href)
        }
    } catch (e: Fail) {
        if (e.code == "down") Reading(State.DOWN) else Reading(State.ERROR, error = e.code)
    } catch (e: JSONException) {
        Reading(State.ERROR, error = "bad_answer")
    }

    private fun latency(ms: Double) = Reading(State.OK, listOf(Metric("latency", "${Math.round(ms)} ms")))

    private fun widget(h: Server, s: Service, endpoint: String): String {
        val (code, body) = get(h, "/api/services/proxy?" + query("group" to s.group, "service" to s.name, "index" to s.index.toString(), "endpoint" to endpoint))
        return when {
            code == 200 -> body
            // Homepage traslada el error de red que tuvo al llamar al equipo.
            UNREACHABLE.containsMatchIn(body) -> throw Fail("down")
            code == 401 || code == 403 -> throw Fail("bad_login")
            else -> throw Fail("bad_answer")
        }
    }

    private fun container(h: Server, s: Service): Reading {
        var (code, body) = get(h, "/api/docker/statuses?" + query("server" to s.server))
        val status = if (code == 404) {
            // Homepage 1.x tiene una ruta por contenedor.
            val old = get(h, "/api/docker/status/${encode(s.container)}/${encode(s.server)}")
            code = old.first
            JSONObject(old.second)
        } else JSONObject(body).optJSONObject("statuses")?.optJSONObject(s.container)
        if (code >= 500) return Reading(State.ERROR, error = "bad_answer")
        val up = status != null && status.optString("status").contains("running") && status.optString("health") != "unhealthy"
        return Reading(if (up) State.OK else State.DOWN)
    }

    /** Homepage no vigila este servicio, solo tiene su enlace: la TV comprueba si su puerto responde. */
    private fun direct(href: String): Reading {
        val uri = runCatching { URI(href) }.getOrNull()
        val host = uri?.host ?: return Reading(State.ERROR, error = "bad_answer")
        val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 80
        return try { Probe.port("$host:$port") } catch (e: IOException) { Reading(State.DOWN) }
    }

    private fun get(h: Server, path: String): Pair<Int, String> {
        var answer = call(h, path)
        if (needsLogin(answer) && h.pass.isNotEmpty()) {
            login(h)
            answer = call(h, path)
        }
        if (needsLogin(answer)) throw Fail("homepage_login")
        if (answer.first == 400 && "Host validation" in answer.second) throw Fail("homepage_host")
        return answer
    }

    /** Un 401 propio de Homepage trae un texto; el de un equipo trae un objeto. */
    private fun needsLogin(answer: Pair<Int, String>) =
        answer.first in 300..399 || answer.first == 401 && "\"error\":\"Unauthorized\"" in answer.second

    /** Entra con la contraseña de Homepage 2.x. El acceso con OIDC no admite aplicaciones. */
    @Synchronized private fun login(h: Server) {
        cookie = ""
        val (_, page) = call(h, "/api/auth/csrf", keepCookies = true)
        val csrf = try { JSONObject(page).getString("csrfToken") } catch (e: JSONException) { throw Fail("homepage_login") }
        val (code, _) = call(h, "/api/auth/callback/credentials", query("csrfToken" to csrf, "password" to h.pass, "json" to "true"), true)
        if (code != 200) { cookie = ""; throw Fail("homepage_login") }
    }

    private fun call(h: Server, path: String, form: String? = null, keepCookies: Boolean = false): Pair<Int, String> {
        if (cookieOwner != h.address) { cookieOwner = h.address; cookie = "" }
        return try {
            Probe.exchange(h.address, path, trustFor(h), cookie = cookie, form = form, reuse = true) { c ->
                val sent = Probe.cookies(c)
                if (keepCookies && sent.isNotEmpty()) cookie = listOf(cookie, sent).filter { it.isNotEmpty() }.joinToString("; ")
            }
        } catch (e: IOException) {
            // Si aceptó la conexión y luego no contesta, Homepage está vivo y lo que tarda es el equipo.
            throw Fail(if (Probe.certChanged(e)) "homepage_cert" else if (e is java.net.SocketTimeoutException) "down" else "homepage_down")
        }
    }

    @Synchronized private fun trustFor(h: Server): Probe.Trust {
        if (trust.expected != h.cert || trustOwner != h.address) { trust = Probe.Trust(h.cert); trustOwner = h.address }
        return trust
    }

    private fun query(vararg fields: Pair<String, String>) = fields.joinToString("&") { "${it.first}=${encode(it.second)}" }
    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    companion object {
        /** Widgets de Homepage cuyas medidas sabemos leer. */
        val ENDPOINTS = setOf("mikrotik", "adguard", "qbittorrent")
        private val UNREACHABLE = Regex("ECONN|ETIMEDOUT|EHOSTUNREACH|ENETUNREACH|ENOTFOUND|EAI_AGAIN|UND_ERR_CONNECT")
    }
}
