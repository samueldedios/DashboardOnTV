// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Una versión publicada en GitHub. [code] es el número con el que Android decide cuál es más nueva. */
data class Release(val name: String, val code: Int, val stable: Boolean, val url: String, val size: Long) {
    companion object {
        private val TAG = Regex("""v(\d+\.\d+\.(\d{1,9})(-dev)?)""")

        /** Null si la publicación no es de la app o no trae un APK. */
        fun parse(json: JSONObject): Release? {
            val (name, code, dev) = TAG.matchEntire(json.optString("tag_name"))?.destructured ?: return null
            if (json.optBoolean("draft")) return null
            val assets = json.optJSONArray("assets") ?: return null
            val apk = (0 until assets.length()).map(assets::getJSONObject).find { it.getString("name").endsWith(".apk") } ?: return null
            return Release(name, code.toInt(), dev.isEmpty(), apk.getString("browser_download_url"), apk.getLong("size"))
        }

        /** La más nueva que Android aceptaría sobre la instalada; nunca una anterior. */
        fun newest(releases: List<Release>, installed: Long) = releases.filter { it.code > installed }.maxByOrNull { it.code }
    }
}

/**
 * Busca versiones nuevas en GitHub, avisa en la pantalla de inicio y las instala.
 * Android solo acepta la actualización si lleva la misma firma que la app instalada.
 */
class Updater private constructor(private val app: Context) {
    private val prefs = app.getSharedPreferences("update", Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "actualizar").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val info = app.packageManager.getPackageInfo(app.packageName, 0)
    @Suppress("DEPRECATION")
    private val installed = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    /** Una compilación de desarrollo tiene otra firma y no podría actualizarse. */
    private val enabled = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0
    private var started = false
    private var screen = WeakReference<Activity>(null)
    @Volatile private var available: Release? = null
    @Volatile private var state = "idle"

    /** "develop" recibe las versiones de las dos ramas; "main", solo las estables. */
    private var channel: String
        get() = prefs.getString("channel", null) ?: "develop"
        set(value) = prefs.edit().putString("channel", value).apply()

    @Synchronized fun start() {
        if (started || !enabled) return
        started = true
        worker.scheduleWithFixedDelay({ runCatching { work(false) } }, 5, 15 * 60, TimeUnit.SECONDS)
    }

    /** La pantalla de inicio está a la vista: es el lugar para avisar o para pedir la confirmación de Android. */
    fun shown(activity: Activity) {
        screen = WeakReference(activity)
        val before = prefs.getLong("seen", 0)
        if (before != installed) prefs.edit().putLong("seen", installed).remove("waiting").apply()
        if (before in 1 until installed) popup(app.getString(R.string.update_done, info.versionName))
        if (enabled) worker.execute { runCatching { work(false) } }
    }

    fun handle(route: String, form: Map<String, String>): String? {
        when (route) {
            "GET update" -> Unit
            "POST update" -> {
                form["channel"]?.takeIf { it in CHANNELS && it != channel }?.let { channel = it; available = null }
                if (!enabled) throw Fail("update_debug")
                state = "checking"
                worker.execute { runCatching { work(true) } }
            }
            else -> return null
        }
        return JSONObject().put("version", info.versionName).put("channel", channel).put("latest", available?.name ?: JSONObject.NULL)
            .put("state", state).put("silent", silent()).put("trusted", trusted()).toString()
    }

    /** [asked]: lo pidió una persona desde la web, así que no espera ni omite lo ya intentado. */
    private fun work(asked: Boolean) {
        val now = System.currentTimeMillis()
        // El reloj de una TV puede saltar hacia atrás: eso también cuenta como vencido.
        if (asked || now - prefs.getLong("checked", 0) !in 0 until EVERY) {
            state = "checking"
            try {
                available = Release.newest(fetch(channel), installed)
                prefs.edit().putLong("checked", now).apply()
                state = if (available == null) "current" else "available"
            } catch (e: Exception) {
                state = "offline"
                return
            }
        }
        val release = available ?: return
        // El asistente inicial no se interrumpe: se retoma al terminarlo.
        if (!asked && !Panel.get(app).store.config.settings.welcomed) return
        if (!asked && prefs.getString("tried", null) == release.name) return
        // Sin instalación silenciosa hace falta alguien frente a la TV para confirmar.
        if (!asked && !silent() && !MainActivity.visible) return
        if (MainActivity.visible) {
            popup(app.getString(R.string.update_found, release.name))
            Thread.sleep(POPUP)
        }
        state = "downloading"
        try {
            install(release)
        } catch (e: Exception) {
            state = "failed"
        }
    }

