// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.text.NumberFormat
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import org.json.JSONArray
import org.json.JSONObject

/** Consulta un equipo una vez. */
object Probe {
    fun run(d: DeviceConfig): Reading = try {
        when (d.type) {
            "mikrotik" -> mikrotik(d)
            "adguard" -> adguard(d)
            "qbittorrent" -> qbittorrent(d)
            "ping" -> ping(d.address)
            else -> port(d.address)
        }
    } catch (e: Fail) {
        Reading(State.ERROR, error = e.code)
    } catch (e: IOException) {
        if (certChanged(e)) Reading(State.ERROR, error = "cert_changed") else Reading(State.DOWN)
    } catch (e: org.json.JSONException) {
        Reading(State.ERROR, error = "bad_answer")
    }

    /** La causa distingue un certificado cambiado de un equipo apagado. */
    fun certChanged(e: IOException) = generateSequence<Throwable>(e) { it.cause }.take(8).any { it is ChangedCertificate }

    /** Pregunta al servidor de video si acepta la clave, sin abrir las cámaras. */
    fun cameras(server: CameraServer) {
        val uri = java.net.URI(server.address)
        val answer = try {
            java.net.Socket().use { s ->
                s.connect(java.net.InetSocketAddress(uri.host, uri.port), 4_000)
                s.soTimeout = 4_000
                val key = base64("tv:${server.pass}".toByteArray())
                s.getOutputStream().write("OPTIONS ${server.address}/mosaico RTSP/1.0\r\nCSeq: 1\r\nAuthorization: Basic $key\r\n\r\n".toByteArray())
                s.getInputStream().bufferedReader().readLine().orEmpty()
            }
        } catch (e: java.io.IOException) { throw Fail("camera_down") }
        if (!answer.startsWith("RTSP/")) throw Fail("camera_down")
        if (" 401" in answer) throw Fail("camera_login")
    }

    /** Desde un millón se abrevia: en la tarjeta no caben tantas cifras. */
    fun count(value: Long): String = if (value < 1_000_000) NumberFormat.getIntegerInstance().format(value)
        else NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(value / 1e6) + " M"

    private fun mikrotik(d: DeviceConfig): Reading {
        val trust = Trust(d.cert)
        val system = get(d, "/rest/system/resource", trust)
        // Un router sin servidor DHCP, o un usuario sin ese permiso, igual muestra lo demás.
        val leases = try { get(d, "/rest/ip/dhcp-server/lease?.proplist=address", trust) } catch (e: IOException) { null }
        return Reading(State.OK, mikrotikMetrics(system, leases), cert = trust.accepted)
    }

    fun mikrotikMetrics(system: String, leases: String?): List<Metric> {
        val r = JSONObject(system)
        // RouterOS entrega los números como texto.
        val total = r.getString("total-memory").toLong()
        val used = if (total > 0) 100 - r.getString("free-memory").toLong() * 100 / total else 0
        val count = leases?.let { try { JSONArray(it).length() } catch (e: org.json.JSONException) { null } }
        return listOfNotNull(
            Metric("uptime", uptime(r.getString("uptime"))),
            Metric("cpu", r.getString("cpu-load") + " %"),
            Metric("memory", "$used %"),
            count?.let { Metric("leases", it.toString()) },
        )
    }

    private fun adguard(d: DeviceConfig): Reading {
        val trust = Trust(d.cert)
        return Reading(State.OK, adguardMetrics(get(d, "/control/stats", trust)), cert = trust.accepted)
    }

    fun adguardMetrics(stats: String): List<Metric> {
        val r = JSONObject(stats)
        return listOf(
            Metric("queries", count(r.getLong("num_dns_queries"))),
            Metric("blocked", count(r.getLong("num_blocked_filtering"))),
            Metric("latency", "${Math.round(r.getDouble("avg_processing_time") * 1000)} ms"),
        )
    }

    private fun qbittorrent(d: DeviceConfig): Reading {
        val trust = Trust(d.cert)
        var cookie = ""
        if (d.user.isNotEmpty()) {
            val form = "username=" + URLEncoder.encode(d.user, "UTF-8") + "&password=" + URLEncoder.encode(d.pass, "UTF-8")
            request(d.copy(user = ""), "/api/v2/auth/login", trust, form = form) { c ->
                cookie = cookies(c)
            }
            if (cookie.isEmpty()) throw Fail("bad_login")
        }
        return Reading(State.OK, torrentMetrics(request(d.copy(user = ""), "/api/v2/torrents/info", trust, cookie)), cert = trust.accepted)
    }

    fun torrentMetrics(torrents: String): List<Metric> {
        val list = JSONArray(torrents)
        fun sum(key: String) = (0 until list.length()).sumOf { list.getJSONObject(it).getLong(key) }
        return listOf(Metric("torrents", list.length().toString()), Metric("download", speed(sum("dlspeed"))), Metric("upload", speed(sum("upspeed"))))
    }

