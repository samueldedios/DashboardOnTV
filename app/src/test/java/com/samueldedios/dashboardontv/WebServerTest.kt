// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.net.HttpURLConnection
import java.net.URL
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebServerTest {
    private val calls = mutableListOf<String>()
    private val backend = object : Backend {
        override val pin = "123456"
        override fun page() = "<html>".toByteArray()
        override fun status() = "{}"
        override fun apps() = "[]"
        override fun launch(id: String) { calls += "launch $id" }
        override fun key(name: String, phase: String) { if (name == "x") throw Fail("unknown_key") else calls += "key $name $phase" }
        override fun startPairing() = Unit
        override fun finishPairing(code: String) { calls += "code $code" }
    }
    private val web = WebServer(backend, emptySet()) {}.apply { start(listOf(0)) }

    @After fun stop() = web.stop()

    private fun call(path: String, body: String? = null, token: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:${web.port}$path").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        if (token != null) c.setRequestProperty("X-Token", token)
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        return code to ((if (code < 400) c.inputStream else c.errorStream).readBytes().decodeToString())
    }

    private fun token() = call("/api/login", "pin=123456").second.substringAfter(":\"").substringBefore("\"")

    @Test fun pideElPinAntesDeAceptarTeclas() {
        assertEquals(200, call("/").first)
        assertEquals(401, call("/api/key", "key=ok").first)
        assertEquals(401, call("/api/key", "key=ok", "falso").first)
        assertTrue(calls.isEmpty())
        assertEquals(200, call("/api/key", "key=ok&phase=inicio", token()).first)
        assertEquals(listOf("key ok inicio"), calls)
    }

    @Test fun decodificaCamposYDevuelveErroresComoJson() {
        val t = token()
        call("/api/launch", "id=app%3Aa.b%2F.C+D", t)
        assertEquals("launch app:a.b/.C D", calls.single())
        assertEquals(500 to """{"error":"unknown_key"}""", call("/api/key", "key=x", t))
        assertEquals(404, call("/api/otra", null, t).first)
    }

    @Test fun bloqueaTrasCincoIntentos() {
        repeat(5) { assertEquals(403, call("/api/login", "pin=000000").first) }
        assertEquals(429, call("/api/login", "pin=123456").first)
    }
}

class TranslationTest {
    /** Cada código de error que envía la app debe tener texto en los tres idiomas de la web. */
    @Test fun laWebTraduceTodosLosErrores() {
        val sources = java.io.File("src/main/java").walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        val codes = Regex("""Fail\("(\w+)"\)|error\(\d+, "(\w+)"\)""").findAll(sources).map { it.groupValues[1] + it.groupValues[2] }.toSet() -
            setOf("not_found", "unknown_key") // solo aparecen si alguien llama la API a mano
        val page = java.io.File("src/main/assets/index.html").readText()
        assertTrue(codes.size > 8)
        codes.forEach { assertEquals(it, 3, Regex("\\b$it:'").findAll(page).count()) }
    }
}
