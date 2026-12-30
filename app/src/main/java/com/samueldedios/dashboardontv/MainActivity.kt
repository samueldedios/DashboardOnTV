// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var control: TextView
    private lateinit var inputsRow: LinearLayout
    private lateinit var appsGrid: LinearLayout
    private var inputCount = 0
    private var loading = 0
    private var shown: List<String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = column().apply { setPadding(dp(48), dp(27), dp(48), dp(27)) }
        status = text(14f, "#B6BCC6")
        inputsRow = column()
        appsGrid = column()
        control = text(18f, "#E5E7EB")
        page.addView(title(R.string.web_title))
        page.addView(control)
        page.addView(title(R.string.diagnostics))
        page.addView(status)
        page.addView(row(listOf(
            action(getString(R.string.set_home)) { open(Settings.ACTION_HOME_SETTINGS) },
            action(getString(R.string.enable_home_key)) { open(Settings.ACTION_ACCESSIBILITY_SETTINGS) },
            action(getString(R.string.settings)) { open(Settings.ACTION_SETTINGS) },
        )))
        page.addView(title(R.string.inputs))
        page.addView(inputsRow)
        page.addView(title(R.string.apps))
        page.addView(appsGrid)
        setContentView(ScrollView(this).apply { addView(page) })
    }

    override fun onResume() {
        super.onResume()
        visible = true
        val service = Intent(this, ControlService::class.java)
        runCatching { if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service) }
        showStatus()
        load()
        control.postDelayed(::showStatus, 1500) // la web tarda un momento en iniciar
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    /** Lee apps y entradas fuera del hilo de pantalla: en equipos lentos tarda. */
    private fun load() {
        val turn = ++loading
        thread {
            val inputs = Device.inputs(this)
            val apps = Device.apps(this)
            runOnUiThread {
                if (turn != loading || isDestroyed) return@runOnUiThread
                val now = inputs.map { it.open.dataString.orEmpty() + it.label } + apps.map { it.launch.component.toString() + it.label }
                inputCount = inputs.size
                showStatus()
                if (now == shown) return@runOnUiThread // conserva el foco si nada cambió
                shown = now
                fill(inputsRow, inputs.map { i -> action(i.label) { open(i.open) } })
                if (inputs.isEmpty()) inputsRow.addView(text(14f, "#B6BCC6").apply {
                    text = getString(R.string.no_inputs)
                })
                fill(appsGrid, apps.map(::tile))
            }
        }
    }

    private fun showStatus() {
        val address = ControlService.addresses().firstOrNull()
        control.text = when {
            ControlService.port == 0 -> getString(R.string.web_starting)
            address == null -> getString(R.string.web_no_network)
            else -> getString(R.string.web_open, "http://$address:${ControlService.port}", ControlService.pin(this))
        }
        val home = Device.homePackage(this)
        status.text = listOf(
            getString(R.string.diag_device, "${Build.MANUFACTURER} ${Build.MODEL}", Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
            getString(R.string.diag_home, if (home == packageName) getString(R.string.app_name) else home ?: getString(R.string.diag_home_unset)),
            getString(if (HomeKeyService.running) R.string.diag_key_on else R.string.diag_key_off) +
                (HomeKeyService.lastKey?.let { " ($it)" } ?: ""),
            getString(R.string.diag_inputs, inputCount),
        ).joinToString("\n")
    }

    private fun open(action: String) = open(Intent(action))

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) { // ActivityNotFoundException o SecurityException, según el fabricante
            Toast.makeText(this, getString(R.string.cannot_open, e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    // El launcher es la raíz: Atrás no debe cerrarlo.
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
        keyCode == KeyEvent.KEYCODE_BACK || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean =
        keyCode == KeyEvent.KEYCODE_BACK || super.onKeyUp(keyCode, event)

    private fun tile(app: AppEntry): View = column().apply {
        clickable { open(app.launch) }
        setPadding(dp(8), dp(8), dp(8), dp(8))
        addView(ImageView(context).apply {
            setImageDrawable(app.image)
            scaleType = if (app.isBanner) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(72)))
        addView(text(12f, "#E5E7EB").apply {
            text = app.label
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(0, dp(6), 0, 0)
        })
    }

    private fun action(label: String, run: () -> Unit): View = text(14f, "#E5E7EB").apply {
        text = label
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(12), dp(12), dp(12))
        clickable(run)
    }

    private fun View.clickable(run: () -> Unit) {
        isFocusable = true
        isClickable = true
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), card("#3A4150", "#10B981"))
            addState(intArrayOf(), card("#262A31", "#262A31"))
        }
        setOnClickListener { run() }
    }

    private fun card(fill: String, edge: String) = GradientDrawable().apply {
        cornerRadius = dp(6).toFloat()
        color = ColorStateList.valueOf(Color.parseColor(fill))
        setStroke(dp(2), Color.parseColor(edge))
    }

    private fun fill(target: LinearLayout, views: List<View>) {
        target.removeAllViews()
        views.chunked(COLUMNS).forEach { target.addView(row(it)) }
    }

    /** Fila de ancho fijo: los huecos se rellenan para que todas las tarjetas midan igual. */
    private fun row(views: List<View>) = LinearLayout(this).apply {
        (views + List(COLUMNS - views.size) { View(context) }).forEach {
            addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun title(label: Int) = text(20f, "#FFFFFF").apply {
        text = getString(label)
        setPadding(dp(4), dp(16), 0, dp(6))
    }

    private fun text(size: Float, color: String) = TextView(this).apply {
        textSize = size
        setTextColor(Color.parseColor(color))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val COLUMNS = 6
        @Volatile var visible = false
    }
}
