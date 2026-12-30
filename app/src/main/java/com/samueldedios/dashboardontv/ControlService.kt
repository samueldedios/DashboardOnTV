// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.util.Base64
import android.view.KeyEvent
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import kotlin.concurrent.thread

/** Mantiene la web disponible mientras se usa otra app, para que el control remoto siga funcionando. */
class ControlService : Service(), Backend {
    private val prefs by lazy { getSharedPreferences("control", Context.MODE_PRIVATE) }
    private val remote by lazy { TvRemote(identity(), { listOf("127.0.0.1") + addresses() }) }
    private lateinit var web: WebServer

    override val pin: String get() = pin(this)

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel("web", getString(R.string.control_service), NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "web")
        } else @Suppress("DEPRECATION") Notification.Builder(this)
        val notification = builder.setSmallIcon(R.drawable.ic_launcher).setContentTitle(getString(R.string.control_service)).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, notification)
        web = WebServer(this, prefs.getStringSet("tokens", emptySet())!!) { prefs.edit().putStringSet("tokens", it).apply() }
        runCatching { web.start(8787..8797); port = web.port }
        thread { runCatching { remote.connect() } }
        Updater.get(this).start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { web.stop(); port = 0; super.onDestroy() }

    override fun file(name: String): ByteArray = assets.open(name).use { it.readBytes() }

    override fun handle(route: String, form: Map<String, String>): String? {
        when (route) {
            "GET status" -> return status()
            "GET apps" -> return apps()
            "POST launch" -> launch(form["id"].orEmpty())
            "POST key" -> key(form["key"].orEmpty(), form["phase"].orEmpty())
            "POST pair" -> remote.startPairing()
            "POST pair/finish" -> remote.finishPairing(form["code"].orEmpty().trim())
            "GET update", "POST update" -> return Updater.get(this).handle(route, form)
            else -> return Panel.get(this).api.handle(route, form)
        }
        return """{"ok":true}"""
    }

    private fun status(): String {
        val state = try { remote.connect(); "listo" }
            catch (e: TvRemote.NotPaired) { "vincular" }
            catch (e: Exception) { "no" }
        val keys = if (state == "listo") KEYS.keys else basicKeys()
        return """{"equipo":${WebServer.quote("${Build.MANUFACTURER} ${Build.MODEL}")},"control":"$state","teclas":[${keys.joinToString(",") { "\"$it\"" }}]}"""
    }

    private fun apps(): String {
        val inputs = Device.inputs(this).map { item("input:" + it.open.dataString, it.label, "entrada") }
        val apps = Device.apps(this).map { item(it.id, it.label, "app") }
        return (inputs + apps).joinToString(",", "[", "]")
    }

    private fun item(id: String, name: String, kind: String) =
        """{"id":${WebServer.quote(id)},"nombre":${WebServer.quote(name)},"tipo":"$kind"}"""

    /** Solo abre lo que aparece en la lista: la web no puede pedir una pantalla arbitraria. */
    private fun launch(id: String) {
        val intent = if (id.startsWith("input:")) Device.inputs(this).find { "input:" + it.open.dataString == id }?.open
            else Device.apps(this).find { it.id == id }?.launch
        show(intent ?: throw Fail("app_missing"))
    }

    /** Desde Android 10, abrir pantallas en segundo plano exige ser el inicio o tener activo el servicio de accesibilidad. */
    private fun show(intent: Intent) {
        val helper = HomeKeyService.instance
        if (helper == null && Build.VERSION.SDK_INT >= 29 && !MainActivity.visible && Device.homePackage(this) != packageName)
            throw Fail("need_home_key")
        (helper ?: this).startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun key(name: String, phase: String) {
        val code = KEYS[name] ?: throw Fail("unknown_key")
        val direction = when (phase) { "inicio" -> TvRemote.START_LONG; "fin" -> TvRemote.END_LONG; else -> TvRemote.SHORT }
        try {
            remote.key(code, direction)
        } catch (e: Exception) {
            if (direction == TvRemote.END_LONG) return
            if (!basicKey(name)) throw e
        }
    }

    /** Teclas posibles sin el servicio de Google, para TV box que no lo incluyen. */
    private fun basicKeys() = listOf("volmas", "volmenos", "mudo") +
        (if (HomeKeyService.running) listOf("inicio", "atras") + (if (Build.VERSION.SDK_INT >= 33) listOf("arriba", "abajo", "izquierda", "derecha", "ok") else emptyList()) else emptyList())

    private fun basicKey(name: String): Boolean {
        if (name !in basicKeys()) return false
        val audio = getSystemService(AudioManager::class.java)
        fun volume(change: Int) = audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, change, AudioManager.FLAG_SHOW_UI)
        when (name) {
            "volmas" -> volume(AudioManager.ADJUST_RAISE)
            "volmenos" -> volume(AudioManager.ADJUST_LOWER)
            "mudo" -> volume(AudioManager.ADJUST_TOGGLE_MUTE)
            "inicio" -> show(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            else -> return HomeKeyService.instance?.press(name) == true
        }
        return true
    }

    private fun identity(): Identity {
        val key = prefs.getString("key", null)
        val cert = prefs.getString("cert", null)
        if (key != null && cert != null) return Identity.restore(Base64.decode(key, 0), Base64.decode(cert, 0))
        return Identity.create().also {
            prefs.edit().putString("key", Base64.encodeToString(it.key.encoded, Base64.NO_WRAP))
                .putString("cert", Base64.encodeToString(it.certificate.encoded, Base64.NO_WRAP)).apply()
        }
    }

    companion object {
        @Volatile var port = 0

        val KEYS = linkedMapOf(
            "arriba" to KeyEvent.KEYCODE_DPAD_UP, "abajo" to KeyEvent.KEYCODE_DPAD_DOWN,
            "izquierda" to KeyEvent.KEYCODE_DPAD_LEFT, "derecha" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "ok" to KeyEvent.KEYCODE_DPAD_CENTER, "atras" to KeyEvent.KEYCODE_BACK, "inicio" to KeyEvent.KEYCODE_HOME,
            "menu" to KeyEvent.KEYCODE_MENU, "encender" to KeyEvent.KEYCODE_POWER, "entradas" to KeyEvent.KEYCODE_TV_INPUT,
            "volmas" to KeyEvent.KEYCODE_VOLUME_UP, "volmenos" to KeyEvent.KEYCODE_VOLUME_DOWN, "mudo" to KeyEvent.KEYCODE_VOLUME_MUTE,
            "canalmas" to KeyEvent.KEYCODE_CHANNEL_UP, "canalmenos" to KeyEvent.KEYCODE_CHANNEL_DOWN,
            "retroceder" to KeyEvent.KEYCODE_MEDIA_REWIND, "pausa" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            "avanzar" to KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
        )

        fun pin(context: Context): String {
            val prefs = context.getSharedPreferences("control", Context.MODE_PRIVATE)
            return prefs.getString("pin", null) ?: "%06d".format(SecureRandom().nextInt(1_000_000)).also {
                prefs.edit().putString("pin", it).apply()
            }
        }

        fun addresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
                .filter { it.isSiteLocalAddress }.mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())
    }
}
