// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import io.nayuki.qrcodegen.QrCode

/** El QR sobre una tarjeta blanca de esquinas redondas. Siempre oscuro sobre claro: al revés, algunos celulares no lo leen. */
@SuppressLint("ViewConstructor")
class CodeView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val box = RectF()
    private var qr: QrCode? = null

    fun show(link: String) {
        qr = QrCode.encodeText(link, QrCode.Ecc.LOW) // sube sola la corrección si entra en el mismo tamaño
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val code = qr ?: return
        // Puntos de un número entero de píxeles: así ninguno queda más ancho que otro. El margen es parte del código.
        val dot = (minOf(width, height) / (code.size + 2 * QUIET)).toFloat()
        val left = ((width - code.size * dot) / 2).toInt().toFloat()
        val top = ((height - code.size * dot) / 2).toInt().toFloat()
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawRoundRect(box, dot * 3, dot * 3, paint)

        // Cada punto redondea solo las esquinas que no tocan a otro. Con más redondeo, algunos lectores fallan de lejos.
        path.reset()
        val corners = FloatArray(8)
        for (y in 0 until code.size) for (x in 0 until code.size) {
            if (!code.getModule(x, y) || eye(x, y, code.size)) continue
            val up = code.getModule(x, y - 1); val down = code.getModule(x, y + 1)
            val back = code.getModule(x - 1, y); val next = code.getModule(x + 1, y)
            listOf(up || back, up || next, down || next, down || back).forEachIndexed { i, joined ->
                corners.fill(if (joined) 0f else dot * .25f, i * 2, i * 2 + 2)
            }
            box.set(left + x * dot, top + y * dot, left + (x + 1) * dot, top + (y + 1) * dot)
            path.addRoundRect(box, corners, Path.Direction.CW)
        }
        paint.color = INK
        canvas.drawPath(path, paint)

        val far = code.size - 7
        for ((x, y) in listOf(0 to 0, far to 0, 0 to far)) {
            fun ring(inset: Int, radius: Float, color: Int) {
                box.set(left + (x + inset) * dot, top + (y + inset) * dot, left + (x + 7 - inset) * dot, top + (y + 7 - inset) * dot)
                paint.color = color
                canvas.drawRoundRect(box, radius * dot, radius * dot, paint)
            }
            ring(0, .7f, INK); ring(1, .45f, 0xFFFFFFFF.toInt()); ring(2, .4f, ACCENT)
        }
    }

    /** Los tres cuadros grandes de las esquinas. */
    private fun eye(x: Int, y: Int, size: Int) = (x < 7 && (y < 7 || y >= size - 7)) || (x >= size - 7 && y < 7)

    private companion object {
        const val QUIET = 4
        const val INK = 0xFF161B22.toInt()
        const val ACCENT = 0xFF0B7A55.toInt()
    }
}
