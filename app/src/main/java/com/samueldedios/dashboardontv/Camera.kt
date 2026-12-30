// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource

/** El servidor que une las cámaras en un solo video; ver homeassistant/README.md. */
data class CameraServer(val address: String = "", val pass: String = "") {
    /** [stream] es "mosaico", con las cuatro, o de "cam1" a "cam4". */
    fun link(stream: String): String = address.replace("://", "://tv:" + Uri.encode(pass) + "@") + "/" + stream
}

/**
 * Un video de cámaras. Si se corta, tapa la última imagen con un aviso y vuelve a intentar:
 * una imagen congelada parecería la de ahora.
 */
@SuppressLint("ViewConstructor", "UnsafeOptInUsageError")
class CameraView(context: Context, look: Look, val link: String) : FrameLayout(context) {
    private val surface = SurfaceView(context)
    private val status = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 14f * look.scale
        typeface = look.bold
        setTextColor(0xFFB4BBC6.toInt())
        setBackgroundColor(0xFF1E242D.toInt())
    }
    private val main = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var failures = 0
    private val late = Runnable { fail(null) }
    private val retry = Runnable { open() }

    init {
        addView(surface, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(status, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    fun start() { if (player == null) { failures = 0; open() } }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        say(R.string.cameras_connecting)
    }

    private fun open() {
        player?.release()
        if (failures == 0) say(R.string.cameras_connecting)
        // Poca espera: importa ver lo que pasa ahora, no evitar cada corte.
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(1_000, 5_000, 300, 600).build()
        player = ExoPlayer.Builder(context).setLoadControl(load).build().apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            setVideoSurfaceView(surface)
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() { ready() }
                override fun onPlaybackStateChanged(state: Int) = when (state) {
                    Player.STATE_READY -> main.removeCallbacks(late)
                    Player.STATE_BUFFERING -> expect(LATE)
                    Player.STATE_ENDED -> fail(null)
                    else -> Unit
                }
                override fun onPlayerError(error: PlaybackException) = fail(error)
            })
            // El servidor solo acepta TCP.
            setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(OPENING).createMediaSource(MediaItem.fromUri(link)))
            playWhenReady = true
            prepare()
        }
        expect(OPENING + 5_000)
    }

    private fun ready() {
        failures = 0
        main.removeCallbacks(late)
        status.visibility = View.GONE
    }

    private fun expect(time: Long) {
        main.removeCallbacks(late)
        main.postDelayed(late, time)
    }

    private fun fail(error: PlaybackException?) {
        main.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        failures++
        val login = generateSequence<Throwable>(error) { it.cause }.any { "401" in it.message.orEmpty() }
        say(if (login) R.string.cameras_login else R.string.cameras_down)
        main.postDelayed(retry, minOf(30_000L, 5_000L * failures))
    }

    private fun say(text: Int) {
        status.setText(text)
        status.visibility = View.VISIBLE
    }

    private companion object {
        /** Armar el video de cuatro cámaras tarda unos 8 segundos. */
        const val OPENING = 20_000L
        /** Sin imágenes nuevas por este tiempo, se avisa. */
        const val LATE = 5_000L
    }
}

/** Cuatro cámaras dibujadas, para los datos de ejemplo. [only] muestra una sola. */
@SuppressLint("ViewConstructor")
class DemoCameras(context: Context, private val look: Look, private val names: List<String>, private val lost: String, private val only: Int? = null) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        if (only != null) return scene(canvas, only, 0f, 0f, width.toFloat(), height.toFloat())
        val gap = height / 160f
        val w = (width - gap) / 2
        val h = (height - gap) / 2
        for (i in 0..3) scene(canvas, i, (i % 2) * (w + gap), (i / 2) * (h + gap), w, h)
    }

    private fun scene(canvas: Canvas, i: Int, x: Float, y: Float, w: Float, h: Float) {
        fun band(from: Float, to: Float, color: Long) { paint.color = color.toInt(); canvas.drawRect(x, y + h * from, x + w, y + h * to, paint) }
        paint.typeface = look.bold
        when (i) {
            0 -> { band(0f, .42f, 0xFF5E6E80); band(.42f, .62f, 0xFF4B5746); band(.62f, 1f, 0xFF6F6D63) }
            1 -> { band(0f, .5f, 0xFF4C515A); band(.5f, 1f, 0xFF777B7C) }
            2 -> {
                band(0f, 1f, 0xFF1E242D)
                paint.color = 0xFFFF8A9B.toInt(); paint.textSize = h * .085f; paint.textAlign = Paint.Align.CENTER
                canvas.drawText(lost, x + w / 2, y + h * .53f, paint)
            }
            else -> { band(0f, .3f, 0xFF3C424C); band(.3f, .68f, 0xFF697471); band(.68f, 1f, 0xFF55524B) }
        }
        paint.textSize = h * .075f; paint.textAlign = Paint.Align.LEFT
        val pad = h * .04f
        val wide = paint.measureText(names[i])
        paint.color = 0xB3000000.toInt()
        canvas.drawRect(x + pad, y + h - pad * 4, x + pad * 3 + wide, y + h - pad, paint)
        paint.color = Color.WHITE
        canvas.drawText(names[i], x + pad * 2, y + h - pad * 1.85f, paint)
    }
}
