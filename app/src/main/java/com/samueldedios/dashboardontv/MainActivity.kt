// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.role.RoleManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
import android.provider.Settings.ACTION_HOME_SETTINGS
import android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
import android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
import android.provider.Settings.ACTION_SETTINGS
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import io.nayuki.qrcodegen.QrCode
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private enum class Page { WELCOME, HOME, APPS, PHONE, LOCK, SETUP, DETAIL, CAMERA }

    private val panel by lazy { Panel.get(this) }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var look: Look
    private var page = Page.HOME
    /** Paso del asistente inicial y lo escrito hasta ahora. */
    private var step = 0
    private val typed = HashMap<String, String>()
    private var kind = "ha"
    private var problem = ""
    private var busy = false
    private var detail: DeviceConfig? = null
    private var camera = 0
    private var video: CameraView? = null
    /** Equipos en el orden en que están dibujados. */
    private var order = emptyList<String>()
    private var apps: List<AppEntry> = emptyList()
    private var inputs: List<InputEntry> = emptyList()
    private var loaded = false
    private var loading = 0
    private var moved = false
    private val cards = HashMap<String, (Reading) -> Unit>()
    private var notice: TextView? = null
    private var address: TextView? = null
    private var diagnostics: TextView? = null
    private var code: ImageView? = null
    private var coded = ""

    private val tick = object : Runnable {
        override fun run() {
            refreshHeader()
            if (demo()) refreshCards()
            // El reloj avanza solo; lo demás cambia poco y no merece despertar a la TV.
            main.postDelayed(this, if (demo() || page == Page.SETUP || page == Page.PHONE || page == Page.WELCOME || ControlService.port == 0) 3000 else 30_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        setContentView(root)
        if (!panel.store.config.settings.welcomed) page = Page.WELCOME
        render()
    }

    override fun onResume() {
        super.onResume()
        visible = true
        val service = Intent(this, ControlService::class.java)
        runCatching { if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service) }
        panel.store.changed = { main.post(::render) }
        panel.monitor.changed = { main.post(::refreshCards) }
        panel.monitor.listChanged = { main.post(::render) }
        panel.monitor.start()
        render()
        load()
        main.post(tick)
        Updater.get(this).shown(this)
    }

    override fun onPause() {
        visible = false
        video?.stop()
        panel.monitor.stop()
        panel.store.changed = {}
        panel.monitor.changed = {}
        panel.monitor.listChanged = {}
        main.removeCallbacksAndMessages(null)
        if (busy) { busy = false; problem = "" } // la respuesta pendiente se acaba de descartar
        super.onPause()
    }

    /** El botón Inicio vuelve siempre a la primera pantalla. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (page != Page.WELCOME) go(Page.HOME)
    }

    /** Lee apps y entradas fuera del hilo de pantalla: en equipos lentos tarda. */
    private fun load() {
        val turn = ++loading
        thread {
            val newInputs = Device.inputs(this)
            val newApps = Device.apps(this)
            main.post {
                if (turn != loading || isDestroyed) return@post
                val same = loaded && newInputs.map { it.label } == inputs.map { it.label } && newApps.map { it.id + it.label } == apps.map { it.id + it.label }
                inputs = newInputs
                apps = newApps
                loaded = true
                if (!same) render()
            }
        }
    }

    private fun demo() = panel.store.config.settings.demo

    private fun go(next: Page) {
        if (page == next) return
        page = next
        moved = false
        if (next != Page.HOME && next != Page.CAMERA) { video?.stop(); video = null }
        problem = ""
        typed -= "unlock"
        render()
        root.getChildAt(0)?.apply { alpha = 0f; animate().alpha(1f).setDuration(180).start() }
    }

    // --- Pantallas ---

    /** Rehace la pantalla y devuelve el foco a donde estaba. */
    private fun render() {
        val focus = if (moved) root.findFocus()?.tag else null
        look = Look(this, panel.store.config.settings)
        cards.clear()
        notice = null; address = null; diagnostics = null; code = null; coded = ""
        root.background = look.background()
        root.removeAllViews()
        root.addView(when (page) { Page.WELCOME -> welcome(); Page.HOME -> home(); Page.APPS -> allApps(); Page.PHONE -> phone(); Page.LOCK -> lock(); Page.SETUP -> setup(); Page.DETAIL -> details(); Page.CAMERA -> fullCamera() }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (video?.parent == null) { video?.stop(); video = null }
        refreshHeader()
        refreshCards()
        val first = listOfNotNull(focus, apps.firstOrNull()?.id.takeIf { page == Page.APPS }, "address:$kind", "user", "unlock", NEXT, FIRST, shortcuts().firstOrNull()?.id, "settings", "setup")
        (first.firstNotNullOfOrNull { root.findViewWithTag<View?>(it) } ?: root).requestFocus()
    }

    /** Mientras nadie toque el control, el foco espera en la primera app. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        moved = true
        return super.dispatchKeyEvent(event)
    }

    private fun visible(): List<DeviceConfig> {
        val hidden = panel.store.config.settings.hidden
        return sorted(if (demo()) Demo.devices else panel.monitor.devices()).filter { it.group !in hidden }
    }

    /** Arriba, lo de siempre en una TV. Debajo, las cámaras y los equipos, con los caídos primero. */
    private fun home(): View {
        val hidden = panel.store.config.settings.hidden
        val devices = visible()
        order = devices.map { it.id }
        val cameras = "cameras" !in hidden && (demo() || panel.store.config.cameras.address.isNotEmpty())
        val stage = FrameLayout(this).apply { clipChildren = false }
        // Lo que se desplaza se corta en su borde; el espacio extra deja crecer la fila con el foco y separa la barra.
        fun placeList(body: View, width: Int, height: Int, gravity: Int, top: Int) = stage.addView(FrameLayout(this).apply {
            addView(ScrollView(context).apply {
                isFocusable = false; clipToPadding = false; isScrollbarFadingEnabled = false
                scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
                setPadding(dp(4), dp(4), dp(8), dp(4))
                addView(body)
            })
        }, FrameLayout.LayoutParams(width + dp(12), height + dp(8), Gravity.TOP or gravity).apply { leftMargin = dp(36); rightMargin = dp(32); topMargin = dp(top - 4) })
        fun place(view: View, width: Int, height: Int, gravity: Int, top: Int) = stage.addView(view, FrameLayout.LayoutParams(width, height, gravity).apply {
            leftMargin = dp(40); rightMargin = dp(40); topMargin = dp(top); bottomMargin = dp(24)
        })
        val screen = resources.displayMetrics
        val height = minOf(screen.widthPixels, screen.heightPixels)
        val video = height - dp(CONTENT_TOP + STRIP + 8 + 24)
        val left = if (cameras) video * 16 / 9 else (screen.widthPixels - dp(80)) * 2 / 3
        val right = screen.widthPixels - dp(80 + 12) - left
        val internet = devices.filter { it.type == "internet" }.take(1)
        if (cameras) {
            place(cameras(), left, video, Gravity.TOP or Gravity.START, CONTENT_TOP)
            // Sin Internet que mostrar, la franja queda libre.
            internet.forEach { place(strip(it), left, dp(STRIP), Gravity.BOTTOM or Gravity.START, 0) }
        } else {
            val network = devices.filter { it.group == "network" }
            val body = if (devices.isEmpty()) text(14f, look.dim, getString(R.string.no_devices)) else grid(network)
            placeList(body, left, height - dp(CONTENT_TOP + 24), Gravity.START, CONTENT_TOP)
        }
        val list = if (cameras) devices - internet.toSet() else devices.filter { it.group != "network" }
        val rows = if (look.scale > 1.3f) ROWS - 1 else ROWS
        // El QR es más alto que la fila de apps: la lista empieza más abajo que las cámaras.
        val top = CONTENT_TOP + 28
        val space = height - dp(top + 24)
        placeList(list(list, (space - dp(5) * (rows - 1)) / rows), right, space, Gravity.END, top)
        place(column().apply {
            addView(header(), LinearLayout.LayoutParams(MATCH_PARENT, dp(38)))
            addView(launchRow("inputs" !in hidden, "apps" !in hidden))
        }, screen.widthPixels - dp(80 + SMALL_QR + 14), WRAP_CONTENT, Gravity.TOP or Gravity.START, 24)
        place(smallCode().apply { button("setup") { go(Page.PHONE) }; background = ring() }, dp(SMALL_QR + 2 * RING), dp(SMALL_QR + 2 * RING), Gravity.TOP or Gravity.END, 24 - RING).also { (stage.getChildAt(stage.childCount - 1).layoutParams as FrameLayout.LayoutParams).rightMargin = dp(40 - RING) }
        return stage
    }

    /** El video es uno solo; encima van cuatro cuadros para elegir una cámara. */
    private fun cameras(): View = FrameLayout(this).apply {
        addView(cameraView(null), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(column().apply {
            for (y in 0..1) addView(line().apply {
                for (x in 0..1) addView(View(context).apply {
                    val n = y * 2 + x
                    button("camera:$n") { camera = n; go(Page.CAMERA) }
                    background = ring()
                    contentDescription = getString(R.string.camera_number, n + 1)
                    onFocusChangeListener = null // crecer taparía a las otras cámaras
                }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** Conserva el video al rehacer la pantalla: abrirlo de nuevo tarda varios segundos. */
    private fun cameraView(only: Int?): View {
        if (demo()) return DemoCameras(this, look, resources.getStringArray(R.array.demo_cameras).toList(), getString(R.string.camera_lost), only)
        val link = panel.store.config.cameras.link(if (only == null) "mosaico" else "cam${only + 1}")
        val view = video?.takeIf { it.link == link } ?: CameraView(this, look, link).also { video?.stop(); video = it }
        (view.parent as? ViewGroup)?.removeView(view)
        if (visible) view.start()
        return view
    }

    private fun fullCamera() = FrameLayout(this).apply {
        setBackgroundColor(0xFF000000.toInt())
        isFocusable = true
        addView(cameraView(camera), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** Internet en una franja: las medidas y la última hora. */
    private fun strip(d: DeviceConfig): View = line().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(7), dp(14), dp(7))
        button("dev:" + d.id) { show(d) }
        addView(column().apply {
            addView(text(14f, look.ink, d.name, look.bold))
            addView(text(10.5f, look.dim, getString(R.string.type_internet)))
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(20) })
        val values = line()
        addView(values, weighted(1.35f))
        val chart = Chart(context, look, "", "")
        addView(chart, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = dp(8) })
        cards[d.id] = { r -> chart.show(r.trend["download"].orEmpty(), r.trend["upload"].orEmpty(), r.state == State.STALE); measures(values, d, r) }
    }

    /** El color del texto dice qué línea del gráfico es. */
    private fun lineColor(label: String?) = when (label) { "download" -> look.ok; "upload" -> look.up; else -> look.dim }

    /** Todo lo que se sabe de un equipo. Solo para mirar. */
    private fun show(d: DeviceConfig) {
        detail = d
        panel.monitor.refresh(d.id)
        go(Page.DETAIL)
    }

    private fun details(): View {
        val d = detail ?: return home()
        return page(0, d.name) {
            val state = text(18f, look.ink, "", look.bold)
            val seen = text(12.5f, look.dim)
            val values = column()
            val chart = Chart(context, look, getString(R.string.hour_ago), getString(R.string.now))
            addView(text(13f, look.dim, getString(typeName(d.type))))
            addView(state.apply { setPadding(0, dp(6), 0, dp(14)) })
            addView(values)
            if (d.type == "internet") addView(chart, LinearLayout.LayoutParams(MATCH_PARENT, dp(150)).apply { topMargin = dp(10); bottomMargin = dp(10) })
            addView(seen.apply { setPadding(0, dp(12), 0, 0) })
            cards[d.id] = { r ->
                state.text = stateText(r)
                state.setTextColor(if (r.state == State.OK) look.ok else color(r.state))
                chart.show(r.trend["download"].orEmpty(), r.trend["upload"].orEmpty(), r.state == State.STALE)
                values.removeAllViews()
                r.metrics.chunked(4).forEach { part ->
                    values.addView(line().apply {
                        part.forEach { m -> addView(column().apply {
                            addView(text(20f, if (r.state == State.OK) look.ink else look.off, m.value, look.bold))
                            addView(text(12f, if (d.type == "internet") lineColor(m.label) else look.dim, getString(metricName(m.label))))
                        }, weighted(1f)) }
                        repeat(4 - part.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)) }
                    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
                }
                val at = if (demo()) System.currentTimeMillis() else panel.monitor.seen(d.id)
                seen.text = if (at == 0L) "" else getString(R.string.last_reading, DateFormat.getTimeFormat(context).format(at))
            }
        }
    }

    private fun header() = line().apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(TextClock(context).apply {
            format12Hour = "h:mm"; format24Hour = "HH:mm"
            style(23f, look.ink, look.bold)
        })
        addView(TextClock(context).apply {
            val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM")
            format12Hour = pattern; format24Hour = pattern
            style(12f, look.dim, look.regular)
            setPadding(dp(12), 0, 0, 0)
        })
        notice = text(12f, look.warn, "", look.bold).also {
            it.setPadding(dp(10), dp(4), dp(10), dp(4))
            addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(16) })
        }
        addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        addView(icon(R.drawable.ic_phone, look.dim), LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(5) })
        addView(text(11f, look.dim, getString(R.string.phone_title)))
    }

    /** Entradas y apps comparten una fila; si no caben, se desplaza con el foco. */
    private fun launchRow(showInputs: Boolean, showApps: Boolean): View {
        val row = line()
        val count = (if (showInputs) inputs.size + 1 else 0) + (if (showApps) shortcuts().size + 1 else 0)
        // Encoge las tarjetas hasta donde se lean, para que la fila entre completa.
        val width = ((WIDTH - SMALL_QR - 20 - 24 - 8 * count) / maxOf(1, count)).coerceIn(68, 104)
        val stacked = width < 88 // angostas, llevan el icono arriba del nombre
        fun group(tiles: List<View>) {
            val tilesRow = line()
            if (stacked) tiles.forEach { stack(it as LinearLayout) }
            tiles.forEach { tilesRow.addView(it, LinearLayout.LayoutParams(dp(width), dp(54)).apply { marginEnd = dp(8) }) }
            row.addView(tilesRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(12) })
        }
        if (showInputs) group(inputs.map { input -> iconTile(if (input.label == "TV") R.drawable.ic_tv else R.drawable.ic_hdmi, input.label, "in:" + input.label) { open(input.open) } } +
            iconTile(R.drawable.ic_gear, getString(R.string.settings), "settings") { open(ACTION_SETTINGS) })
        if (showApps) group(shortcuts().map { app -> appTile(app, false) } +
            iconTile(R.drawable.ic_grid, getString(R.string.all_apps), "all") { go(Page.APPS) })
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; isFocusable = false
            clipChildren = false; clipToPadding = false
            addView(row)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        }
    }

    private fun stack(tile: LinearLayout) = tile.run {
        if (childCount < 2) return@run // una imagen ancha ya trae el nombre
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(3), 0, dp(3), 0)
        getChildAt(0).layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        (getChildAt(1) as TextView).run { textSize = 11f * minOf(1.2f, look.scale); gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT) }
    }

    /** El QR que está siempre a la vista: sin el control de la TV, el celular hace de control. */
    private fun smallCode() = FrameLayout(this).apply {
        setPadding(dp(RING), dp(RING), dp(RING), dp(RING))
        address = text(12f, look.dim).also { it.maxLines = 3; it.gravity = Gravity.CENTER; addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        code = ImageView(context).also { it.contentDescription = getString(R.string.phone_title); addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
    }

    /** Agrega el QR en la esquina; no se mueve al desplazar el contenido. */
    private fun withSmallCode(content: LinearLayout, scroll: ScrollView) = FrameLayout(this).apply {
        content.run { setPadding(paddingLeft, paddingTop, dp(40 + SMALL_QR + 20), paddingBottom) }
        addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(smallCode(), FrameLayout.LayoutParams(dp(SMALL_QR + 2 * RING), dp(SMALL_QR + 2 * RING), Gravity.TOP or Gravity.END).apply { topMargin = dp(24 - RING); marginEnd = dp(40 - RING) })
    }

    /** Las apps fijadas desde la web; mientras no haya ninguna, las primeras instaladas. */
    private fun shortcuts(): List<AppEntry> {
        val pinned = panel.store.config.settings.pinned.mapNotNull { id -> apps.find { it.id == id } }
        return pinned.ifEmpty { apps.take(3) }
    }

    private fun section(title: Int, body: View) = column().apply {
        addView(heading(title))
        addView(body)
    }

    private fun grid(devices: List<DeviceConfig>) = column().apply {
        // Internet ocupa toda la fila para mostrar su gráfico; lo demás va de a dos.
        val (wide, rest) = devices.partition { it.type == "internet" }
        (wide.map(::listOf) + rest.chunked(2)).forEachIndexed { i, pair ->
            addView(line().apply {
                pair.forEachIndexed { j, d -> addView(card(d), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (j > 0) marginStart = dp(8) }) }
                if (pair.size == 1 && pair[0].type != "internet") addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(8) })
            }, height(88, 8, i))
        }
    }

    private fun list(devices: List<DeviceConfig>, height: Int) = column().apply {
        devices.forEachIndexed { i, d -> addView(row(d), LinearLayout.LayoutParams(MATCH_PARENT, height).apply { if (i > 0) topMargin = dp(5) }) }
    }

    /** Alto fijo por fila; crece poco con el texto grande para que las seis filas entren en la pantalla. */
    private fun height(size: Int, gap: Int, index: Int) =
        LinearLayout.LayoutParams(MATCH_PARENT, dp((size * look.scale.coerceIn(1f, 1.2f)).toInt())).apply { if (index > 0) topMargin = dp(gap) }

    private fun card(d: DeviceConfig): View = column().apply {
        setPadding(dp(13), dp(9), dp(13), dp(9))
        button("dev:" + d.id) { show(d) }
        val dot = View(context)
        val chart = Chart(context, look, getString(R.string.hour_ago), getString(R.string.now))
        addView(line().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(icon(deviceIcon(d), look.dim), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(9) })
            addView(column().apply {
                addView(text(13f, look.ink, d.name, look.bold))
                addView(text(10.5f, look.dim, getString(typeName(d.type))))
            }, weighted(1f))
            addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)))
        })
        addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        val values = line()
        addView(values)
        if (d.type == "internet") {
            // Las medidas quedan a la izquierda y el gráfico, a la derecha.
            val left = column()
            while (childCount > 0) { val v = getChildAt(0); val p = v.layoutParams; removeViewAt(0); left.addView(v, p) }
            orientation = LinearLayout.HORIZONTAL
            addView(left, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(chart, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = dp(20) })
        }
        cards[d.id] = { r ->
            dot.background = circle(color(r.state))
            chart.show(r.trend["download"].orEmpty(), r.trend["upload"].orEmpty(), r.state == State.STALE)
            measures(values, d, r)
        }
    }

    private fun measures(values: LinearLayout, d: DeviceConfig, r: Reading) {
        val measured = r.metrics.isNotEmpty() && (r.state == State.OK || r.state == State.STALE)
        val items = if (measured) r.metrics.map { it.value to getString(metricName(it.label)) } else listOf(stateText(r) to "")
        // Reutiliza los textos si la forma no cambió: evita rehacer la pantalla en cada lectura.
        if (values.childCount != items.size) {
            values.removeAllViews()
            items.forEach { _ ->
                values.addView(column().apply { addView(text(15f * minOf(1f, 1.2f / look.scale), look.ink, "", look.bold)); addView(text(10.5f, look.dim)); setPadding(0, 0, dp(5), 0) }, weighted(1f))
            }
        }
        items.forEachIndexed { i, (value, label) ->
            val cell = values.getChildAt(i) as ViewGroup
            (cell.getChildAt(0) as TextView).run { text = value; setTextColor(tint(if (r.state == State.OK) look.ink else color(r.state))) }
            (cell.getChildAt(1) as TextView).run {
                text = label
                if (d.type == "internet") setTextColor(tint(lineColor(r.metrics.getOrNull(i)?.label.takeIf { r.state == State.OK })))
            }
        }
    }

    private fun row(d: DeviceConfig): View = line().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(12), 0)
        button("dev:" + d.id) { show(d) }
        val picture = icon(deviceIcon(d), look.dim)
        addView(picture, LinearLayout.LayoutParams(dp(17), dp(17)).apply { marginEnd = dp(10) })
        val more = text(10f, look.dim)
        addView(column().apply { addView(text(12.5f, look.ink, d.name, look.bold)); addView(more) }, weighted(1f))
        val status = text(11f, look.ink)
        val mark = icon(R.drawable.ic_check, look.ok)
        addView(status, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8); marginEnd = dp(8) })
        addView(mark, LinearLayout.LayoutParams(dp(14), dp(14)))
        var alarmed: Boolean? = null
        cards[d.id] = { r ->
            val bad = r.state == State.DOWN || r.state == State.ERROR
            if (bad != alarmed) {
                alarmed = bad
                background = if (bad) focusable(look.alarm, look.bad) else focusable()
                picture.imageTintList = tint(if (bad) look.bad else look.dim)
            }
            val known = if (r.state == State.OK || r.state == State.STALE) summary(d, r) else emptyList()
            more.text = if (bad) stateText(r) else known.getOrNull(1) ?: getString(typeName(d.type))
            more.setTextColor(tint(if (bad) look.ink else look.dim))
            status.text = if (bad) "" else known.firstOrNull() ?: stateText(r)
            status.setTextColor(tint(if (r.state == State.OK) look.ink else color(r.state)))
            // La marca también distingue el estado para quien confunde el rojo y el verde.
            mark.setImageResource(if (bad) R.drawable.ic_close else R.drawable.ic_check)
            mark.imageTintList = tint(color(r.state))
            mark.visibility = if (bad || r.state == State.OK) View.VISIBLE else View.INVISIBLE
        }
    }

    /** Las dos medidas más útiles de cada tipo de equipo, la principal primero. */
    private fun summary(d: DeviceConfig, r: Reading): List<String> {
        val wanted = when (d.type) {
            "adguard" -> listOf("latency", "blocked", "queries")
            "mikrotik", "router" -> listOf("leases", "cpu", "memory")
            "nas", "storage" -> listOf("disk", "temperature", "cpu")
            "qbittorrent" -> listOf("download", "torrents")
            "node", "vm" -> listOf("memory", "cpu", "disk")
            else -> listOf("containers", "cpu", "memory", "disk", "temperature", "download")
        }
        return wanted.mapNotNull { label ->
            val value = r.metrics.find { it.label == label }?.value ?: return@mapNotNull null
            when (label) {
                "containers" -> getString(R.string.containers_up, value)
                "download" -> "↓ $value"
                "latency", "temperature" -> value
                "memory" -> getString(R.string.metric_ram) + " " + value
                "cpu", "disk" -> getString(metricName(label)) + " " + value
                else -> value + " " + getString(metricName(label)).lowercase()
            }
        }
    }

    private fun allApps() = page(R.string.apps) {
        apps.chunked(COLUMNS).forEach { part ->
            addView(line().apply {
                part.forEach { addView(appTile(it, true), LinearLayout.LayoutParams(0, dp(92), 1f).apply { setMargins(0, 0, dp(8), dp(8)) }) }
                repeat(COLUMNS - part.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginEnd = dp(8) }) }
            })
        }
    }

    /** El QR lleva la dirección y el PIN: abre el control en el celular sin escribir nada. */
    private fun phone() = page(R.string.phone_title) {
        withCode {
                listOf(R.string.phone_step1, R.string.phone_step2, R.string.phone_step3).forEachIndexed { i, step ->
                    addView(text(15f, look.ink, "${i + 1}. " + getString(step)).apply { maxLines = 3; setPadding(0, 0, 0, dp(12)) })
                }
                address = text(15f, look.ink, "", look.bold).also { it.maxLines = 3; it.setLineSpacing(0f, 1.35f); addView(it) }
                addView(text(12.5f, look.dim, getString(R.string.phone_family)).apply { maxLines = 4; setPadding(0, dp(14), 0, dp(18)) })
                addView(iconTile(R.drawable.ic_gear, getString(R.string.diagnostics_open), "diagnostics") { go(if (panel.access.configured) Page.LOCK else Page.SETUP) }, LinearLayout.LayoutParams(dp(260), dp(48)))
        }
    }

    private fun LinearLayout.withCode(side: LinearLayout.() -> Unit) = addView(line().apply {
        code = ImageView(context).apply { contentDescription = getString(R.string.phone_title) }.also {
            addView(it, LinearLayout.LayoutParams(dp(QR), dp(QR)).apply { marginEnd = dp(36) })
        }
        addView(column().apply(side), weighted(1f))
    })

    // --- Asistente inicial ---

    private class Permission(val name: Int, val help: Int, val done: Boolean, val required: Boolean = false, val ask: () -> Unit)

    /** Lo que se puede conceder desde la propia TV. Lo que el fabricante bloquee queda para ADB. */
    private fun permissions() = listOfNotNull(
        // En varios Google TV, el botón Inicio abre el launcher de Google aunque el nuestro esté definido como inicio.
        Permission(R.string.enable_home_key, R.string.home_key_help, HomeKeyService.running, required = true) { open(ACTION_ACCESSIBILITY_SETTINGS) },
        Permission(R.string.set_home, R.string.set_home_help, Device.homePackage(this) == packageName) { askHome() },
        Permission(R.string.stay_awake, R.string.stay_awake_help, getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) { askAwake() },
        if (Build.VERSION.SDK_INT < 26) null
        else Permission(R.string.install_updates, R.string.install_updates_help, Updater.get(this).trusted()) {
            open(Intent(ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        },
    )

    @SuppressLint("BatteryLife") // sin esto, el control web no responde con la TV en reposo
    private fun askAwake() = open(Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))

    private fun askHome() {
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = getSystemService(RoleManager::class.java)
            if (roles?.isRoleAvailable(RoleManager.ROLE_HOME) == true) try {
                @Suppress("DEPRECATION") startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), 1)
                return
            } catch (e: Exception) {} // algunas TV anuncian la opción pero no traen la pantalla
        }
        open(ACTION_HOME_SETTINGS)
    }

    private fun turn(next: Int) {
        step = next
        problem = ""
        moved = false
        render()
    }

    private fun finishWelcome() {
        panel.store.update { c -> c.copy(settings = c.settings.copy(welcomed = true)) }
        typed.clear()
        step = 0
        go(Page.HOME)
        Updater.get(this).shown(this)
    }

    private fun welcome(): View {
        val titles = listOf(R.string.welcome_permissions, R.string.welcome_server, R.string.welcome_user, R.string.welcome_phone)
        val content = column().apply {
            setPadding(dp(60), dp(28), dp(60), dp(28))
            addView(text(12f, look.ok, getString(R.string.welcome_step, step + 1, titles.size), look.bold))
            addView(text(21f, look.ink, getString(titles[step]), look.bold).apply { setPadding(0, dp(6), 0, dp(14)) })
            when (step) { 0 -> welcomePermissions(); 1 -> welcomeServer(); 2 -> welcomeUser(); else -> welcomePhone() }
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; isFocusable = false; clipChildren = false; addView(content) }
        return if (step < 3) withSmallCode(content, scroll) else scroll
    }

    private fun LinearLayout.welcomePermissions() {
        paragraph(getString(R.string.welcome_permissions_help))
        permissions().forEach { p ->
            addView(line().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                button("ask:" + p.name) { p.ask() }
                addView(column().apply {
                    addView(text(14f, look.ink, getString(p.name), look.bold))
                    addView(text(11.5f, look.dim, getString(p.help)).apply { maxLines = 2 })
                }, weighted(1f))
                addView(text(12.5f, if (p.done) look.ok else look.warn, getString(if (p.done) R.string.granted else if (p.required) R.string.required else R.string.grant), look.bold).apply { setPadding(dp(14), 0, 0, 0) })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        }
        buttons(R.string.next to { turn(1) })
        paragraph(getString(R.string.welcome_adb))
    }

    private fun LinearLayout.welcomeServer() {
        paragraph(getString(R.string.welcome_server_help))
        addView(line().apply {
            for ((value, name) in listOf("ha" to R.string.home_assistant, "homepage" to R.string.homepage)) addView(
                iconTile(if (kind == value) R.drawable.ic_check else R.drawable.ic_server, getString(name), "kind:$value") { kind = value; render() },
                LinearLayout.LayoutParams(dp(200), dp(44)).apply { marginEnd = dp(10) })
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        field("address:$kind", getString(R.string.server_address), if (kind == "ha") "192.168.1.10:8123" else "192.168.1.10:3000", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        problemLine()
        buttons(R.string.connect to { work { panel.api.handle("POST homepage/find", mapOf("kind" to kind, "address" to typed["address:$kind"].orEmpty())); 2 } },
            R.string.later to { turn(2) })
    }

    private fun LinearLayout.welcomeUser() {
        if (panel.access.configured) {
            paragraph(getString(R.string.welcome_user_ready, panel.access.user))
            buttons(R.string.next to { turn(3) })
            return
        }
        paragraph(getString(R.string.welcome_user_help))
        field("user", getString(R.string.user), "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        // Una al lado de la otra: apiladas, la segunda queda fuera de la pantalla en algunas TV.
        addView(line().apply {
            fun half(add: LinearLayout.() -> Unit) = addView(column().apply(add), weighted(1f).apply { marginEnd = dp(12) })
            half { field("password", getString(R.string.password), getString(R.string.password_hint), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) }
            half { field("again", getString(R.string.password_again), "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) }
        })
        problemLine()
        buttons(R.string.create to {
            if (typed["password"] != typed["again"]) { problem = getString(R.string.error_passwords); render() }
            else work { panel.access.change(typed["user"].orEmpty(), typed["password"].orEmpty()); typed -= listOf("password", "again"); 3 }
        })
    }

    private fun LinearLayout.welcomePhone() = withCode {
        paragraph(getString(R.string.phone_step1))
        paragraph(getString(R.string.phone_step2))
        paragraph(getString(R.string.welcome_phone_help))
        address = text(14f, look.ink, "", look.bold).also { it.maxLines = 3; it.setLineSpacing(0f, 1.35f); addView(it) }
        buttons(R.string.finish to { finishWelcome() })
    }

    /** Hace algo lento fuera de la pantalla y avanza al paso que devuelva, o muestra por qué falló. */
    private fun work(done: (Int) -> Unit = ::turn, run: () -> Int) {
        if (busy) return
        busy = true
        problem = getString(R.string.working)
        render()
        thread {
            val (next, error) = try { run() to "" } catch (e: Exception) { step to failText((e as? Fail)?.code) }
            main.post {
                busy = false
                if (error.isEmpty()) done(next) else { problem = error; render() }
            }
        }
    }

    private fun failText(code: String?) = getString(when (code) {
        "bad_address" -> R.string.error_address
        "ha_down", "homepage_down" -> R.string.error_no_server
        "not_ha", "not_homepage" -> R.string.error_not_server
        "need_user" -> R.string.error_user
        "short_password" -> R.string.error_password
        "wrong_password" -> R.string.error_wrong_password
        "locked" -> R.string.error_locked
        else -> R.string.error_other
    })

    private fun LinearLayout.paragraph(value: String) =
        addView(text(13f, look.dim, value).apply { maxLines = 6; setLineSpacing(0f, 1.2f); setPadding(0, 0, 0, dp(12)) })

    private fun LinearLayout.problemLine() {
        if (problem.isNotEmpty()) addView(text(13f, if (busy) look.dim else look.bad, problem, look.bold).apply { maxLines = 3; setPadding(0, 0, 0, dp(10)) })
    }

    private fun LinearLayout.buttons(vararg list: Pair<Int, () -> Unit>) = addView(line().apply {
        list.forEachIndexed { i, (label, run) ->
            addView(text(14f, look.ink, getString(label), look.bold).apply {
                gravity = Gravity.CENTER
                button(if (i == 0) NEXT else "later", run)
            }, LinearLayout.LayoutParams(dp(170), dp(46)).apply { marginEnd = dp(10) })
        }
    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(12) })

    private fun LinearLayout.field(key: String, label: String, hint: String, type: Int) {
        addView(text(12f, look.dim, label).apply { setPadding(0, 0, 0, dp(4)) })
        addView(EditText(context).apply {
            style(14f, look.ink, look.regular)
            setSingleLine()
            inputType = type // después de setSingleLine, que si no muestra la contraseña
            typeface = look.regular // el tipo de contraseña cambia la letra
            this.hint = hint
            setHintTextColor(look.off)
            setText(typed[key].orEmpty())
            setSelection(text.length)
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setPadding(dp(14), 0, dp(14), 0)
            tag = key
            contentDescription = label
            background = StateListDrawable().apply { // no se invierte: el cursor dejaría de verse
                addState(intArrayOf(android.R.attr.state_focused), shape(look.focus, look.ink, 3))
                addState(intArrayOf(), shape(look.card, look.edge, 1))
            }
            setTextColor(look.ink)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(value: Editable) { typed[key] = value.toString() }
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            })
        }, LinearLayout.LayoutParams(dp(320), dp(44)).apply { bottomMargin = dp(12) })
    }

    /** Los permisos y el asistente son solo para el administrador; el QR y el control siguen a la vista de todos. */
    private fun lock() = page(R.string.lock_title) {
        paragraph(getString(R.string.lock_help, panel.access.user))
        field("unlock", getString(R.string.password), "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        problemLine()
        buttons(R.string.enter to { work({ if (page == Page.LOCK) go(Page.SETUP) }) { panel.access.verify(null, typed["unlock"].orEmpty()); step } })
    }

    private fun setup() = page(R.string.diagnostics) {
        diagnostics = text(13f, look.dim).also { it.maxLines = 8; it.setLineSpacing(0f, 1.25f); addView(it) }
        addView(line().apply {
            fun add(label: Int, action: String) = addView(iconTile(R.drawable.ic_gear, getString(label), action) { open(action) },
                LinearLayout.LayoutParams(dp(240), dp(48)).apply { marginEnd = dp(8) })
            add(R.string.set_home, ACTION_HOME_SETTINGS)
            add(R.string.enable_home_key, ACTION_ACCESSIBILITY_SETTINGS)
            add(R.string.tv_settings, ACTION_SETTINGS)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })
        addView(iconTile(R.drawable.ic_check, getString(R.string.welcome_again), "again") { step = 0; go(Page.WELCOME) },
            LinearLayout.LayoutParams(dp(240), dp(48)).apply { topMargin = dp(8) })
    }

    private fun page(title: Int, name: String = getString(title), fill: LinearLayout.() -> Unit): View {
        val content = column().apply {
            setPadding(dp(40), dp(24), dp(40), dp(24))
            addView(line().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(text(20f, look.ink, name, look.bold), weighted(1f))
                addView(text(12f, look.ink, getString(R.string.back), look.bold).apply {
                    setPadding(dp(16), dp(8), dp(16), dp(8)); button(FIRST) { back() }
                })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(16) })
            fill()
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; isFocusable = false; addView(content) }
        return if (page == Page.PHONE) scroll else withSmallCode(content, scroll)
    }

    // --- Datos en pantalla ---

    private fun reading(id: String) = if (demo()) Demo.reading(id, SystemClock.elapsedRealtime() / 1000) else panel.monitor.reading(id)

    /** Los que fallan van primero; el resto conserva el orden elegido en la web. */
    private fun sorted(devices: List<DeviceConfig>) = devices.sortedBy { if (reading(it.id).state in listOf(State.DOWN, State.ERROR)) 0 else 1 }

    private fun refreshCards() {
        if (page == Page.HOME && order != visible().map { it.id }) return render()
        val readings = cards.mapValues { (id, _) -> reading(id) }
        cards.forEach { (id, show) -> show(readings.getValue(id)) }
        refreshNotice(readings.values.count { it.state == State.DOWN })
    }

    private fun refreshNotice(down: Int) {
        val notice = notice ?: return
        val servers = panel.store.config.active
        val failed = servers.filter { panel.monitor.problem(it.kind) != null }
        val name = getString(if (failed.firstOrNull()?.kind == "homepage") R.string.homepage else R.string.home_assistant)
        val answered = failed.firstOrNull()?.let { panel.monitor.answered(it.kind) } ?: 0L
        val fallen = resources.getQuantityString(R.plurals.devices_down, down, down) to look.bad
        val (message, color) = when {
            demo() -> getString(R.string.demo_data) to look.warn
            panel.monitor.fallback -> getString(R.string.server_fallback, name) to look.warn
            // Mientras otro servidor responda, importa más qué equipos cayeron.
            down > 0 && failed.size < servers.size -> "" to 0
            failed.isNotEmpty() -> (if (answered == 0L) getString(R.string.server_problem, name)
                else getString(R.string.server_stale, name, DateFormat.getTimeFormat(this).format(answered))) to look.warn
            else -> "" to 0 // los caídos ya se ven primero en la lista
        }
        notice.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        if (notice.text.toString() == message) return
        notice.text = message
        notice.setTextColor(color)
        notice.background = shape(0, color, 1)
    }

    private fun refreshHeader() {
        val ip = ControlService.addresses().firstOrNull()
        val port = ControlService.port
        val ready = ip != null && port != 0
        address?.text = when {
            ip == null -> getString(if (page != Page.HOME) R.string.web_no_network else R.string.configure_offline)
            port == 0 -> getString(R.string.web_starting)
            else -> getString(R.string.phone_manual, "http://$ip:$port", ControlService.pin(this))
        }
        code?.visibility = if (ready) View.VISIBLE else View.GONE
        // En mayúsculas y sin otros signos, el código tiene menos puntos y se lee de más lejos.
        // P abre el control. Al terminar el asistente, C lleva directo a la configuración, que igual pide la contraseña.
        if (ready) showCode("HTTP://$ip:$port/" + (if (page == Page.WELCOME && step == 3) "C" else "P") + ControlService.pin(this))
        if (diagnostics == null) return
        val home = Device.homePackage(this)
        val info = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        diagnostics?.text = listOf(
            getString(R.string.diag_device, "${Build.MANUFACTURER} ${Build.MODEL}", Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
            getString(R.string.diag_home, if (home == packageName) getString(R.string.app_name) else home ?: getString(R.string.diag_home_unset)),
            getString(if (HomeKeyService.running) R.string.diag_key_on else R.string.diag_key_off) + (HomeKeyService.lastKey?.let { " ($it)" } ?: ""),
            getString(R.string.diag_inputs, inputs.size),
            getString(R.string.free_ram, Formatter.formatShortFileSize(this, info.availMem)) + ", " + getString(R.string.free_storage, Formatter.formatShortFileSize(this, StatFs(filesDir.path).availableBytes)),
        ).joinToString("\n")
    }

    private fun showCode(link: String) {
        val view = code ?: return
        if (link == coded) return
        coded = link
        val qr = QrCode.encodeText(link, QrCode.Ecc.LOW) // sube sola la corrección si entra en el mismo tamaño
        // Cada punto se amplía sin suavizar; el margen blanco es parte del código.
        val size = qr.size + 2 * QUIET
        val image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        for (y in 0 until size) for (x in 0 until size) image.setPixel(x, y, if (qr.getModule(x - QUIET, y - QUIET)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        view.setImageDrawable(BitmapDrawable(resources, image).apply { setFilterBitmap(false); setAntiAlias(false) })
    }

    private fun color(state: State) = when (state) { State.OK -> look.ok; State.WAITING, State.STOPPED, State.STALE -> look.off; else -> look.bad }

    private fun stateText(r: Reading) = if (r.state == State.DOWN && r.since > 0)
        getString(R.string.state_down_since, HomeAssistantClient.duration(maxOf(60, System.currentTimeMillis() / 1000 - r.since))) else getString(when {
        r.state == State.OK -> R.string.state_ok
        r.state == State.DOWN -> R.string.state_down
        r.state == State.STOPPED -> R.string.state_stopped
        r.state == State.WAITING -> R.string.state_waiting
        r.error == "bad_login" -> R.string.error_bad_login
        r.state == State.STALE || r.error in Server.ERRORS || r.error == "missing" -> R.string.state_no_data
        r.error == "cert_changed" -> R.string.error_cert_changed
        else -> R.string.error_other
    })

    private fun metricName(key: String) = when (key) {
        "queries" -> R.string.metric_queries; "blocked" -> R.string.metric_blocked; "uptime" -> R.string.metric_uptime
        "cpu" -> R.string.metric_cpu; "memory" -> R.string.metric_memory; "leases" -> R.string.metric_leases
        "torrents" -> R.string.metric_torrents; "download" -> R.string.metric_download; "upload" -> R.string.metric_upload
        "disk" -> R.string.metric_disk; "temperature" -> R.string.metric_temperature; "containers" -> R.string.metric_containers
        else -> R.string.metric_latency
    }

    private fun typeName(type: String) = when (type) {
        "mikrotik" -> R.string.type_mikrotik; "adguard" -> R.string.type_adguard; "qbittorrent" -> R.string.type_qbittorrent
        "ping" -> R.string.type_ping; "service", "other" -> R.string.type_service
        "internet" -> R.string.type_internet; "router" -> R.string.type_router; "node" -> R.string.type_node; "nas" -> R.string.type_nas
        "vm" -> R.string.type_vm; "container", "docker" -> R.string.type_container; "camera" -> R.string.type_camera; "storage" -> R.string.metric_disk; else -> R.string.type_port
    }

    /** Los equipos vigilados por puerto se distinguen por su nombre. */
    private fun deviceIcon(d: DeviceConfig) = when (d.type) {
        "mikrotik", "router" -> R.drawable.ic_router
        "adguard" -> R.drawable.ic_shield
        "qbittorrent" -> R.drawable.ic_download
        "internet" -> R.drawable.ic_globe
        "container", "docker" -> R.drawable.ic_box
        "camera" -> R.drawable.ic_camera
        else -> when {
            Regex("c[aá]m|nvr|dvr|dahua|hikvision", RegexOption.IGNORE_CASE).containsMatchIn(d.name) -> R.drawable.ic_camera
            Regex("ftp|filezilla", RegexOption.IGNORE_CASE).containsMatchIn(d.name) -> R.drawable.ic_folder
            d.type == "ping" -> R.drawable.ic_globe
            d.name.contains("docker", true) -> R.drawable.ic_box
            else -> R.drawable.ic_server
        }
    }

    // --- Acciones ---

    private fun open(action: String) = open(Intent(action))

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) { // ActivityNotFoundException o SecurityException, según el fabricante
            Toast.makeText(this, getString(R.string.cannot_open, e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    // El launcher es la raíz: Atrás vuelve a la primera pantalla, pero no la cierra.
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
        keyCode == KeyEvent.KEYCODE_BACK || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode != KeyEvent.KEYCODE_BACK) return super.onKeyUp(keyCode, event)
        back()
        return true
    }

    private fun back() {
        when (page) {
            Page.WELCOME -> if (step > 0) turn(step - 1) else if (panel.store.config.settings.welcomed) go(Page.HOME)
            Page.LOCK, Page.SETUP -> go(Page.PHONE)
            Page.CAMERA -> { go(Page.HOME); root.findViewWithTag<View?>("camera:$camera")?.requestFocus() }
            Page.DETAIL -> { go(Page.HOME); root.findViewWithTag<View?>("dev:" + detail?.id)?.requestFocus() }
            else -> go(Page.HOME)
        }
    }

    // --- Piezas ---

    private fun appTile(app: AppEntry, named: Boolean): View = column().apply {
        contentDescription = app.label
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(6), dp(6), dp(6))
        button(app.id) { open(app.launch) }
        // La misma imagen puede estar en dos pantallas; cada vista necesita su copia.
        val image = app.image.constantState?.newDrawable(resources) ?: app.image
        val picture = ImageView(context).apply { setImageDrawable(image); scaleType = ImageView.ScaleType.FIT_CENTER }
        if (named || app.isBanner) addView(picture, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        else {
            orientation = LinearLayout.HORIZONTAL
            addView(picture, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(6) })
            addView(text(11f, look.ink, app.label, look.bold), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 1f))
        }
        if (named) addView(text(11f, look.ink, app.label).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
    }

    private fun iconTile(image: Int, label: String, tag: String, run: () -> Unit): View = line().apply {
        gravity = Gravity.CENTER
        setPadding(dp(4), 0, dp(4), 0)
        button(tag, run)
        addView(icon(image, look.ink), LinearLayout.LayoutParams(dp(17), dp(17)).apply { marginEnd = dp(5) })
        addView(text(12f * minOf(1f, 1.15f / look.scale), look.ink, label, look.bold)) // con texto grande no cabría
    }

    private fun icon(image: Int, tint: Int) = ImageView(this).apply { setImageResource(image); imageTintList = tint(tint); isDuplicateParentStateEnabled = true }

    private fun View.button(id: String, run: () -> Unit) {
        tag = id
        isFocusable = true
        isClickable = true
        background = focusable()
        isDuplicateParentStateEnabled = false
        if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        setOnClickListener { run() }
        // El foco se nota de lejos: la tarjeta crece un poco y pasa por encima de las vecinas.
        setOnFocusChangeListener { v, focused ->
            val grow = if (v.width > 0) 1f + dp(6).toFloat() / maxOf(v.width, v.height) else 1f
            v.animate().scaleX(if (focused) grow else 1f).scaleY(if (focused) grow else 1f)
                .translationZ(if (focused) dp(6).toFloat() else 0f).setDuration(130).start()
        }
    }

    /** La tarjeta con el foco se invierte: fondo claro y letra oscura, o al revés. */
    private fun focusable(fill: Int = look.card, edge: Int = look.edge) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), shape(look.ink, look.ink, 1))
        addState(intArrayOf(), shape(fill, edge, 1))
    }

    /** Para lo que no puede invertirse: las cámaras y el QR. */
    private fun ring() = StateListDrawable().apply {
        // Blanco con un filo oscuro a cada lado: se distingue sobre cualquier imagen.
        addState(intArrayOf(android.R.attr.state_focused), LayerDrawable(arrayOf(shape(0, 0xFF000000.toInt(), RING), InsetDrawable(shape(0, 0xFFFFFFFF.toInt(), RING - 2), dp(1)))))
        addState(intArrayOf(), shape(0, 0, 0))
    }

    /** Color que se invierte junto con la tarjeta. */
    private fun tint(color: Int) = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(look.ground, color))

    private fun shape(fill: Int, edge: Int, width: Int): Drawable = GradientDrawable().apply {
        cornerRadius = dp(7).toFloat()
        setColor(fill)
        if (width > 0) setStroke(dp(width), edge)
    }

    private fun circle(fill: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }

    private fun column() = line().apply { orientation = LinearLayout.VERTICAL }

    /** Sin recorte, para que la tarjeta con foco pueda crecer. */
    private fun line() = LinearLayout(this).apply { isDuplicateParentStateEnabled = true; clipChildren = false; clipToPadding = false }

    private fun weighted(weight: Float) = LinearLayout.LayoutParams(0, WRAP_CONTENT, weight)

    private fun heading(label: Int) = text(13f, look.ink, getString(label), look.bold).apply { setPadding(0, 0, 0, dp(6)) }

    private fun text(size: Float, color: Int, value: String = "", face: android.graphics.Typeface = look.regular) = TextView(this).apply {
        style(size, color, face)
        text = value
        isDuplicateParentStateEnabled = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun TextView.style(size: Float, color: Int, face: android.graphics.Typeface) {
        textSize = size * look.scale
        setTextColor(tint(color))
        typeface = face
        includeFontPadding = false
        setLineSpacing(0f, 1.1f)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val COLUMNS = 6
        private const val WIDTH = 880
        private const val QR = 330
        /** 31 puntos de 4 dp: 25 del código y 3 de margen a cada lado. */
        private const val SMALL_QR = 124
        private const val QUIET = 3
        /** Marco del foco alrededor de las cámaras y del QR. */
        private const val RING = 5
        /** Dónde empieza lo que está debajo de la fila de apps, y cuánto miden la franja de Internet y la lista. */
        private const val CONTENT_TOP = 132
        private const val STRIP = 64
        private const val ROWS = 7
        private const val FIRST = "first"
        private const val NEXT = "next"
        @Volatile var visible = false
    }
}
