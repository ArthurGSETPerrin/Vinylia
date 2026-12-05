package fr.vinylia.tv

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Le disque vinyle : sillons + etiquette a la couleur dominante, tourne en 11 s.
 * Dessine une fois dans un calque materiel ; la rotation ne coute rien au GPU.
 */
class DiscView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#08080A") }
    private val groove = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#1B1B1F")
    }
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelShade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#07070A") }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(20, 255, 255, 255)
    }
    private var spin: ObjectAnimator? = null

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        setLabelColor(Color.parseColor("#2A2730"))
    }

    fun setLabelColor(color: Int) {
        label.color = color
        invalidate()
    }

    fun setSpinning(on: Boolean) {
        if (on) {
            if (spin == null) {
                spin = ObjectAnimator.ofFloat(this, ROTATION, 0f, 360f).apply {
                    duration = 11_000
                    repeatCount = ObjectAnimator.INFINITE
                    interpolator = LinearInterpolator()
                }
            }
            if (spin?.isStarted != true) spin?.start()
        } else {
            spin?.cancel()
        }
    }

    override fun onDetachedFromWindow() {
        spin?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val r = w / 2f
        sheen.shader = RadialGradient(w * 0.34f, h * 0.28f, r * 0.42f,
            Color.argb(41, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        labelShade.shader = RadialGradient(r, r, r * 0.33f,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(90, 0, 0, 0)),
            floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
        groove.strokeWidth = (w / 350f).coerceAtLeast(1f)
        rim.strokeWidth = groove.strokeWidth
    }

    override fun onDraw(c: Canvas) {
        val r = width / 2f
        c.drawCircle(r, r, r, body)
        val step = width / 150f
        var d = r * 0.36f
        while (d < r - step) { c.drawCircle(r, r, d, groove); d += step }
        c.drawCircle(r, r, r, sheen)
        val lr = r * 0.34f
        c.drawCircle(r, r, lr, label)
        c.drawCircle(r, r, lr, labelShade)
        c.drawCircle(r, r, lr, rim)
        c.drawCircle(r, r, lr * 0.075f, hole)
    }
}