    fun speed(bytes: Long) = if (bytes < 1_000_000) "${bytes / 1000} kB/s" else "${bytes / 1_000_000} MB/s"

    private fun ping(host: String): Reading {
        val process = ProcessBuilder("ping", "-c", "1", "-W", "2", host).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().use { it.readText() }
        val time = Regex("time[=<]([0-9.]+)").find(out)?.groupValues?.get(1)?.toDoubleOrNull()
        return if (process.waitFor() == 0 && time != null) Reading(State.OK, listOf(Metric("latency", "${Math.round(time)} ms"))) else Reading(State.DOWN)
    }

    fun port(address: String): Reading = Socket().use {
        val start = System.nanoTime()
        it.connect(InetSocketAddress(address.substringBeforeLast(':'), address.substringAfterLast(':').toInt()), 3000)
        Reading(State.OK, listOf(Metric("latency", "${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)} ms")))
    }

    /** "1w2d3h4m5s" se resume en sus dos unidades mayores. */
    fun uptime(text: String) = Regex("\\d+[wdhms]").findAll(text).take(2).joinToString(" ") { it.value }.ifEmpty { text }

    private fun get(d: DeviceConfig, path: String, trust: Trust) = request(d, path, trust)

    private fun request(d: DeviceConfig, path: String, trust: Trust, cookie: String = "", form: String? = null, done: (HttpURLConnection) -> Unit = {}): String {
        val login = if (d.user.isEmpty()) "" else "Basic " + base64("${d.user}:${d.pass}".toByteArray())
        val (code, body) = exchange(d.address, path, trust, login, cookie, form, done = done)
        return when (code) {
            200, 204 -> body
            401, 403 -> throw Fail("bad_login")
            else -> throw Fail("bad_answer")
        }
    }

    fun cookies(c: HttpURLConnection) =
        c.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }.flatMap { it.value }.joinToString("; ") { it.substringBefore(';') }

    /** El equipo no aceptó la conexión, a diferencia de aceptarla y no contestar. */
    class Unreachable(cause: IOException) : IOException(cause)

    /** Una petición. Con [reuse], la conexión queda abierta para la siguiente. */
    fun exchange(
        address: String, path: String, trust: Trust, login: String = "", cookie: String = "", form: String? = null,
        reuse: Boolean = false, done: (HttpURLConnection) -> Unit = {},
    ): Pair<Int, String> {
        val c = URL(address + path).openConnection() as HttpURLConnection
        var complete = false
        try {
            c.connectTimeout = 4000
            c.readTimeout = if (reuse) 15000 else 6000
            c.instanceFollowRedirects = false // no reenviar la contraseña a otra dirección
            c.useCaches = false
            if (login.isNotEmpty()) c.setRequestProperty("Authorization", login)
            if (c is HttpsURLConnection) {
                c.sslSocketFactory = trust.factory
                val normal = c.hostnameVerifier
                // Un certificado propio se reconoce por su huella; el nombre no aporta nada.
                c.hostnameVerifier = javax.net.ssl.HostnameVerifier { host, session -> trust.accepted.isNotEmpty() || normal.verify(host, session) }
            }
            c.setRequestProperty("Referer", address) // qBittorrent lo exige
            if (cookie.isNotEmpty()) c.setRequestProperty("Cookie", cookie)
            if (form != null) c.doOutput = true
            try { c.connect() } catch (e: IOException) { throw Unreachable(e) }
            if (form != null) c.outputStream.use { it.write(form.toByteArray()) }
            val code = c.responseCode
            done(c)
            val body = (if (code < 400) c.inputStream else c.errorStream)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > 4_000_000) throw Fail("bad_answer")
                }
                out.toString("UTF-8")
            }.orEmpty()
            complete = true
            return code to body
        } finally { if (!reuse || !complete) c.disconnect() }
    }

    fun base64(data: ByteArray): String {
        val abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        return data.toList().chunked(3).joinToString("") { b ->
            val n = (b[0].toInt() and 255 shl 16) or ((b.getOrElse(1) { 0 }.toInt() and 255) shl 8) or (b.getOrElse(2) { 0 }.toInt() and 255)
            (0..3).joinToString("") { if (it > b.size) "=" else abc[n shr (18 - 6 * it) and 63].toString() }
        }
    }

    private class ChangedCertificate : CertificateException("certificado distinto")

    /** Acepta certificados públicos. Uno propio se acepta la primera vez y después debe ser siempre el mismo. */
    @Suppress("CustomX509TrustManager")
    class Trust(val expected: String) : X509TrustManager {
        @Volatile var accepted = ""
            private set
        val factory: SSLSocketFactory by lazy { SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@Trust), null) }.socketFactory }
        private val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first()

        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
            if (expected.isEmpty()) try { system.checkServerTrusted(chain, type); return } catch (e: CertificateException) {}
            val print = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).joinToString("") { "%02x".format(it) }
            if (expected.isNotEmpty() && expected != print) throw ChangedCertificate()
            accepted = print
        }
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = system.checkClientTrusted(chain, type)
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }
}
