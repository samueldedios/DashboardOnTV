// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream

/** Lo mínimo de Protocol Buffers que usa el protocolo del control remoto de Google TV. */
class ProtoWriter {
    private val out = ByteArrayOutputStream()
    fun int(field: Int, value: Int) = apply { varint(out, (field shl 3).toLong()); varint(out, value.toLong()) }
    fun bytes(field: Int, value: ByteArray) = apply {
        varint(out, ((field shl 3) or 2).toLong()); varint(out, value.size.toLong()); out.write(value)
    }
    fun text(field: Int, value: String) = bytes(field, value.toByteArray())
    fun message(field: Int, build: ProtoWriter.() -> Unit = {}) = bytes(field, ProtoWriter().apply(build).toByteArray())
    fun toByteArray(): ByteArray = out.toByteArray()

    /** Mensaje precedido por su longitud, como viaja por la conexión. */
    fun framed(): ByteArray = ByteArrayOutputStream().also { varint(it, out.size().toLong()); out.writeTo(it) }.toByteArray()

    private fun varint(to: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) { to.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
        to.write(v.toInt())
    }
}

class ProtoMessage(data: ByteArray) {
    private val ints = HashMap<Int, Long>()
    private val blobs = HashMap<Int, ByteArray>()

    init {
        val input = data.inputStream()
        while (input.available() > 0) {
            val tag = readVarint(input).toInt()
            val field = tag ushr 3
            when (tag and 7) {
                0 -> ints[field] = readVarint(input)
                1 -> readExactly(input, 8)
                2 -> blobs[field] = readExactly(input, length(readVarint(input)))
                5 -> readExactly(input, 4)
                else -> throw java.io.IOException("Mensaje no válido")
            }
        }
    }

    fun int(field: Int) = ints[field]?.toInt() ?: 0
    fun has(field: Int) = field in ints || field in blobs
    fun message(field: Int) = blobs[field]?.let(::ProtoMessage)

    companion object {
        private const val MAX = 1 shl 20
        private fun length(value: Long) =
            if (value in 0..MAX) value.toInt() else throw java.io.IOException("Longitud no válida")

        fun readFramed(input: InputStream) = ProtoMessage(readExactly(input, length(readVarint(input))))

        private fun readVarint(input: InputStream): Long {
            var result = 0L
            for (shift in 0..63 step 7) {
                val b = input.read()
                if (b < 0) throw EOFException()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
            }
            throw java.io.IOException("Número no válido")
        }

        private fun readExactly(input: InputStream, size: Int): ByteArray {
            val data = ByteArray(size)
            var read = 0
            while (read < size) {
                val n = input.read(data, read, size - read)
                if (n < 0) throw EOFException()
                read += n
            }
            return data
        }
    }
}
