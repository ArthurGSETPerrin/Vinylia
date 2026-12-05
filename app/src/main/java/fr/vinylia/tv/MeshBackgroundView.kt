package fr.vinylia.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import java.util.Random
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fond vivant de la page web (style.css : #bg, #glow, #grain, #tint) porte sur TV.
 *
 * Couches, de bas en haut :
 *  1. base #060608 ;
 *  2. pochette floutee (reduite a 96 px, flou boite x3 ~ gaussien, remontee a 320 px et
 *     re-lissee, saturation 1.4 / luminosite 0.5 cuites une fois) etiree a 124 % de l'ecran,
 *     avec le "pan" 60 s (scale 1.20 -> 1.32, translation -2 % / -2.2 %) ;
 *  3. gradient-mesh : 6 taches radiales (palette) sur 3 calques qui derivent / tournent /
 *     respirent sur 15 s / 17 s / 21 s en alternate ease-in-out, fusion SCREEN ;
 *  4. grain filmique (bruit 256x256 tuile, fusion OVERLAY, alpha ~0.045) ;
 *  5. voile : degrade vertical rgba(6,6,8,.30 -> .66) + vignette radiale -> rgba(0,0,0,.6).
 *
 * 30 ips max (une invalidation tous les deux vsync), uniquement actif + attache + visible.
 * Tous les setters sont a appeler depuis le thread principal.
 */
class MeshBackgroundView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    private companion object {
        const val FADE_MS = 1100f           // fondu pochette + palette
        const val SHADER_REBUILD_MS = 50L   // cadence max de reconstruction des shaders
        const val COVER_SMALL = 96          // grand cote apres reduction
        const val COVER_UP = 320            // grand cote de la texture finale
        const val GRAIN_SIZE = 256
        const val BASE = 0xFF060608.toInt()

        // Palette par defaut (ecran d'attente) : dom, a1, a2, a3
        val DEFAULT_PALETTE = intArrayOf(
            0xFF2A2730.toInt(), 0xFF3A3550.toInt(), 0xFF6D5B7E.toInt(), 0xFFB98A5E.toInt()
        )

        // --- Calques du mesh (CSS : #glow, #glow::before, #glow::after) ---
        val PERIODS = floatArrayOf(15f, 17f, 21f)
        val BOX_K = floatArrayOf(1f, 1.28f, 1.28f)        // inset 0 / inset -14 %
        // images cles 0 % / 50 % / 100 % (fractions de la boite du calque)
        val KF_TX = arrayOf(floatArrayOf(0f, 0.07f, -0.06f), floatArrayOf(-0.09f, 0.10f, -0.05f), floatArrayOf(0.09f, -0.11f, 0.07f))
        val KF_TY = arrayOf(floatArrayOf(0f, -0.06f, 0.06f), floatArrayOf(-0.07f, 0.09f, 0.10f), floatArrayOf(0.07f, -0.09f, -0.10f))
        val KF_S = arrayOf(floatArrayOf(1f, 1.25f, 1.10f), floatArrayOf(1.05f, 1.30f, 1.12f), floatArrayOf(1.10f, 1.34f, 1.16f))
        val KF_R = arrayOf(floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 16f, -12f), floatArrayOf(0f, -20f, 14f))
        val KF_OP = arrayOf(floatArrayOf(0.45f, 0.74f, 0.54f), floatArrayOf(0.72f, 0.72f, 0.72f), floatArrayOf(0.62f, 0.62f, 0.62f))

        // --- Taches : calque, couleur (0 dom, 1 a1, 2 a2, 3 a3), centre, rayons effectifs
        //     (rayon CSS x position de la butee "transparent") en fraction de la boite ---
        val BLOB_LAYER = intArrayOf(0, 0, 1, 1, 2, 2)
        val BLOB_SLOT = intArrayOf(2, 1, 3, 0, 1, 3)
        val BLOB_PX = floatArrayOf(0.20f, 0.86f, 0.30f, 0.74f, 0.66f, 0.22f)
        val BLOB_PY = floatArrayOf(0.82f, 0.14f, 0.32f, 0.66f, 0.24f, 0.70f)
        val BLOB_RX = floatArrayOf(0.60f * 0.62f, 0.55f * 0.60f, 0.46f * 0.60f, 0.52f * 0.62f, 0.42f * 0.60f, 0.50f * 0.62f)
        val BLOB_RY = floatArrayOf(0.55f * 0.62f, 0.50f * 0.60f, 0.46f * 0.60f, 0.52f * 0.62f, 0.42f * 0.60f, 0.50f * 0.62f)
    }

    // ---------------- Etat animation ----------------
    private val choreographer = Choreographer.getInstance()
    private var active = true
    private var attached = false
    private var windowVisible = true
    private var running = false
    private var animMs = 0L               // horloge d'animation (figee quand inactif)
    private var lastFrameNanos = -1L
    private var frameIndex = 0

    private val frameCb = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (lastFrameNanos > 0) {
                animMs += min((frameTimeNanos - lastFrameNanos) / 1_000_000L, 100L)
            }
            lastFrameNanos = frameTimeNanos
            frameIndex++
            if ((frameIndex and 1) == 0) invalidate()   // ~30 ips sur un ecran 60 Hz
            choreographer.postFrameCallback(this)
        }
    }

    // ---------------- Palette ----------------
    private val curPal = DEFAULT_PALETTE.copyOf()
    private val fromPal = DEFAULT_PALETTE.copyOf()
    private val toPal = DEFAULT_PALETTE.copyOf()
    private var palFadeStart = -1L
    private var lastShaderMs = -1L

    // ---------------- Pochette ----------------
    private var coverCur: Bitmap? = null
    private var coverPrev: Bitmap? = null
    private var coverFadeStart = -1L
    private val coverPaint = Paint().apply { isFilterBitmap = true; isDither = true }
    private val coverDst = RectF()

    // ---------------- Peintures ----------------
    private val blobPaints = Array(6) {
        Paint().apply {
            isDither = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) blendMode = BlendMode.SCREEN
            else xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        }
    }
    private val grainPaint = Paint().apply {
        alpha = 12   // 0.045 * 255
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) blendMode = BlendMode.OVERLAY
        else xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
    }
    private val grainBitmap: Bitmap = makeGrain()
    private val grainShader = BitmapShader(grainBitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    private val grainMatrix = Matrix()
    private val grainRnd = Random()
    private val tintPaint = Paint().apply { isDither = true }
    private val vignettePaint = Paint().apply { isDither = true }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        grainMatrix.setScale(1.5f, 1.5f)
        grainShader.setLocalMatrix(grainMatrix)
        grainPaint.shader = grainShader
        rebuildShaders()
    }

    // ================= API publique =================

    /** Nouvelle palette (colors peut etre vide -> dominante). Fondu ~1.1 s. */
    fun setPalette(dominant: Int, colors: IntArray) {
        val dom = dominant or 0xFF000000.toInt()
        val a1 = (if (colors.isNotEmpty()) colors[0] else dom) or 0xFF000000.toInt()
        val a2 = (if (colors.size > 1) colors[1] else a1) or 0xFF000000.toInt()
        val a3 = (if (colors.size > 2) colors[2] else a2) or 0xFF000000.toInt()
        System.arraycopy(curPal, 0, fromPal, 0, 4)
        toPal[0] = dom; toPal[1] = a1; toPal[2] = a2; toPal[3] = a3
        palFadeStart = animMs
        lastShaderMs = -1L
        invalidate()
    }

    /** Nouvelle pochette (fondu ~1.1 s) ; null = attente, mesh seul. La bitmap n'est pas conservee. */
    fun setCover(bitmap: Bitmap?) {
        val prepared = bitmap?.let { if (it.isRecycled) null else prepareCover(it) }
        coverPrev?.recycle()
        coverPrev = coverCur
        coverCur = prepared
        coverFadeStart = animMs
        invalidate()
    }

    /** false = fige les animations (pause de l'activite), true = reprend sans a-coup. */
    fun setActive(active: Boolean) {
        this.active = active
        syncLoop()
    }

    // ================= Cycle de vie =================

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        syncLoop()
    }

    override fun onDetachedFromWindow() {
        attached = false
        syncLoop()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == VISIBLE
        syncLoop()
    }

    private fun syncLoop() {
        val want = active && attached && windowVisible
        if (want && !running) {
            running = true
            lastFrameNanos = -1L
            choreographer.postFrameCallback(frameCb)
        } else if (!want && running) {
            running = false
            choreographer.removeFrameCallback(frameCb)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        tintPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.argb(77, 6, 6, 8), Color.argb(168, 6, 6, 8), Shader.TileMode.CLAMP
        )
        // Vignette unitaire : transparente jusqu'a 52 %, noire 0.6 au bord ; etiree a
        // l'ellipse (0.72 W, 0.75 H) centree a 48 % -> les coins atteignent ~100 %.
        vignettePaint.shader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(0, 0, 0, 0), Color.argb(153, 0, 0, 0)),
            floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP
        )
    }

    // ================= Dessin =================

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val t = animMs

        c.drawColor(BASE)
        updatePalette(t)
        drawCover(c, w, h, t)
        drawMesh(c, w, h, t)

        // Grain : leger tremblement de la tuile un dessin sur trois.
        if (frameIndex % 6 == 0) {
            grainMatrix.setScale(1.5f, 1.5f)
            grainMatrix.postTranslate(
                grainRnd.nextInt(GRAIN_SIZE).toFloat(), grainRnd.nextInt(GRAIN_SIZE).toFloat()
            )
            grainShader.setLocalMatrix(grainMatrix)
        }
        c.drawRect(0f, 0f, w, h, grainPaint)

        // Voile
        c.drawRect(0f, 0f, w, h, tintPaint)
        c.save()
        c.translate(w * 0.5f, h * 0.48f)
        c.scale(w * 0.72f, h * 0.75f)
        c.drawRect(-1f, -1f, 1f, 1f, vignettePaint)
        c.restore()
    }

    private fun updatePalette(t: Long) {
        if (palFadeStart < 0) return
        val f = ((t - palFadeStart) / FADE_MS).coerceIn(0f, 1f)
        if (f >= 1f) {
            System.arraycopy(toPal, 0, curPal, 0, 4)
            palFadeStart = -1L
            rebuildShaders()
        } else if (lastShaderMs < 0 || t - lastShaderMs >= SHADER_REBUILD_MS) {
            for (i in 0 until 4) curPal[i] = lerpColor(fromPal[i], toPal[i], f)
            lastShaderMs = t
            rebuildShaders()
        }
    }

    private fun rebuildShaders() {
        for (i in 0 until 6) {
            val col = curPal[BLOB_SLOT[i]] or 0xFF000000.toInt()
            // Butee transparente de la MEME teinte : pas d'assombrissement vers le noir.
            blobPaints[i].shader = RadialGradient(0f, 0f, 1f, col, col and 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
    }

    private fun drawCover(c: Canvas, w: Float, h: Float, t: Long) {
        val prev = coverPrev
        val cur = coverCur
        if (prev == null && cur == null) return
        var f = 1f
        if (coverFadeStart >= 0) {
            f = ((t - coverFadeStart) / FADE_MS).coerceIn(0f, 1f)
            if (f >= 1f) {
                coverFadeStart = -1L
                prev?.recycle()
                coverPrev = null
            }
        }
        // Pan 60 s alternate ease-in-out : scale 1.20 -> 1.32, translation -2 % / -2.2 %.
        val e = ease(alt(t / 1000f, 60f))
        if (f < 1f && prev != null) {
            drawCoverBitmap(c, prev, if (cur == null) ((1f - f) * 255f).roundToInt() else 255, w, h, e)
        }
        if (cur != null) drawCoverBitmap(c, cur, (f * 255f).roundToInt(), w, h, e)
    }

    private fun drawCoverBitmap(c: Canvas, bmp: Bitmap, alpha: Int, w: Float, h: Float, e: Float) {
        if (alpha <= 0 || bmp.isRecycled) return
        val bw = w * 1.24f
        val bh = h * 1.24f
        val sc = max(bw / bmp.width, bh / bmp.height)   // background-size: cover
        val dw = bmp.width * sc
        val dh = bmp.height * sc
        coverDst.set(-dw * 0.5f, -dh * 0.5f, dw * 0.5f, dh * 0.5f)
        val s = 1.20f + 0.12f * e
        c.save()
        c.translate(w * 0.5f - 0.02f * bw * e, h * 0.5f - 0.022f * bh * e)
        c.scale(s, s)
        coverPaint.alpha = alpha
        c.drawBitmap(bmp, null, coverDst, coverPaint)
        c.restore()
    }

    private fun drawMesh(c: Canvas, w: Float, h: Float, tMs: Long) {
        val t = tMs / 1000f
        for (layer in 0 until 3) {
            val p = alt(t, PERIODS[layer])
            val tx = kf(KF_TX[layer], p)
            val ty = kf(KF_TY[layer], p)
            val s = kf(KF_S[layer], p)
            val rot = kf(KF_R[layer], p)
            val alpha = (kf(KF_OP[layer], p) * 255f).roundToInt().coerceIn(0, 255)
            val bw = w * BOX_K[layer]
            val bh = h * BOX_K[layer]
            c.save()
            c.translate(w * 0.5f + tx * bw, h * 0.5f + ty * bh)
            c.scale(s, s)
            c.rotate(rot)
            for (b in 0 until 6) {
                if (BLOB_LAYER[b] != layer) continue
                val paint = blobPaints[b]
                paint.alpha = alpha
                c.save()
                c.translate(BLOB_PX[b] * bw - bw * 0.5f, BLOB_PY[b] * bh - bh * 0.5f)
                c.scale(BLOB_RX[b] * bw, BLOB_RY[b] * bh)
                c.drawRect(-1f, -1f, 1f, 1f, paint)   // shader unitaire -> ellipse
                c.restore()
            }
            c.restore()
        }
    }

    // ================= Utilitaires anim =================

    /** Position 0..1 d'une animation `alternate` de periode `period` (secondes). */
    private fun alt(t: Float, period: Float): Float {
        val cyc = (t / period) % 2f
        return if (cyc > 1f) 2f - cyc else cyc
    }

    private fun ease(u: Float): Float = 0.5f - 0.5f * cos(Math.PI.toFloat() * u)

    /** Images cles 0 / 50 / 100 % avec ease-in-out par segment (comme CSS). */
    private fun kf(k: FloatArray, p: Float): Float =
        if (p < 0.5f) {
            val u = ease(p * 2f); k[0] + (k[1] - k[0]) * u
        } else {
            val u = ease((p - 0.5f) * 2f); k[1] + (k[2] - k[1]) * u
        }

    private fun lerpColor(a: Int, b: Int, f: Float): Int {
        fun ch(x: Int, y: Int): Int = (x + (y - x) * f).roundToInt().coerceIn(0, 255)
        return Color.argb(
            ch((a ushr 24) and 0xFF, (b ushr 24) and 0xFF),
            ch((a shr 16) and 0xFF, (b shr 16) and 0xFF),
            ch((a shr 8) and 0xFF, (b shr 8) and 0xFF),
            ch(a and 0xFF, b and 0xFF)
        )
    }

    // ================= Preparation des bitmaps =================

    /**
     * Pochette -> texture floue 320 px : reduction 96 px, flou boite x3 (r=2, ~gaussien
     * sigma 2.5 soit ~44 px a l'echelle ecran), remontee bilineaire a 320 px, flou r=4
     * pour gommer les aretes bilineaires, puis saturation 1.4 et luminosite 0.5.
     */
    private fun prepareCover(src: Bitmap): Bitmap {
        val longSide = max(src.width, src.height).coerceAtLeast(1)
        val k = COVER_SMALL.toFloat() / longSide
        val sw = max(1, (src.width * k).roundToInt())
        val sh = max(1, (src.height * k).roundToInt())
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        if (small !== src) small.recycle()
        val tmp = IntArray(sw * sh)
        for (i in 0 until 3) boxBlur(px, tmp, sw, sh, 2)
        val blurred = Bitmap.createBitmap(px, sw, sh, Bitmap.Config.ARGB_8888)

        val k2 = COVER_UP.toFloat() / max(sw, sh)
        val uw = max(1, (sw * k2).roundToInt())
        val uh = max(1, (sh * k2).roundToInt())
        val up = Bitmap.createScaledBitmap(blurred, uw, uh, true)
        if (up !== blurred) blurred.recycle()
        val px2 = IntArray(uw * uh)
        up.getPixels(px2, 0, uw, 0, 0, uw, uh)
        up.recycle()
        val tmp2 = IntArray(uw * uh)
        boxBlur(px2, tmp2, uw, uh, 4)
        grade(px2, 1.4f, 0.5f)
        return Bitmap.createBitmap(px2, uw, uh, Bitmap.Config.ARGB_8888)
    }

    /** Flou boite separable (bords repliques) ; resultat dans `px`, `tmp` = tampon. */
    private fun boxBlur(px: IntArray, tmp: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        // horizontal px -> tmp
        for (y in 0 until h) {
            val row = y * w
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val p = px[row + i.coerceIn(0, w - 1)]
                sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
            }
            for (x in 0 until w) {
                tmp[row + x] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val pOut = px[row + (x - r).coerceIn(0, w - 1)]
                val pIn = px[row + (x + r + 1).coerceIn(0, w - 1)]
                sr += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                sg += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                sb += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
        // vertical tmp -> px
        for (x in 0 until w) {
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val p = tmp[i.coerceIn(0, h - 1) * w + x]
                sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
            }
            for (y in 0 until h) {
                px[y * w + x] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val pOut = tmp[(y - r).coerceIn(0, h - 1) * w + x]
                val pIn = tmp[(y + r + 1).coerceIn(0, h - 1) * w + x]
                sr += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                sg += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                sb += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }

    /** saturate(sat) brightness(bri), memes coefficients de luminance que ColorMatrix. */
    private fun grade(px: IntArray, sat: Float, bri: Float) {
        for (i in px.indices) {
            val p = px[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val l = 0.213f * r + 0.715f * g + 0.072f * b
            val nr = ((l + (r - l) * sat) * bri).roundToInt().coerceIn(0, 255)
            val ng = ((l + (g - l) * sat) * bri).roundToInt().coerceIn(0, 255)
            val nb = ((l + (b - l) * sat) * bri).roundToInt().coerceIn(0, 255)
            px[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
    }

    /** Bruit gris 256x256 (gaussien autour de 128, contraste modere), tuile repetee. */
    private fun makeGrain(): Bitmap {
        val n = GRAIN_SIZE
        val px = IntArray(n * n)
        val rnd = Random(0x5EED)
        for (i in px.indices) {
            val v = (128.0 + rnd.nextGaussian() * 48.0).roundToInt().coerceIn(0, 255)
            px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }
}
