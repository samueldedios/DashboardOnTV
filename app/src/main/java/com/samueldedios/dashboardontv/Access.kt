// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Quién puede hacer qué en la web. El PIN, que cualquiera en la sala puede ver en la TV, solo da el control remoto.
 * Para cambiar la configuración hace falta el usuario y la contraseña de administrador, que se crean al instalar.
 */
class Access(private val memory: Memory) {
    /** Lo que debe sobrevivir a un reinicio. */
    interface Memory {
        var pin: String
        var admin: String
        var tokens: Set<String>
    }

    private val tokens = LinkedHashSet(memory.tokens)
    private val pinTries = Tries()
    private val adminTries = Tries()

    val user get() = memory.admin.substringAfter(":", "").substringAfter(":", "")
    val configured get() = memory.admin.isNotEmpty()

    @Synchronized fun knows(token: String?) = token != null && token in tokens
    @Synchronized fun isAdmin(token: String?) = knows(token) && token!!.startsWith(ADMIN)

    @Synchronized fun login(pin: String): String {
        pinTries.check()
        if (!MessageDigest.isEqual(pin.toByteArray(), memory.pin.toByteArray())) { pinTries.fail(); throw Fail("wrong_pin") }
        pinTries.clear()
        return add("")
    }

    /** Comprueba la contraseña. Desde la propia TV no hace falta el usuario. */
    @Synchronized fun verify(user: String?, password: String) {
        adminTries.check()
        val (salt, hash, name) = memory.admin.split(":", limit = 3)
        val right = MessageDigest.isEqual(hash(password, salt).toByteArray(), hash.toByteArray())
        if (!right || (user != null && !name.equals(user.trim(), ignoreCase = true))) { adminTries.fail(); throw Fail("wrong_password") }
        adminTries.clear()
    }

    /** Convierte un acceso de control en uno de administrador. Si aún no hay administrador, lo crea con estos datos. */
    @Synchronized fun promote(token: String, user: String, password: String): String {
        if (!configured) change(user, password)
        else {
            verify(user, password)
        }
        tokens -= token
        return add(ADMIN)
    }

    /** Crea o cambia el administrador; los demás administradores tienen que entrar de nuevo. */
    @Synchronized fun change(user: String, password: String, keep: String = "") {
        val name = user.trim()
        if (name.isEmpty() || name.length > 40) throw Fail("need_user")
        if (password.length !in 8..200) throw Fail("short_password")
        val salt = random(16)
        memory.admin = salt + ":" + hash(password, salt) + ":" + name
        tokens.removeAll { it.startsWith(ADMIN) && it != keep }
        memory.tokens = tokens.toSet()
    }

    @Synchronized fun logout(token: String) {
        tokens -= token
        memory.tokens = tokens.toSet()
    }

    /** Crea otro PIN y saca a todos los celulares, menos el que lo pide. */
    @Synchronized fun renewPin(keep: String) {
        memory.pin = newPin()
        tokens.retainAll { it == keep }
        memory.tokens = tokens.toSet()
    }

    private fun add(prefix: String): String {
        val token = prefix + random(24)
        tokens += token
        while (tokens.size > 30) tokens.remove(tokens.firstOrNull { !it.startsWith(ADMIN) } ?: tokens.first())
        memory.tokens = tokens.toSet()
        return token
    }

    private fun random(size: Int) = hex(ByteArray(size).also { SecureRandom().nextBytes(it) })
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    // SHA-1 porque Android 6 y 7 no traen la variante con SHA-256; en PBKDF2 sigue siendo segura.
    private fun hash(password: String, salt: String) =
        hex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(PBEKeySpec(password.toCharArray(), salt.toByteArray(), 60_000, 160)).encoded)

    /** Cinco intentos fallidos obligan a esperar un minuto. */
    private class Tries {
        private var failures = 0
        private var until = 0L
        private fun now() = System.nanoTime() / 1_000_000
        fun check() { if (failures >= 5 && now() < until) throw Fail("locked") }
        fun fail() { failures++; if (failures >= 5) until = now() + 60_000 }
        fun clear() { failures = 0 }
    }

    companion object {
        private const val ADMIN = "A"
        fun newPin(): String = "%06d".format(SecureRandom().nextInt(1_000_000))
    }
}