    /** Desde Android 12 una app puede actualizarse a sí misma sin preguntar, si es un origen de confianza. */
    private fun silent() = Build.VERSION.SDK_INT >= 31 && trusted()

    internal fun trusted() = Build.VERSION.SDK_INT < 26 || app.packageManager.canRequestPackageInstalls()

    @SuppressLint("RequestInstallPackagesPolicy")
    private fun install(release: Release) {
        val installer = app.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        params.setSize(release.size)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                val copied = open(release.url).inputStream.use { input ->
                    session.openWrite("app.apk", 0, release.size).use { output -> input.copyTo(output).also { session.fsync(output) } }
                }
                if (copied != release.size) throw Fail("down")
                state = "installing"
                // Recuerda lo intentado: si la persona cancela, no se le vuelve a preguntar por esta versión.
                prefs.edit().putString("tried", release.name).putBoolean("visible", MainActivity.visible).commit()
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(app, 0, Intent(app, UpdateReceiver::class.java), flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    internal fun answered(intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> state = "current"
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                state = "confirm"
                @Suppress("DEPRECATION") val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                runCatching { (HomeKeyService.instance ?: app).startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> state = "available"
            else -> state = "failed"
        }
    }

    /** Android cierra la app al reemplazarla: vuelve a la web y, si se estaba viendo, al panel. */
    internal fun replaced() {
        val service = Intent(app, ControlService::class.java)
        runCatching { if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(service) else app.startService(service) }
        if (!prefs.getBoolean("visible", false)) return
        prefs.edit().remove("visible").apply()
        reopen(5)
    }

    /** El servicio de accesibilidad, que puede abrir pantallas, tarda unos segundos en volver: se intenta varias veces. */
    private fun reopen(tries: Int) {
        main.postDelayed({
            if (MainActivity.visible) return@postDelayed
            runCatching {
                (HomeKeyService.instance ?: app).startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            // Una vez pedido desde el servicio ya no se insiste, por si la persona abrió otra app.
            if (HomeKeyService.instance == null && tries > 1) reopen(tries - 1)
        }, 2000)
    }

    /** Aviso de tres segundos. No toma el foco, así que se puede seguir usando el control. */
    private fun popup(message: String) = main.post {
        val activity = screen.get()?.takeIf { MainActivity.visible && !it.isDestroyed && Panel.get(it).store.config.settings.welcomed } ?: return@post
        val look = Look(activity, Panel.get(activity).store.config.settings)
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
        val view = TextView(activity).apply {
            tag = "update"
            text = message
            textSize = 16f * look.scale
            typeface = look.bold
            setTextColor(look.ink)
            setPadding(dp(22), dp(14), dp(22), dp(14))
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(look.card or 0xFF000000.toInt()); setStroke(dp(2), look.ok) }
            elevation = dp(12).toFloat()
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val content = activity.findViewById<FrameLayout>(android.R.id.content)
        content.findViewWithTag<View>("update")?.let(content::removeView)
        content.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(32) })
        main.postDelayed({ content.removeView(view) }, POPUP)
    }

    companion object {
        val CHANNELS = setOf("develop", "main")
        private const val POPUP = 3000L
        private const val EVERY = 6 * 60 * 60 * 1000L

        @SuppressLint("StaticFieldLeak") @Volatile private var instance: Updater? = null
        fun get(context: Context) = instance ?: synchronized(this) { instance ?: Updater(context.applicationContext).also { instance = it } }

        /** Las estables se piden aparte: muchas versiones de desarrollo seguidas podrían sacarlas de la lista. */
        fun fetch(channel: String, api: String = BuildConfig.RELEASES): List<Release> {
            val stable = read("$api/latest")?.let { Release.parse(JSONObject(it)) }
            val recent = if (channel == "main") emptyList() else read("$api?per_page=10").orEmpty().ifEmpty { "[]" }
                .let(::JSONArray).let { list -> (0 until list.length()).mapNotNull { Release.parse(list.getJSONObject(it)) } }
            return recent + listOfNotNull(stable)
        }

        /** Null si todavía no hay ninguna publicación de ese tipo. */
        private fun read(url: String): String? = open(url).run {
            setRequestProperty("Accept", "application/vnd.github+json")
            if (responseCode == 404) null else inputStream.use { it.readBytes().decodeToString() }
        }

        private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "DashboardOnTV")
        }
    }
}

/** Recibe las respuestas del instalador de Android y el aviso de que la app ya fue reemplazada. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updater = Updater.get(context)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) updater.replaced() else updater.answered(intent)
    }
}
