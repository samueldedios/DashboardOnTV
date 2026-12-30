// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test

class TvRemoteTest {
    @Test fun elCertificadoPropioEsValidoYSeRestaura() {
        val id = Identity.create()
        id.certificate.verify(id.certificate.publicKey)
        id.certificate.checkValidity()
        assertArrayEquals(id.key.encoded, Identity.restore(id.key.encoded, id.certificate.encoded).key.encoded)
    }

    @Test fun avisaSiElEquipoNoTieneElServicio() {
        assertThrows(TvRemote.Unavailable::class.java) { TvRemote(Identity.create(), { listOf("127.0.0.1") }, 1, 1).connect() }
    }

    /** Necesita tools/tv_simulada.py en marcha; ver el README. */
    @Test fun vinculaYEnviaTeclas() {
        val dir = System.getenv("TV_SIMULADA")
        assumeTrue(dir != null)
        val tv = TvRemote(Identity.create(), { listOf("127.0.0.1") }, 16466, 16467)
        assertThrows(TvRemote.NotPaired::class.java) { tv.connect() }
        tv.startPairing()
        val code = File(dir, "codigo").readText()
        val wrong = (if (code[0] == '0') "1" else "0") + code.drop(1)
        assertThrows(TvRemote.WrongCode::class.java) { tv.finishPairing(wrong) }
        tv.finishPairing(code.lowercase())
        tv.key(19); tv.key(23, TvRemote.START_LONG); tv.key(23, TvRemote.END_LONG)
        Thread.sleep(6000) // sobrevive a la señal de la TV
        tv.key(24)
        Thread.sleep(300)
        assertEquals("no_text_field", assertThrows(Fail::class.java) { tv.text("antes") }.code)
        File(dir, "abrir").writeText("") // la TV abre un cuadro de texto
        tv.key(20)
        Thread.sleep(300)
        tv.text("Perú 2")
        Thread.sleep(300)
        assertEquals("Perú 2", File(dir, "texto").readText())
        assertEquals("19:3 23:1 23:2 24:3 20:3 ", File(dir, "teclas").readText())
    }
}
