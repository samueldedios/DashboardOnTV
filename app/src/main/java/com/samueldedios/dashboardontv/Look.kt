// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build

/** Colores y letras según la configuración. */
class Look(context: Context, val settings: Settings) {
    private val dark = settings.theme == "dark"
    val ground = if (dark) 0xFF151A21.toInt() else 0xFFE9EDF2.toInt()
    val far = if (dark) 0xFF1B222B.toInt() else 0xFFDCE3EA.toInt()
    val near = if (dark) 0xFF11151B.toInt() else 0xFFCFD8E1.toInt()
    val card = if (dark) 0xDB262B34.toInt() else 0xF2FFFFFF.toInt()
    val focus = if (dark) 0xFF434D5C.toInt() else 0xFFDCE6F2.toInt()
    /** Tarjeta de un equipo que no responde. */
    val alarm = if (dark) 0xFF4A1D28.toInt() else 0xFFFCE4E8.toInt()
    val edge = if (dark) 0xFF363D48.toInt() else 0xFFCBD3DD.toInt()
    val ink = if (dark) 0xFFF1F3F5.toInt() else 0xFF161B22.toInt()
    val dim = if (dark) 0xFFB4BBC6.toInt() else 0xFF4A5462.toInt()
    val ok = if (dark) 0xFF34D399.toInt() else 0xFF0B7A55.toInt()
    val bad = if (dark) 0xFFFF6B81.toInt() else 0xFFB3203A.toInt()
    val off = if (dark) 0xFF8B93A1.toInt() else 0xFF667080.toInt()
    val warn = if (dark) 0xFFFBBF24.toInt() else 0xFF8A5A00.toInt()
    val up = if (dark) 0xFF60A5FA.toInt() else 0xFF1D5FBF.toInt()
    val scale = when (settings.size) { "small" -> 1f; "large" -> 1.4f; else -> 1.2f }

    val regular = face(context, 400)
    val bold = face(context, 600)

    private fun face(context: Context, weight: Int): Typeface {
        val style = if (weight > 500) Typeface.BOLD else Typeface.NORMAL
        // Los grosores de cada letra están en un solo archivo; Android los distingue desde la versión 8.
        if (settings.font != "sans" && Build.VERSION.SDK_INT >= 26) runCatching {
            Typeface.Builder(context.assets, "${settings.font}.ttf").setFontVariationSettings("'wght' $weight").build()
        }.getOrNull()?.let { return it }
        return Typeface.create("sans-serif", style)
    }

    fun background(): Drawable = object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(canvas: Canvas) {
            canvas.drawColor(ground)
            if (settings.background != "mountains") return
            ridge(canvas, far, 0f, 620f, 260f, 470f, 480f, 590f, 760f, 360f, 1010f, 560f, 1260f, 400f, 1560f, 600f, 1920f, 430f)
            ridge(canvas, near, 0f, 820f, 340f, 660f, 640f, 800f, 980f, 610f, 1330f, 800f, 1640f, 680f, 1920f, 790f)
        }
        private fun ridge(canvas: Canvas, color: Int, vararg points: Float) {
            val x = bounds.width() / 1920f
            val y = bounds.height() / 1080f
            val path = Path().apply {
                moveTo(0f, bounds.height().toFloat())
                for (i in points.indices step 2) lineTo(points[i] * x, points[i + 1] * y)
                lineTo(bounds.width().toFloat(), bounds.height().toFloat())
                close()
            }
            canvas.drawPath(path, paint.apply { this.color = color })
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
    }
}
