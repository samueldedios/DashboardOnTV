// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** La última hora de Internet: bajada en verde y subida en azul, con la misma escala. */
@SuppressLint("ViewConstructor") // solo se crea desde el código
class Chart(context: Context, private val look: Look, private val from: String, private val to: String) : View(context) {
    private val unit = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * unit; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * look.scale * unit; typeface = look.regular; color = look.dim }
    private val path = Path()
    private var down = emptyList<Float>()
    private var up = emptyList<Float>()
    private var old = false

    fun show(down: List<Float>, up: List<Float>, old: Boolean) {
        if (down == this.down && up == this.up && old == this.old) return
        this.down = down; this.up = up; this.old = old
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val top = (down + up).filterNot { it.isNaN() }.maxOrNull() ?: return
        val floor = height - label.textSize * 1.5f
        fun draw(points: List<Float>, color: Int) {
            path.reset()
            var pen = false
            points.forEachIndexed { i, value ->
                if (value.isNaN()) { pen = false; return@forEachIndexed }
                val x = unit + (width - 2 * unit) * i / (points.size - 1)
                val y = floor - unit - (floor - 4 * unit) * value / maxOf(top, 0.001f)
                if (pen) path.lineTo(x, y) else path.moveTo(x, y)
                pen = true
            }
            line.color = if (old) look.off else color
            canvas.drawPath(path, line)
        }
        draw(up, look.up)
        draw(down, look.ok)
        canvas.drawText(from, 0f, height - label.descent(), label)
        canvas.drawText(to, width - label.measureText(to), height - label.descent(), label)
    }
}
