// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Lo que comparten la pantalla y la web. */
class Panel private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("panel", Context.MODE_PRIVATE)
    val store = Store(load()) { prefs.edit().putString("config", it.toJson(Vault::seal)).apply() }
    private val client = Sources()
    /** Los accesos a la web. Los comparten el servicio y el asistente inicial. */
    val access = Access(object : Access.Memory {
        private val control = context.getSharedPreferences("control", Context.MODE_PRIVATE)
        override var pin get() = ControlService.pin(context); set(value) = control.edit().putString("pin", value).apply()
        override var admin get() = control.getString("admin", "")!!; set(value) = control.edit().putString("admin", value).apply()
        override var tokens: Set<String>
            get() = control.getStringSet("tokens", emptySet())!!.toSet()
            set(value) = control.edit().putStringSet("tokens", value).apply()
    })
    val monitor = Monitor(store, client, Probe::run)
    val api = ConfigApi(store, monitor, client, Probe::run)

    private fun load(): Config = prefs.getString("config", null)?.let { runCatching { Config.parse(it, Vault::open) }.getOrNull() } ?: Config()

    companion object {
        @Volatile private var instance: Panel? = null
        fun get(context: Context) = instance ?: synchronized(this) { instance ?: Panel(context.applicationContext).also { instance = it } }
    }
}

/** Cifra las contraseñas con una clave que no sale del almacén seguro de Android. */
private object Vault {
    fun seal(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    /** Si el almacén perdió la clave, la contraseña queda vacía y se vuelve a pedir. */
    fun open(sealed: String): String = runCatching {
        val data = Base64.decode(sealed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12)) }
        String(cipher.doFinal(data, 12, data.size - 12))
    }.getOrDefault("")

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("panel", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("panel", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
}
