// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Servidor HTTP mínimo con conexiones persistentes. La respuesta es código, cuerpo y cabeceras extra. */
class FakeHttp(private val answer: (Request) -> Triple<Int, String, String>) : AutoCloseable {
    class Request(val path: String, private val headers: List<String>, val body: String) {
        fun header(name: String) = headers.find { it.startsWith("$name: ", true) }?.substringAfter(": ").orEmpty()
    }

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val clients = CopyOnWriteArrayList<Socket>()
    val port get() = server.localPort

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = try { server.accept() } catch (e: Exception) { break }
                clients += client
                thread(isDaemon = true) { runCatching { client.use(::serve) } }
            }
        }
    }

    private fun serve(client: Socket) {
        val input = client.getInputStream().bufferedReader()
        while (true) {
            val lines = generateSequence(input::readLine).takeWhile { it.isNotEmpty() }.toList()
            if (lines.isEmpty()) return
            val size = Request("", lines, "").header("Content-Length").toIntOrNull() ?: 0
            val body = String(CharArray(size).also { var n = 0; while (n < size) n += input.read(it, n, size - n) })
            val (code, text, extra) = answer(Request(lines[0].split(" ")[1], lines.drop(1), body))
            val bytes = text.toByteArray()
            client.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${bytes.size}\r\n$extra\r\n".toByteArray() + bytes)
        }
    }

    override fun close() { server.close(); clients.forEach { it.close() } }
}
