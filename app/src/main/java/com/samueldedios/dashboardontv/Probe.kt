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
        // La causa distingue un certificado cambiado de un equipo apagado.
        val fail = generateSequence<Throwable>(e) { it.cause }.take(8).any { it is ChangedCertificate }
        if (fail) Reading(State.ERROR, error = "cert_changed") else Reading(State.DOWN)
    } catch (e: org.json.JSONException) {
        Reading(State.ERROR, error = "bad_answer")
    }

    fun count(value: Long): String = NumberFormat.getIntegerInstance().format(value)

    private fun mikrotik(d: DeviceConfig): Reading {
        val trust = Trust(d.cert)
        val r = JSONObject(get(d, "/rest/system/resource", trust))
        // RouterOS entrega los números como texto.
        val total = r.getString("total-memory").toLong()
        val used = if (total > 0) 100 - r.getString("free-memory").toLong() * 100 / total else 0
        val metrics = mutableListOf(
            Metric("uptime", uptime(r.getString("uptime"))),
            Metric("cpu", r.getString("cpu-load") + " %"),
            Metric("memory", "$used %"),
        )
        // Un router sin servidor DHCP, o un usuario sin ese permiso, igual muestra lo demás.
        try { metrics += Metric("leases", JSONArray(get(d, "/rest/ip/dhcp-server/lease?.proplist=address", trust)).length().toString()) }
        catch (e: IOException) {} catch (e: org.json.JSONException) {}
        return Reading(State.OK, metrics, cert = trust.accepted)
    }

    private fun adguard(d: DeviceConfig): Reading {
        val trust = Trust(d.cert)
        val r = JSONObject(get(d, "/control/stats", trust))
        return Reading(State.OK, listOf(
            Metric("queries", count(r.getLong("num_dns_queries"))),
            Metric("blocked", count(r.getLong("num_blocked_filtering"))),
            Metric("latency", "${Math.round(r.getDouble("avg_processing_time") * 1000)} ms"),
        ), cert = trust.accepted)
    }

    private fun qbittorrent(d: DeviceConfig): Reading {
        val trust = Trust(d.cert)
        var cookie = ""
        if (d.user.isNotEmpty()) {
            val form = "username=" + URLEncoder.encode(d.user, "UTF-8") + "&password=" + URLEncoder.encode(d.pass, "UTF-8")
            request(d.copy(user = ""), "/api/v2/auth/login", trust, form = form) { c ->
                cookie = c.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }.flatMap { it.value }.joinToString("; ") { it.substringBefore(';') }
            }
            if (cookie.isEmpty()) throw Fail("bad_login")
        }
        val list = JSONArray(request(d.copy(user = ""), "/api/v2/torrents/info", trust, cookie))
        val torrents = List(list.length()) { list.getJSONObject(it) }
        return Reading(State.OK, listOf(
            Metric("torrents", torrents.size.toString()),
            Metric("download", speed(torrents.sumOf { it.getLong("dlspeed") })),
            Metric("upload", speed(torrents.sumOf { it.getLong("upspeed") })),
        ), cert = trust.accepted)
    }

    fun speed(bytes: Long) = if (bytes < 1_000_000) "${bytes / 1000} kB/s" else "${bytes / 1_000_000} MB/s"

    private fun ping(host: String): Reading {
        val process = ProcessBuilder("ping", "-c", "1", "-W", "2", host).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().use { it.readText() }
        val time = Regex("time[=<]([0-9.]+)").find(out)?.groupValues?.get(1)?.toDoubleOrNull()
        return if (process.waitFor() == 0 && time != null) Reading(State.OK, listOf(Metric("latency", "${Math.round(time)} ms"))) else Reading(State.DOWN)
    }

    private fun port(address: String): Reading = Socket().use {
        val start = System.nanoTime()
        it.connect(InetSocketAddress(address.substringBeforeLast(':'), address.substringAfterLast(':').toInt()), 3000)
        Reading(State.OK, listOf(Metric("latency", "${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)} ms")))
    }

    /** "1w2d3h4m5s" se resume en sus dos unidades mayores. */
    fun uptime(text: String) = Regex("\\d+[wdhms]").findAll(text).take(2).joinToString(" ") { it.value }.ifEmpty { text }

    private fun get(d: DeviceConfig, path: String, trust: Trust) = request(d, path, trust)

    private fun request(d: DeviceConfig, path: String, trust: Trust, cookie: String = "", form: String? = null, done: (HttpURLConnection) -> Unit = {}): String {
        val c = URL(d.address + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 4000
            c.readTimeout = 6000
            c.instanceFollowRedirects = false // no reenviar la contraseña a otra dirección
            c.useCaches = false
            if (d.user.isNotEmpty()) c.setRequestProperty("Authorization", "Basic " + base64("${d.user}:${d.pass}".toByteArray()))
            if (c is HttpsURLConnection) {
                c.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
                val normal = c.hostnameVerifier
                // Un certificado propio se reconoce por su huella; el nombre no aporta nada.
                c.hostnameVerifier = javax.net.ssl.HostnameVerifier { host, session -> trust.accepted.isNotEmpty() || normal.verify(host, session) }
            }
            c.setRequestProperty("Referer", d.address) // qBittorrent lo exige
            if (cookie.isNotEmpty()) c.setRequestProperty("Cookie", cookie)
            if (form != null) { c.doOutput = true; c.outputStream.use { it.write(form.toByteArray()) } }
            val code = c.responseCode
            done(c)
            when (code) {
                204 -> return ""
                200 -> return c.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > 4_000_000) throw Fail("bad_answer")
                    }
                    out.toString("UTF-8")
                }
                401, 403 -> throw Fail("bad_login")
                else -> throw Fail("bad_answer")
            }
        } finally { c.disconnect() }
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
    private class Trust(private val expected: String) : X509TrustManager {
        var accepted = ""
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
