// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec

/** Clave y certificado autofirmado con los que la app se identifica ante el servicio de control remoto de la TV. */
class Identity(val key: PrivateKey, val certificate: X509Certificate) {
    companion object {
        fun restore(key: ByteArray, certificate: ByteArray) = Identity(
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key)), parse(certificate)
        )

        fun create(): Identity {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val sha256Rsa = seq(tlv(0x06, hex("2A864886F70D01010B")), tlv(0x05))
            val name = seq(tlv(0x31, seq(tlv(0x06, hex("550403")), tlv(0x0C, "DashboardOnTV".toByteArray()))))
            val body = seq(
                tlv(0xA0, tlv(0x02, byteArrayOf(2))), // X.509 v3
                tlv(0x02, BigInteger.valueOf(System.currentTimeMillis()).toByteArray()),
                sha256Rsa, name,
                // Fechas fijas y amplias: muchos TV box arrancan con el reloj mal puesto.
                seq(tlv(0x17, "200101000000Z".toByteArray()), tlv(0x17, "491231235959Z".toByteArray())),
                name, pair.public.encoded,
            )
            val signature = Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(body); sign() }
            return Identity(pair.private, parse(seq(body, sha256Rsa, tlv(0x03, byteArrayOf(0) + signature))))
        }

        private fun parse(der: ByteArray) =
            CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

        private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        private fun seq(vararg parts: ByteArray) = tlv(0x30, *parts)

        private fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
            val size = parts.sumOf { it.size }
            return ByteArrayOutputStream().apply {
                write(tag)
                if (size < 128) write(size) else {
                    val length = BigInteger.valueOf(size.toLong()).toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
                    write(0x80 or length.size); write(length)
                }
                parts.forEach { write(it) }
            }.toByteArray()
        }
    }
}
