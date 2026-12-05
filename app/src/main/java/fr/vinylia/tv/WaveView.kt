package fr.vinylia.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import android.view.animation.PathInterpolator

/**
 * Les 5 barres ".wave" du "En lecture" : scaleY 0.18 -> 1 -> 0.18, ease-in-out,
 * avec les durees / delais CSS (1.2s, .9s/.15s, 1.5s/.05s, 1.0s/.30s, 1.7s/.10s).
 * Largeur attendue : 9 x (0.42vw) = 5 barres + 4 espaces de meme largeur.
 */
class WaveView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val durations = floatArrayOf(1.2f, 0.9f, 1.5f, 1.0f, 1.7f)
    private val delays = floatArrayOf(0f, 0.15f, 0.05f, 0.30f, 0.10f)
    private val ease = PathInterpolator(0.42f, 0f, 0.58f, 1f)   // CSS ease-in-out
    private var c1 = Color.parseColor("#6D5B7E")
    private var c2 = Color.parseColor("#B98A5E")
    private var running = false
    private var t0 = 0L
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (Vsync.even(frameTimeNanos)) invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init { setLayerType(LAYER_TYPE_HARDWARE, null) }

    /** Degrade "to top" : a2 en bas, a3 en haut. */
    fun setColors(bottom: Int, top: Int) {
        c1 = bottom; c2 = top
        updateShader()
    }

    fun setRunning(on: Boolean) {
        if (on == running) return
        running = on
        if (on) { t0 = SystemClock.uptimeMillis(); Choreographer.getInstance().postFrameCallback(frame) }
        else { Choreographer.getInstance().removeFrameCallback(frame); invalidate() }
    }

    override fun onDetachedFromWindow() { Choreographer.getInstance().removeFrameCallback(frame); super.onDetachedFromWindow() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = updateShader()

    private fun updateShader() {
        if (height == 0) return
        paint.shader = LinearGradient(0f, height.toFloat(), 0f, 0f, c1, c2, Shader.TileMode.CLAMP)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val n = durations.size
        val bw = width / (2f * n - 1f)
        val hgt = height.toFloat()
        val t = if (running) (SystemClock.uptimeMillis() - t0) / 1000f else 0f
        for (i in 0 until n) {
            val s: Float = if (running) {
                var ph = ((t - delays[i]) / durations[i]) % 1f
                if (ph < 0f) ph += 1f
                if (ph < 0.5f) 0.18f + 0.82f * ease.getInterpolation(ph * 2f)
                else 1f - 0.82f * ease.getInterpolation((ph - 0.5f) * 2f)
            } else 0.18f
            val h = hgt * s
            val x = i * 2f * bw
            rect.set(x, hgt - h, x + bw, hgt)
            c.drawRoundRect(rect, bw / 2f, bw / 2f, paint)
        }
    }
}
