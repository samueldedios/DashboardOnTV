// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as Setup
import org.robolectric.annotation.GraphicsMode

/** Dibuja las pantallas de verdad. Con CAPTURAS=carpeta guarda cada una como PNG. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Setup(sdk = [34], qualifiers = "es-rPE-w960dp-h540dp-land-television-xhdpi")
class ScreenTest {
    private fun install(vararg names: String) {
        val pm = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        names.forEach { name ->
            val c = ComponentName("com.example." + name.lowercase().filter(Char::isLetter), "Main")
            pm.addActivityIfNotPresent(c).nonLocalizedLabel = name
            pm.addIntentFilterForActivity(c, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER) })
        }
    }

    private fun settle() { repeat(6) { Thread.sleep(80); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300)) } }

    private fun shot(activity: MainActivity, name: String) {
        val view = activity.window.decorView
        view.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1920, 1080)
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        val dir = System.getenv("CAPTURAS") ?: return
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun dibujaLasPantallas() {
        Class.forName("org.robolectric.shadows.ShadowWindowManagerGlobal").getDeclaredMethod("setInTouchMode", Boolean::class.java)
            .apply { isAccessible = true }.invoke(null, false) // una TV se maneja con el control
        android.os.SystemClock.setCurrentTimeMillis(1_798_650_000_000)
        install("Netflix", "YouTube", "Prime Video", "TCL Channel", "BrowseHere", "MagiConnect", "Spotify", "Plex")
        ControlService.addresses = { listOf("192.168.1.20") }
        ControlService.port = 8787 // el servicio no corre aquí, pero el QR necesita un puerto
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        settle()
        asistente(activity)
        // Android de prueba no trae entradas de TV.
        MainActivity::class.java.getDeclaredField("inputs").apply { isAccessible = true }
            .set(activity, listOf("TV", "HDMI 1", "HDMI 2", "HDMI 3").map { InputEntry(it, Intent()) })
        MainActivity::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(activity)
        settle()
        val root = activity.window.decorView
        assertNotNull(root.findViewWithTag<View>("dev:demo-router1"))
        root.findViewWithTag<View>("app:com.example.netflix/Main").requestFocus()
        activity.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_UNKNOWN))
        settle(); shot(activity, "inicio")
        val api = Panel.get(activity).api
        api.handle("POST settings", mapOf("theme" to "light", "font" to "lexend", "size" to "large")); settle(); shot(activity, "claro")
        api.handle("POST settings", mapOf("theme" to "dark", "font" to "manrope", "size" to "medium"))
        settle()
        assertEquals("conserva el foco", "app:com.example.netflix/Main", root.findFocus()?.tag)
        // El aviso de versión nueva se quita solo a los tres segundos y no toma el foco.
        Updater::class.java.getDeclaredMethod("popup", String::class.java).apply { isAccessible = true }
            .invoke(Updater.get(activity), activity.getString(R.string.update_found, "0.7.103-dev"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2900))
        assertNotNull(root.findViewWithTag<View>("update")); shot(activity, "aviso")
        assertEquals("app:com.example.netflix/Main", root.findFocus()?.tag)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertEquals(null, root.findViewWithTag<View>("update"))
        root.findViewWithTag<View>("dev:demo-internet").performClick(); settle(); shot(activity, "detalle")
        activity.onKeyUp(android.view.KeyEvent.KEYCODE_BACK, null); settle()
        assertEquals("vuelve al equipo que se abrió", "dev:demo-internet", root.findFocus()?.tag)
        root.findViewWithTag<View>("camera:0").performClick(); settle(); shot(activity, "camara")
        activity.onKeyUp(android.view.KeyEvent.KEYCODE_BACK, null); settle()
        assertEquals("camera:0", root.findFocus()?.tag); shot(activity, "foco-camara")
        api.handle("POST settings", mapOf("hidden" to "cameras")); settle(); shot(activity, "sin-camaras")
        api.handle("POST settings", mapOf("hidden" to "")); settle()
        root.findViewWithTag<View>("all").performClick(); settle(); shot(activity, "apps")
        root.findViewWithTag<View>("first").performClick(); settle()
        root.findViewWithTag<View>("setup").performClick(); settle(); shot(activity, "celular")
        root.findViewWithTag<View>("diagnostics").performClick(); settle()
        fun unlock(value: String) { root.findViewWithTag<android.widget.EditText>("unlock").setText(value); root.findViewWithTag<View>("next").performClick(); settle(); settle() }
        unlock("otra"); shot(activity, "bloqueo")
        assertEquals("sin la contraseña no se llega al asistente", null, root.findViewWithTag<View?>("again"))
        unlock("clave-larga"); shot(activity, "diagnostico")
        assertNotNull(root.findViewWithTag<View>("again"))
    }

    private fun asistente(activity: MainActivity) {
        val root = activity.window.decorView
        fun press(tag: String) { root.findViewWithTag<View>(tag).performClick(); settle() }
        fun type(tag: String, value: String) = root.findViewWithTag<android.widget.EditText>(tag).setText(value)
        shot(activity, "asistente-1"); press("next")
        type("address:ha", "127.0.0.1:1"); shot(activity, "asistente-2")
        press("next"); settle(); shot(activity, "asistente-2-error"); press("later")
        type("user", "samuel"); type("password", "clave-larga"); type("again", "otra"); press("next"); shot(activity, "asistente-3")
        type("again", "clave-larga"); press("next"); settle(); shot(activity, "asistente-4")
        assertEquals("samuel", Panel.get(activity).access.user)
        press("next")
        assertEquals(true, Panel.get(activity).store.config.settings.welcomed)
    }

    /** Con HA_REAL=dirección y HA_TOKEN dibuja el inicio con los datos de un Home Assistant de verdad. */
    @Test fun dibujaLosDatosDeHomeAssistant() {
        val address = System.getenv("HA_REAL") ?: return
        install("Netflix", "YouTube", "Plex")
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        MainActivity::class.java.getDeclaredMethod("finishWelcome").apply { isAccessible = true }.invoke(activity)
        // Android de prueba no trae el almacén de claves: no guarda la configuración.
        Store::class.java.getDeclaredField("save").apply { isAccessible = true }.set(Panel.get(activity).store, { _: com.samueldedios.dashboardontv.Config -> })
        Panel.get(activity).api.handle("POST homepage", mapOf("kind" to "ha", "address" to address, "pass" to System.getenv("HA_TOKEN").orEmpty()))
        repeat(8) { settle() }
        shot(activity, "home-assistant")
        assertEquals(null, Panel.get(activity).monitor.problem("ha"))
        // El servidor deja de responder: quedan los últimos datos en gris.
        Monitor::class.java.getDeclaredMethod("report", String::class.java, String::class.java).apply { isAccessible = true }.invoke(Panel.get(activity).monitor, "ha", "ha_down")
        repeat(4) { settle() }
        shot(activity, "sin-servidor")
        Panel.get(activity).store.update { com.samueldedios.dashboardontv.Config() }
    }
}
