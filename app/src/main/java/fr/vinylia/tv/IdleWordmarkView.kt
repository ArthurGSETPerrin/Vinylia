package fr.vinylia.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Logo "VINYLIA" de l'ecran d'attente (.wordmark / morph.js) : le mot passe d'une
 * typo a l'autre (serif, fatface, condensed, anton, electronic, gothic, logo, retro).
 * Cycle : maintien 2 s, puis transition 1,5 s (fondu croise + leger zoom .98 -> 1,
 * et sur API 31+ un flou qui culmine a ~2,4 px au milieu, comme la page web).
 * Remplissage : degrade vertical #fdf9f1 -> #ccc4b8. Chaque typo est mesuree une
 * fois pour remplir la boite (1040/1200 de la largeur, 300/420 de la hauteur).
 * N'anime que lorsque start() a ete appele (et stop() a la sortie de l'ecran d'attente).
 */
class IdleWordmarkView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private val text = ctx.getString(R.string.wordmark)
    private val faces: Array<Typeface> = intArrayOf(
        R.font.wm_serif, R.font.wm_fatface, R.font.wm_condensed, R.font.wm_anton,
        R.font.wm_electronic, R.font.wm_gothic, R.font.wm_logo, R.font.wm_retro
    ).map { id -> try { resources.getFont(id) } catch (_: Exception) { Typeface.SERIF } }.toTypedArray()

    private val sizes = FloatArray(faces.size)
    private val originX = FloatArray(faces.size)
    private val originY = FloatArray(faces.size)
    private val paintOut = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val paintIn = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val measure = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = Rect()
    // Type Any : un champ RenderEffect[] ferait echouer le chargement de la classe sous API 31.
    private val blurCache = arrayOfNulls<Any>(BLUR_STEPS + 1)

    private var idx = 0
    private var morphing = false
    private var t0 = 0L
    private var running = false
    private var currentBlurStep = -1

    private val frame = object : Runnable {
        override fun run() {
            if (!running) return
            invalidate()
            postOnAnimation(this)
        }
    }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun start() {
        if (running) return
        running = true
        morphing = false
        t0 = SystemClock.uptimeMillis()
        postOnAnimation(frame)
    }

    fun stop() {
        running = false
        removeCallbacks(frame)
        morphing = false
        applyBlur(0f)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frame)
        running = false
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0 || h == 0) return
        val targetW = w * (1040f / 1200f)
        val targetH = h * (300f / 420f)
        for (i in faces.indices) {
            measure.typeface = faces[i]
            measure.textSize = 100f
            measure.getTextBounds(text, 0, text.length, bounds)
            val bw = bounds.width().coerceAtLeast(1)
            val bh = bounds.height().coerceAtLeast(1)
            val s = min(targetW / bw, targetH / bh)
            sizes[i] = 100f * s
            originX[i] = w / 2f - (bounds.left + bounds.right) / 2f * s
            originY[i] = h / 2f - (bounds.top + bounds.bottom) / 2f * s
        }
        val shader = LinearGradient(0f, h * 0.143f, 0f, h * 0.857f,
            intArrayOf(Color.parseColor("#FDF9F1"), Color.parseColor("#CCC4B8")),
            floatArrayOf(0f, 0.92f), Shader.TileMode.CLAMP)
        paintOut.shader = shader
        paintIn.shader = shader
    }

    override fun onDraw(c: Canvas) {
        if (faces.isEmpty() || width == 0 || sizes[0] == 0f) return
        val n = faces.size
        if (!running || n < 2) {
            drawFace(c, idx, 255, 1f, paintOut)
            return
        }
        val now = SystemClock.uptimeMillis()
        val dt = now - t0
        if (!morphing) {
            if (dt >= HOLD_MS) { morphing = true; t0 = now }
            applyBlur(0f)
            drawFace(c, idx, 255, 1f, paintOut)
            return
        }
        val p = dt / MORPH_MS.toFloat()
        if (p >= 1f) {
            idx = (idx + 1) % n
            morphing = false
            t0 = now
            applyBlur(0f)
            drawFace(c, idx, 255, 1f, paintOut)
            return
        }
        val next = (idx + 1) % n
        applyBlur(sin(p * PI).toFloat() * 2.4f)
        drawFace(c, idx, ((1f - p) * 255f).roundToInt(), 1f, paintOut)
        drawFace(c, next, (p * 255f).roundToInt(), 0.98f + 0.02f * p, paintIn)
    }

    private fun drawFace(c: Canvas, i: Int, alpha: Int, scale: Float, paint: Paint) {
        paint.typeface = faces[i]
        paint.textSize = sizes[i]
        paint.alpha = alpha
        if (scale != 1f) {
            c.save()
            c.scale(scale, scale, width / 2f, height / 2f)
            c.drawText(text, originX[i], originY[i], paint)
            c.restore()
        } else {
            c.drawText(text, originX[i], originY[i], paint)
        }
    }

    /** Flou "au pic de la transition" ; les RenderEffect sont mis en cache (pas d'allocation par image). */
    private fun applyBlur(radiusPx: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val step = (radiusPx / 2.4f * BLUR_STEPS).roundToInt().coerceIn(0, BLUR_STEPS)
        if (step == currentBlurStep) return
        currentBlurStep = step
        if (step == 0) { setRenderEffect(null); return }
        var fx = blurCache[step] as RenderEffect?
        if (fx == null) {
            val r = step * 2.4f / BLUR_STEPS
            fx = RenderEffect.createBlurEffect(r, r, Shader.TileMode.DECAL)
            blurCache[step] = fx
        }
        setRenderEffect(fx)
    }

    private companion object {
        const val HOLD_MS = 2000L
        const val MORPH_MS = 1500L
        const val BLUR_STEPS = 12
    }
}
