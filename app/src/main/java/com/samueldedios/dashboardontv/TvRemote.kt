// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * Cliente del protocolo "Android TV Remote v2", el que usa la app Google TV del celular.
 * El launcher se conecta al servicio de la propia TV, así que las teclas funcionan en cualquier app.
 * Referencia del protocolo: github.com/tronikos/androidtvremote2 (Apache-2.0).
 */
class TvRemote(
    private val identity: Identity,
    private val hosts: () -> List<String>,
    private val keyPort: Int = 6466,
    private val pairPort: Int = 6467,
) {
    /** El equipo no tiene el servicio de control remoto de Google. */
    class Unavailable : Fail("no_service")
    class NotPaired : Fail("not_paired")
    class WrongCode : Fail("wrong_code")

    private var session: Session? = null
    private var pairing: SSLSocket? = null

    @Synchronized fun connect() {
        if (session?.alive == true) return
        session = Session(open(keyPort))
    }

    @Synchronized fun key(code: Int, direction: Int = SHORT) {
        connect()
        session!!.send(ProtoWriter().message(10) { int(1, code); int(2, direction) })
    }

    /** Escribe en el cuadro de texto que esté activo en la TV. */
    @Synchronized fun text(value: String) {
        connect()
        val s = session!!
        if (!s.canType) throw Fail("no_text_field")
        s.send(ProtoWriter().message(21) {
            int(1, s.app); int(2, s.field)
            message(3) { int(1, 1); message(2) { int(1, value.length); int(2, value.length); text(3, value) } }
        })
    }

    /** Pide el vínculo; la TV muestra un código de seis caracteres en pantalla. */
    @Synchronized fun startPairing() {
        pairing?.closeQuietly()
        val socket = open(pairPort)
        try {
            socket.send(polo().message(10) { text(1, "atvremote"); text(2, "DashboardOnTV") })
            while (true) {
                val reply = readPolo(socket)
                when {
                    reply.has(11) -> socket.send(polo().message(20) { message(1) { int(1, HEX); int(2, 6) }; int(3, INPUT) })
                    reply.has(20) -> socket.send(polo().message(30) { message(1) { int(1, HEX); int(2, 6) }; int(2, INPUT) })
                    reply.has(31) -> break
                    else -> throw Fail("tv_rejected")
                }
            }
            socket.soTimeout = 10_000
            pairing = socket
        } catch (e: IOException) {
            socket.closeQuietly()
            throw e
        }
    }

    @Synchronized fun finishPairing(code: String) {
        val socket = pairing ?: throw Fail("need_code")
        if (!code.matches(Regex("[0-9A-Fa-f]{6}"))) throw WrongCode()
        val bytes = code.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256")
        for (cert in listOf(identity.certificate, socket.session.peerCertificates[0] as X509Certificate)) {
            val key = cert.publicKey as? RSAPublicKey ?: throw Fail("tv_rejected")
            digest.update(key.modulus.unsigned())
            digest.update(key.publicExponent.unsigned())
        }
        digest.update(bytes, 1, 2)
        val secret = digest.digest()
        if (secret[0] != bytes[0]) throw WrongCode() // se puede reintentar con el mismo código en pantalla
        try {
            socket.send(polo().message(40) { bytes(1, secret) })
            if (!readPolo(socket).has(41)) throw WrongCode()
        } finally {
            pairing = null
            socket.closeQuietly()
        }
    }

    private fun polo() = ProtoWriter().int(1, 2).int(2, 200)

    private fun readPolo(socket: SSLSocket) = ProtoMessage.readFramed(socket.inputStream).also {
        if (it.int(2) == 402) throw WrongCode()
        if (it.int(2) != 200) throw Fail("tv_rejected")
    }

    private fun open(port: Int): SSLSocket {
        var plain: Socket? = null
        for (host in hosts()) {
            val candidate = Socket()
            try { candidate.connect(InetSocketAddress(host, port), 1500); plain = candidate; break }
            catch (e: IOException) { candidate.closeQuietly() }
        }
        val raw = plain ?: throw Unavailable()
        try {
            raw.soTimeout = 10_000
            val context = SSLContext.getInstance("TLS")
            context.init(arrayOf(Keys(identity)), arrayOf(OwnDevice), null)
            val socket = context.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, port, true) as SSLSocket
            socket.startHandshake()
            return socket
        } catch (e: IOException) {
            raw.closeQuietly()
            if (port == keyPort) throw NotPaired() // la TV corta el saludo TLS si no conoce el certificado
            throw e
        }
    }

    private inner class Session(private val socket: SSLSocket) {
        private val ready = CountDownLatch(1)
        @Volatile var alive = true
        /** Contadores con los que la TV reconoce el cuadro de texto activo. */
        @Volatile var app = 0
        @Volatile var field = 0
        @Volatile var canType = false

        init {
            socket.soTimeout = 20_000 // la TV envía una señal cada 5 segundos
            thread(isDaemon = true, name = "tv-remote") {
                try {
                    while (true) handle(ProtoMessage.readFramed(socket.inputStream))
                } catch (e: Exception) {
                    close()
                }
            }
            if (!ready.await(6, TimeUnit.SECONDS) || !alive) {
                val refused = !alive
                close()
                throw if (refused) NotPaired() else Fail("tv_timeout")
            }
        }

        private fun handle(m: ProtoMessage) {
            when {
                m.has(1) -> send(ProtoWriter().message(1) {
                    int(1, FEATURES and m.message(1)!!.int(1))
                    message(2) { int(3, 1); text(4, "1"); text(5, "atvremote"); text(6, "1.0.0") }
                })
                m.has(2) -> send(ProtoWriter().message(2) { int(1, FEATURES) })
                m.has(8) -> send(ProtoWriter().message(9) { int(1, m.message(8)!!.int(1)) })
                m.has(20) -> m.message(20)!!.let { k ->
                    app = k.message(1)?.int(1) ?: 0
                    field = k.message(2)?.int(1) ?: 0
                    canType = field != 0
                }
                m.has(22) -> m.message(22)!!.message(2)?.let { field = it.int(1); canType = true }
                m.has(21) -> m.message(21)!!.let { if (app == 0) app = it.int(1); if (field == 0) field = it.int(2); canType = true }
                m.has(40) -> ready.countDown()
            }
        }

        fun send(message: ProtoWriter) = try {
            synchronized(socket) { socket.send(message) }
        } catch (e: IOException) {
            close()
            throw e
        }

        private fun close() {
            alive = false
            socket.closeQuietly()
            ready.countDown()
        }
    }

    /** Presenta siempre nuestro certificado, aunque la TV no anuncie qué emisores acepta. */
    private class Keys(private val id: Identity) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(types: Array<String>?, issuers: Array<Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(types: Array<String>?, issuers: Array<Principal>?, engine: SSLEngine?) = ALIAS
        override fun getCertificateChain(alias: String?) = arrayOf(id.certificate)
        override fun getPrivateKey(alias: String?): PrivateKey = id.key
        override fun getClientAliases(type: String?, issuers: Array<Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(type: String?, issuers: Array<Principal>?): Array<String>? = null
        override fun chooseServerAlias(type: String?, issuers: Array<Principal>?, socket: Socket?): String? = null
    }

    /** El servicio de la TV usa un certificado autofirmado. Solo conectamos con este mismo equipo. */
    @Suppress("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object OwnDevice : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        const val START_LONG = 1
        const val END_LONG = 2
        const val SHORT = 3
        private const val ALIAS = "control"
        private const val HEX = 3
        private const val INPUT = 1
        private const val FEATURES = 1 or 2 or 4 or 32 or 64 // señal, teclas, texto, encendido y volumen

        private fun SSLSocket.send(message: ProtoWriter) { outputStream.write(message.framed()); outputStream.flush() }
        private fun Socket.closeQuietly() { runCatching { close() } }
        private fun BigInteger.unsigned() = toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
    }
}
