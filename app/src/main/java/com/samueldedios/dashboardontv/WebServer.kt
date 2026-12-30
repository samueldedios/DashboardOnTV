// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor

/** Lo que la web puede pedirle al equipo. Las funciones devuelven JSON. */
interface Backend {
    val pin: String
    fun page(): ByteArray
    fun status(): String
    fun apps(): String
    fun launch(id: String)
    fun key(name: String, phase: String)
    fun startPairing()
    fun finishPairing(code: String)
}

/** Servidor HTTP pequeño para la red local. Todo, salvo la página y el ingreso, exige un token. */
class WebServer(private val backend: Backend, tokens: Set<String>, private val saveTokens: (Set<String>) -> Unit) {
    private val tokens = LinkedHashSet(tokens)
    private val pool = Executors.newFixedThreadPool(8) as ThreadPoolExecutor
    private var server: ServerSocket? = null
    private var failures = 0
    private var blockedUntil = 0L

    val port get() = server?.localPort ?: 0

    fun start(ports: Iterable<Int>) {
        val socket = ports.firstNotNullOf { runCatching { ServerSocket(it) }.getOrNull() }
        server = socket
        Thread({
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (e: IOException) { break }
                try { pool.execute { serve(client) } } catch (e: RejectedExecutionException) { client.close() }
            }
        }, "web").start()
    }

    fun stop() { server?.close(); pool.shutdownNow() }

    private class Request(val method: String, val path: String, val headers: Map<String, String>, val form: Map<String, String>)

    private fun serve(client: Socket) {
        try {
            client.use {
                it.soTimeout = 5_000
                val request = read(BufferedInputStream(it.getInputStream())) ?: return
                val (code, type, body) = try { route(request) } catch (e: Exception) { error(500, (e as? Fail)?.code ?: "unknown") }
                it.getOutputStream().apply {
                    write(("HTTP/1.1 $code X\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
                        "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n" +
                        "Connection: close\r\n\r\n").toByteArray())
                    write(body)
                    flush()
                }
            }
        } catch (e: IOException) {
            // El navegador cerró la conexión.
        }
    }

    private fun route(r: Request): Triple<Int, String, ByteArray> {
        if (r.method == "GET" && r.path == "/") return Triple(200, "text/html", backend.page())
        if (r.method == "POST" && r.path == "/api/login") return login(r.form["pin"].orEmpty())
        if (!r.path.startsWith("/api/")) return error(404, "not_found")
        val token = r.headers["x-token"]
        if (token == null || synchronized(tokens) { token !in tokens }) return error(401, "need_pin")
        return when ("${r.method} ${r.path}") {
            "GET /api/status" -> json(backend.status())
            "GET /api/apps" -> json(backend.apps())
            "POST /api/launch" -> done { backend.launch(r.form["id"].orEmpty()) }
            "POST /api/key" -> done { backend.key(r.form["key"].orEmpty(), r.form["phase"].orEmpty()) }
            "POST /api/pair" -> done { backend.startPairing() }
            "POST /api/pair/finish" -> done { backend.finishPairing(r.form["code"].orEmpty().trim()) }
            else -> error(404, "not_found")
        }
    }

    @Synchronized private fun login(pin: String): Triple<Int, String, ByteArray> {
        val now = System.nanoTime() / 1_000_000
        if (failures >= 5 && now < blockedUntil) return error(429, "locked")
        if (!MessageDigest.isEqual(pin.toByteArray(), backend.pin.toByteArray())) {
            failures++
            if (failures >= 5) blockedUntil = now + 60_000
            return error(403, "wrong_pin")
        }
        failures = 0
        val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        synchronized(tokens) {
            tokens += token
            while (tokens.size > 20) tokens.remove(tokens.first())
            saveTokens(tokens.toSet())
        }
        return json("""{"token":"$token"}""")
    }

    private fun done(action: () -> Unit): Triple<Int, String, ByteArray> { action(); return json("""{"ok":true}""") }
    private fun json(body: String) = Triple(200, "application/json", body.toByteArray())
    private fun error(code: Int, reason: String) = Triple(code, "application/json", """{"error":${quote(reason)}}""".toByteArray())

    private fun read(input: InputStream): Request? {
        val first = line(input)?.split(" ") ?: return null
        if (first.size < 2) return null
        val headers = HashMap<String, String>()
        while (true) {
            val line = line(input) ?: return null
            if (line.isEmpty()) break
            if (headers.size > 60) return null
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
        }
        val size = headers["content-length"]?.toIntOrNull() ?: 0
        if (size !in 0..4096) return null
        val body = ByteArray(size)
        var read = 0
        while (read < size) { val n = input.read(body, read, size - read); if (n < 0) return null; read += n }
        val form = String(body).split("&").filter { "=" in it }.associate {
            URLDecoder.decode(it.substringBefore("="), "UTF-8") to URLDecoder.decode(it.substringAfter("="), "UTF-8")
        }
        return Request(first[0], first[1].substringBefore("?"), headers, form)
    }

    private fun line(input: InputStream): String? {
        val text = StringBuilder()
        while (text.length < 8192) {
            when (val c = input.read()) {
                -1 -> return null
                '\n'.code -> return text.toString().trimEnd('\r')
                else -> text.append(c.toChar())
            }
        }
        return null
    }

    companion object {
        fun quote(text: String) = buildString {
            append('"')
            for (c in text) when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c < ' ' -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
            append('"')
        }
    }
}
