// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor

/** Lo que la web puede pedirle al equipo. */
interface Backend {
    val access: Access
    /** Rutas que puede usar quien solo tiene el PIN. Las demás exigen ser administrador. */
    val open: Set<String>
    fun file(name: String): ByteArray
    /** Responde en JSON a rutas como "GET status"; null si la ruta no existe. */
    fun handle(route: String, form: Map<String, String>): String?
}

/** Servidor HTTP pequeño para la red local. Todo, salvo la página y el ingreso, exige un token. */
class WebServer(private val backend: Backend) {
    private val pool = Executors.newFixedThreadPool(8) as ThreadPoolExecutor
    private var server: ServerSocket? = null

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
                val (code, type, body) = try { route(request) } catch (e: Exception) { failure(e) }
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
        // Un nombre de dominio que apunte a la TV sería otra web intentando usarla (DNS rebinding).
        if (!LOCAL_HOST.matches(r.headers["host"].orEmpty())) return error(403, "not_found")
        if (r.method == "GET" && PAGE.matches(r.path)) return Triple(200, "text/html", backend.file("index.html"))
        FILES[r.path]?.let { type -> if (r.method == "GET") return Triple(200, type, backend.file(r.path.drop(1))) }
        val access = backend.access
        if (r.method == "POST" && r.path == "/api/login") return token(access.login(r.form["pin"].orEmpty()))
        if (!r.path.startsWith("/api/")) return error(404, "not_found")
        val token = r.headers["x-token"]
        if (token == null || !access.knows(token)) return error(401, "need_pin")
        val admin = access.isAdmin(token)
        val route = "${r.method} ${r.path.removePrefix("/api/")}"
        when (route) {
            "GET session" -> return json("""{"admin":$admin,"configured":${access.configured},"user":${quote(if (admin) access.user else "")}}""")
            "POST logout" -> { access.logout(token); return json("""{"ok":true}""") }
            "POST admin" -> return token(access.promote(token, r.form["user"].orEmpty(), r.form["password"].orEmpty()))
        }
        if (!admin && route !in backend.open) return error(403, "need_admin")
        when (route) {
            "POST admin/password" -> access.change(r.form["user"].orEmpty(), r.form["password"].orEmpty(), token)
            "POST admin/pin" -> access.renewPin(token)
            else -> return backend.handle(route, r.form)?.let(::json) ?: error(404, "not_found")
        }
        return json("""{"ok":true}""")
    }

    private fun token(value: String) = json("""{"token":"$value"}""")

    private fun failure(e: Exception): Triple<Int, String, ByteArray> {
        val code = (e as? Fail)?.code ?: "unknown"
        return error(when (code) { "locked" -> 429; "wrong_pin", "wrong_password" -> 403; else -> 500 }, code)
    }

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
        if (size !in 0..16384) return null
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
        /** La página, sola o con el PIN que trae el QR. */
        private val PAGE = Regex("""/([PC]\d{6})?""")
        private val FILES = mapOf("/manrope.ttf" to "font/ttf", "/icon.png" to "image/png", "/manifest.json" to "application/manifest+json")
        private val LOCAL_HOST = Regex("""(localhost|\d{1,3}(\.\d{1,3}){3})(:\d+)?""")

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
