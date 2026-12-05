package fr.vinylia.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.math.sin

/** Les 5 barres "now playing" qui respirent, chacune a son rythme. */
class WaveView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 178 }
    private val rect = RectF()
    private val periods = floatArrayOf(1.2f, 0.9f, 1.5f, 1.0f, 1.7f)
    private val phases = floatArrayOf(0f, 0.15f, 0.05f, 0.30f, 0.10f)
    private var t = 0f
    private var c1 = Color.parseColor("#6D5B7E")
    private var c2 = Color.parseColor("#B98A5E")
    private val anim = ValueAnimator.ofFloat(0f, 1_000f).apply {
        duration = 1_000_000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = null
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }

    fun setColors(bottom: Int, top: Int) {
        c1 = bottom; c2 = top
        updateShader()
    }

    fun setRunning(on: Boolean) {
        if (on) { if (!anim.isStarted) anim.start() } else anim.cancel()
    }

    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = updateShader()

    private fun updateShader() {
        if (height == 0) return
        paint.shader = LinearGradient(0f, height.toFloat(), 0f, 0f, c1, c2, Shader.TileMode.CLAMP)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val n = periods.size
        val bw = width / (n * 2.2f)
        val gap = bw * 1.2f
        for (i in 0 until n) {
            // ease-in-out entre 16 % et 100 % de la hauteur
            val s = (sin(((t / periods[i]) + phases[i]) * 2f * Math.PI.toFloat()) + 1f) / 2f
            val e = AccelerateDecelerateInterpolator().getInterpolation(s)
            val h = height * (0.16f + 0.84f * e)
            val x = i * (bw + gap)
            rect.set(x, height - h, x + bw, height.toFloat())
            c.drawRoundRect(rect, bw, bw, paint)
        }
    }
}
