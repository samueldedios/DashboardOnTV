// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class UpdaterTest {
    private fun release(tag: String, asset: String = "app.apk") =
        """{"tag_name":"$tag","draft":false,"assets":[{"name":"$asset","browser_download_url":"https://x/$tag","size":5}]}"""

    private fun codes(channel: String, latest: String?, recent: List<String>): List<Int> {
        val http = FakeHttp { r ->
            when (r.path) {
                "/r/latest" -> if (latest == null) Triple(404, "{}", "") else Triple(200, latest, "")
                "/r?per_page=10" -> Triple(200, recent.toString(), "")
                else -> Triple(500, "", "")
            }
        }
        return Updater.fetch(channel, "http://127.0.0.1:${http.port}/r").map { it.code }
    }

    @Test fun cadaCanalRecibeSusVersiones() {
        val recent = listOf(release("v0.7.104-dev"), release("v0.7.103-dev"))
        assertEquals(listOf(104, 103, 101), codes("develop", release("v0.7.101"), recent))
        assertEquals(listOf(101), codes("main", release("v0.7.101"), recent))
        assertEquals("sin estables todavía", emptyList<Int>(), codes("main", null, recent))
    }

    @Test fun ignoraPublicacionesAjenas() {
        assertEquals(null, Release.parse(JSONObject(release("prueba"))))
        assertEquals(null, Release.parse(JSONObject(release("v0.7.104", "notas.txt"))))
        assertEquals(Release("0.7.104-dev", 104, false, "https://x/v0.7.104-dev", 5), Release.parse(JSONObject(release("v0.7.104-dev"))))
    }

    @Test fun nuncaOfreceUnaVersionAnterior() {
        val list = listOf("v0.7.104-dev", "v0.8.106", "v0.7.105-dev").map { Release.parse(JSONObject(release(it)))!! }
        assertEquals(106, Release.newest(list, 104)?.code)
        assertEquals(null, Release.newest(list, 106))
    }

    @Test fun unErrorDeGitHubNoSeConfundeConEstarAlDia() {
        val http = FakeHttp { Triple(500, "", "") }
        assertThrows(java.io.IOException::class.java) { Updater.fetch("develop", "http://127.0.0.1:${http.port}/r") }
    }
}
