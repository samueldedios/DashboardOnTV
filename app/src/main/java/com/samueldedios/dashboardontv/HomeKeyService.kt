// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/** Captura solo el botón Inicio; las demás teclas pasan sin tocarse. También ejecuta teclas básicas para el control web. */
class HomeKeyService : AccessibilityService() {
    override fun onKeyEvent(event: KeyEvent): Boolean {
        // Algunos controles (Xiaomi, por ejemplo) envían ALL_APPS en lugar de HOME.
        if (event.keyCode != KeyEvent.KEYCODE_HOME && event.keyCode != KeyEvent.KEYCODE_ALL_APPS) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            lastKey = KeyEvent.keyCodeToString(event.keyCode)
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
        return true
    }

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }

    fun press(name: String): Boolean = when {
        name == "atras" -> performGlobalAction(GLOBAL_ACTION_BACK)
        name == "encender" -> Build.VERSION.SDK_INT >= 28 && performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        Build.VERSION.SDK_INT < 33 -> false
        name == "arriba" -> performGlobalAction(GLOBAL_ACTION_DPAD_UP)
        name == "abajo" -> performGlobalAction(GLOBAL_ACTION_DPAD_DOWN)
        name == "izquierda" -> performGlobalAction(GLOBAL_ACTION_DPAD_LEFT)
        name == "derecha" -> performGlobalAction(GLOBAL_ACTION_DPAD_RIGHT)
        name == "ok" -> performGlobalAction(GLOBAL_ACTION_DPAD_CENTER)
        else -> false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    companion object {
        @Volatile var instance: HomeKeyService? = null
        val running get() = instance != null
        @Volatile var lastKey: String? = null
    }
}
