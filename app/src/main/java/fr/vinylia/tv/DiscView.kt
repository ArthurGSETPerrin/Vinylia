package fr.vinylia.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Le disque vinyle, fidele au rendu web (.disc / .disc .label / .disc.clear / .disc.picture).
 *
 * Tout le "dessin" (corps + sillons + reflets, etiquette-pochette, picture disc, ombre portee)
 * est pre-rendu dans des Bitmaps quand une entree change (taille, couleur, image). A chaque
 * frame on ne fait que blitter ces bitmaps : le corps est fixe (sillons concentriques), seule
 * l'etiquette tourne (ou tout le disque pour un picture disc), un tour toutes les ROTATION_MS ms.
 */
class DiscView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private companion object {
        const val ROTATION_MS = 5000.0      // un tour en 5 s (vitesse du mode lite de la page web, preferee par l utilisateur)
        const val MARGIN = 0.07f            // marge (ombre) de chaque cote
        const val LABEL_INSET = 0.31f       // inset: 31% (CSS)
        const val HOLE = 0.045f             // trou central = 4.5% du diametre
        const val REF_DIAMETER = 930f       // diametre "1080p" de reference pour les epaisseurs en px
        const val PIC_MAX = 800             // taille max (px) du bitmap picture disc qui tourne
        val VINYL_DEFAULT: Int = Color.rgb(0x0B, 0x0B, 0x0E)
        val CLEAR_DEFAULT: Int = Color.rgb(0xE6, 0xEE, 0xF5)
        val DOM_DEFAULT: Int = Color.rgb(0x14, 0x14, 0x16)
        val HOLE_COLOR: Int = Color.rgb(0x06, 0x06, 0x08)
        val IRIDESCENT: IntArray = intArrayOf(
            0xFFFF9EB1.toInt(), 0xFFA79CFF.toInt(), 0xFF9AD8FF.toInt(),
            0xFFB4FFD9.toInt(), 0xFFFFE39A.toInt(), 0xFFFFB48F.toInt(), 0xFFFF9EB1.toInt()
        )
    }

    // ---- entrees ----
    private var cover: Bitmap? = null
    private var dominant: Int = DOM_DEFAULT
    private var vinyl: Int = VINYL_DEFAULT
    private var clear = false
    private var picture: Bitmap? = null
    private var picOx = 0f
    private var picOy = 0f
    private var picScale = 1f
    private var spinning = false

    // ---- geometrie (px) ----
    private var cx = 0f
    private var cy = 0f
    private var margin = 0f
    private var diameter = 0
    private var radius = 0f
    private var labelDiameter = 0
    private val shadowDst = RectF()

    // ---- caches ----
    private var shadowBmp: Bitmap? = null
    private var bodyBmp: Bitmap? = null
    private var labelBmp: Bitmap? = null
    private var picBmp: Bitmap? = null
    private var shadowDirty = true
    private var bodyDirty = true
    private var labelDirty = true
    private var picDirty = true

    // ---- peintures (allouees une fois) ----
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Depose l'image uniquement la ou le cercle de fond existe deja : hors du cercle -> transparent. */
    private val atopPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
    }
    private val picDst = RectF()
    private val screenMode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    private val matrix = Matrix()

    // ---- rotation ----
    private var angle = 0.0
    private var lastFrameNanos = 0L
    private var frameScheduled = false
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameScheduled = false
            if (!spinning || !isAttachedToWindow) {
                lastFrameNanos = 0L
                return
            }
            if (lastFrameNanos != 0L) {
                val dtMs = (frameTimeNanos - lastFrameNanos) / 1_000_000.0
                angle = (angle + dtMs / ROTATION_MS * 360.0) % 360.0
            }
            lastFrameNanos = frameTimeNanos
            invalidate()
            scheduleFrame()
        }
    }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    // =====================================================================
    // API publique
    // =====================================================================

    /** Pochette : dessinee comme etiquette centrale (inset 31%). null -> etiquette unie (dominante). */
    fun setCover(bitmap: Bitmap?) {
        if (cover === bitmap) return
        cover = bitmap
        labelDirty = true
        invalidate()
    }

    /** Couleur dominante de la palette (repli etiquette, fond du picture disc). */
    fun setDominant(color: Int) {
        val c = opaque(color)
        if (c == dominant) return
        dominant = c
        labelDirty = true
        picDirty = true
        invalidate()
    }

    /** Couleur du corps du vinyle (null = #0b0b0e) ; clear = verre teinte translucide. */
    fun setVinyl(color: Int?, clear: Boolean) {
        val c = opaque(color ?: if (clear) CLEAR_DEFAULT else VINYL_DEFAULT)
        if (c == vinyl && clear == this.clear) return
        if (clear != this.clear) shadowDirty = true
        vinyl = c
        this.clear = clear
        bodyDirty = true
        invalidate()
    }

    /**
     * Picture disc : image imprimee sur tout le disque (center-crop), decalee de ox/oy % du
     * diametre et zoomee de `scale` autour du centre (comme la transform CSS de .pic).
     * null = disque normal.
     */
    fun setPictureDisc(bitmap: Bitmap?, ox: Float, oy: Float, scale: Float) {
        val s = if (scale > 0f && scale.isFinite()) scale else 1f
        val x = if (ox.isFinite()) ox else 0f
        val y = if (oy.isFinite()) oy else 0f
        if (picture === bitmap && picOx == x && picOy == y && picScale == s) return
        picture = bitmap
        picOx = x
        picOy = y
        picScale = s
        picDirty = true
        invalidate()
    }

    fun setSpinning(spin: Boolean) {
        if (spinning == spin) return
        spinning = spin
        if (spin) {
            if (isAttachedToWindow) scheduleFrame()
        } else {
            stopFrames()
        }
    }

    // =====================================================================
    // Cycle de vie
    // =====================================================================

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (spinning) scheduleFrame()
    }

    override fun onDetachedFromWindow() {
        stopFrames()
        releaseBitmaps()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            if (spinning && isAttachedToWindow) scheduleFrame()
        } else {
            stopFrames()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        releaseBitmaps()
        if (w <= 0 || h <= 0) {
            diameter = 0
            labelDiameter = 0
            radius = 0f
            return
        }
        val size = min(w, h).toFloat()
        margin = size * MARGIN
        diameter = (size - 2f * margin).toInt()
        radius = diameter / 2f
        labelDiameter = (diameter * (1f - 2f * LABEL_INSET)).toInt()
        cx = w / 2f
        cy = h / 2f
        shadowDst.set(0f, 0f, w.toFloat(), h.toFloat())
        picDst.set(cx - radius, cy - radius, cx + radius, cy + radius)
    }

    // =====================================================================
    // Dessin par frame : uniquement des blits
    // =====================================================================

    override fun onDraw(canvas: Canvas) {
        if (diameter < 4 || labelDiameter < 2) return
        ensureBitmaps()
        val a = angle.toFloat()

        shadowBmp?.let { canvas.drawBitmap(it, null, shadowDst, bmpPaint) }

        val pic = picBmp
        if (pic != null) {
            // Picture disc : tout le disque tourne.
            canvas.save()
            canvas.rotate(a, cx, cy)
            canvas.drawBitmap(pic, null, picDst, bmpPaint)   // bitmap <= PIC_MAX px, etire au diametre
            canvas.restore()
        } else {
            bodyBmp?.let { canvas.drawBitmap(it, cx - radius, cy - radius, bmpPaint) }
            labelBmp?.let {
                val lr = it.width / 2f
                canvas.save()
                canvas.rotate(a, cx, cy)
                canvas.drawBitmap(it, cx - lr, cy - lr, bmpPaint)
                canvas.restore()
            }
        }
    }

    // =====================================================================
    // Construction des caches
    // =====================================================================

    private fun ensureBitmaps() {
        if (shadowDirty || shadowBmp == null) {
            shadowBmp?.recycle()
            shadowBmp = buildShadow()
            shadowDirty = false
        }
        if (picture != null) {
            if (picDirty || picBmp == null) {
                picBmp?.recycle()
                picBmp = buildPicture()
                picDirty = false
            }
        } else {
            picBmp?.recycle()
            picBmp = null
            if (bodyDirty || bodyBmp == null) {
                bodyBmp?.recycle()
                bodyBmp = buildBody()
                bodyDirty = false
            }
            if (labelDirty || labelBmp == null) {
                labelBmp?.recycle()
                labelBmp = buildLabel()
                labelDirty = false
            }
        }
    }

    private fun releaseBitmaps() {
        shadowBmp?.recycle(); shadowBmp = null
        bodyBmp?.recycle(); bodyBmp = null
        labelBmp?.recycle(); labelBmp = null
        picBmp?.recycle(); picBmp = null
        shadowDirty = true
        bodyDirty = true
        labelDirty = true
        picDirty = true
    }

    private fun newBitmap(w: Int, h: Int): Bitmap? {
        if (w <= 0 || h <= 0) return null
        return try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /** Epaisseur equivalente a "1px" du CSS a 1080p, mise a l'echelle du disque. */
    private fun px1(): Float = max(1f, diameter / REF_DIAMETER)

    /** Ombre portee douce (0 3vh 8vh rgba(0,0,0,.6)) : rendue a 1/4 de resolution, etiree au blit. */
    private fun buildShadow(): Bitmap? {
        val k = 0.25f
        val bmp = newBitmap(max(1, (width * k).toInt()), max(1, (height * k).toInt())) ?: return null
        val c = Canvas(bmp)
        val offY = margin * 0.35f
        val outer = radius + margin * 0.65f           // reste dans la vue : offY + outer <= radius + margin
        val innerStop = ((radius - margin * 0.5f) / outer).coerceIn(0f, 0.99f)
        val alpha = if (clear) 102 else 153           // .4 verre / .6 vinyle
        val dark = Color.argb(alpha, 0, 0, 0)
        shaderPaint.shader = RadialGradient(
            cx * k, (cy + offY) * k, outer * k,
            intArrayOf(dark, dark, Color.TRANSPARENT), floatArrayOf(0f, innerStop, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawCircle(cx * k, (cy + offY) * k, outer * k, shaderPaint)
        shaderPaint.shader = null
        return bmp
    }

    /** Corps du disque (fixe) : vinyle normal ou verre teinte. Ne contient PAS l'etiquette. */
    private fun buildBody(): Bitmap? {
        val d = diameter
        val bmp = newBitmap(d, d) ?: return null
        val c = Canvas(bmp)
        val r = d / 2f
        val p1 = px1()

        if (!clear) {
            // Fond vinyle
            fill.color = vinyl
            c.drawCircle(r, r, r, fill)
            // Sillons : 1.5px transparent / 3.5px rgba(0,0,0,.42), repetes
            val period = max(3f, 5f * p1)
            val dark = Color.argb(107, 0, 0, 0)
            shaderPaint.shader = RadialGradient(
                r, r, period,
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, dark, dark),
                floatArrayOf(0f, 0.3f, 0.3f, 1f), Shader.TileMode.REPEAT
            )
            c.drawCircle(r, r, r, shaderPaint)
            // Reflet : blanc 20% a 34%/26% -> 0 a 42%
            shaderPaint.shader = RadialGradient(
                d * 0.34f, d * 0.26f, d * 0.42f,
                Color.argb(51, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
            c.drawCircle(r, r, r, shaderPaint)
            // Vignette interieure (inset 0 0 6vh rgba(0,0,0,.5))
            shaderPaint.shader = RadialGradient(
                r, r, r,
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(128, 0, 0, 0)),
                floatArrayOf(0f, 0.8f, 1f), Shader.TileMode.CLAMP
            )
            c.drawCircle(r, r, r, shaderPaint)
            // Bord 1px blanc 5%
            stroke.strokeWidth = p1
            stroke.color = Color.argb(13, 255, 255, 255)
            c.drawCircle(r, r, r - p1 / 2f, stroke)
        } else {
            // Verre teinte : couleur du vinyle a ~32% au centre -> ~18% au bord
            shaderPaint.shader = RadialGradient(
                r, r, r, withAlpha(vinyl, 82), withAlpha(vinyl, 46), Shader.TileMode.CLAMP
            )
            c.drawCircle(r, r, r, shaderPaint)
            // Sillons clairs : 3px transparent / 3px blanc 8%
            val period = max(3f, 6f * p1)
            val light = Color.argb(20, 255, 255, 255)
            shaderPaint.shader = RadialGradient(
                r, r, period,
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, light, light),
                floatArrayOf(0f, 0.5f, 0.5f, 1f), Shader.TileMode.REPEAT
            )
            c.drawCircle(r, r, r, shaderPaint)
            // Reflet lineaire 125deg : blanc 45% -> 8% a 24% -> 0 a 48%
            val dx = 0.819f
            val dy = 0.574f
            val half = d * 1.393f / 2f
            shaderPaint.shader = LinearGradient(
                r - dx * half, r - dy * half, r + dx * half, r + dy * half,
                intArrayOf(Color.argb(115, 255, 255, 255), Color.argb(20, 255, 255, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.24f, 0.48f), Shader.TileMode.CLAMP
            )
            c.drawCircle(r, r, r, shaderPaint)
            // Reflet radial : blanc 55% a 30%/22% -> 0 a 44%
            shaderPaint.shader = RadialGradient(
                d * 0.30f, d * 0.22f, d * 0.44f,
                Color.argb(140, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
            c.drawCircle(r, r, r, shaderPaint)
            // Lumiere en haut / ombre en bas (inset 0 3vh 7vh blanc .16 ; inset 0 -2vh 6vh noir .2)
            shaderPaint.shader = LinearGradient(
                0f, 0f, 0f, d.toFloat(),
                intArrayOf(Color.argb(41, 255, 255, 255), Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(51, 0, 0, 0)),
                floatArrayOf(0f, 0.35f, 0.65f, 1f), Shader.TileMode.CLAMP
            )
            c.drawCircle(r, r, r, shaderPaint)
            // Anneau irise (conic from 210deg, masque 72%..100%), screen, alpha .35
            val sweep = SweepGradient(r, r, IRIDESCENT, null)
            matrix.reset()
            matrix.setRotate(120f, r, r)      // 210deg CSS (depuis le haut) = 120deg depuis 3h
            sweep.setLocalMatrix(matrix)
            val mask = RadialGradient(
                r, r, r,
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.WHITE, Color.WHITE, Color.TRANSPARENT),
                floatArrayOf(0f, 0.72f, 0.84f, 0.97f, 1f), Shader.TileMode.CLAMP
            )
            shaderPaint.shader = ComposeShader(sweep, mask, PorterDuff.Mode.DST_IN)
            shaderPaint.xfermode = screenMode
            shaderPaint.alpha = 89
            c.drawCircle(r, r, r, shaderPaint)
            shaderPaint.xfermode = null
            shaderPaint.alpha = 255
            // Bord verre 2px blanc 50%
            stroke.strokeWidth = 2f * p1
            stroke.color = Color.argb(128, 255, 255, 255)
            c.drawCircle(r, r, r - p1, stroke)
        }

        // Lisere facon label papier autour de l'etiquette (0 0 0 .5vh rgba(0,0,0,.22)) : concentrique, donc fixe
        val lr = labelDiameter / 2f
        val ring = max(1f, d * 0.005f)
        stroke.strokeWidth = ring
        stroke.color = Color.argb(56, 0, 0, 0)
        c.drawCircle(r, r, lr + ring / 2f, stroke)

        shaderPaint.shader = null
        return bmp
    }

    /** Etiquette (tourne) : pochette center-crop + vignette + anneau 1px + trou central. */
    private fun buildLabel(): Bitmap? {
        val l = labelDiameter
        val bmp = newBitmap(l, l) ?: return null
        val c = Canvas(bmp)
        val r = l / 2f
        val p1 = px1()

        fill.color = dominant
        c.drawCircle(r, r, r, fill)

        val cv = cover
        if (cv != null && !cv.isRecycled && cv.width > 0 && cv.height > 0) {
            val s = max(l.toFloat() / cv.width, l.toFloat() / cv.height)
            matrix.reset()
            matrix.setScale(s, s)
            matrix.postTranslate((l - cv.width * s) / 2f, (l - cv.height * s) / 2f)
            val shader = BitmapShader(cv, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader.setLocalMatrix(matrix)
            shaderPaint.shader = shader
            c.drawCircle(r, r, r, shaderPaint)
        }

        // Vignette de bord : transparent a 52% -> noir .45 au bord (+ inset 2.5vh noir .4)
        shaderPaint.shader = RadialGradient(
            r, r, r,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(90, 0, 0, 0), Color.argb(140, 0, 0, 0)),
            floatArrayOf(0f, 0.52f, 0.9f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(r, r, r, shaderPaint)
        // Anneau interieur 1px blanc 16%
        stroke.strokeWidth = p1
        stroke.color = Color.argb(41, 255, 255, 255)
        c.drawCircle(r, r, r - p1 / 2f, stroke)

        drawHole(c, r, r, diameter.toFloat(), p1)
        shaderPaint.shader = null
        return bmp
    }

    /**
     * Picture disc (tourne en entier) : fond dominant + image recadree/decalee/zoomee, vignette, bord, trou.
     * Rendu a PIC_MAX px maximum (etire au blit) pour menager le GPU. Tout ce qui est hors du cercle
     * reste transparent : le fond est un CERCLE (pas un rectangle), l'image est deposee en SRC_ATOP
     * (elle n'existe que la ou le cercle existe, bord anti-aliase conserve), les passes suivantes
     * (vignette, bord, trou) sont des cercles.
     */
    private fun buildPicture(): Bitmap? {
        val img = picture ?: return null
        val d = min(diameter, PIC_MAX)
        val bmp = newBitmap(d, d) ?: return null
        val c = Canvas(bmp)
        val r = d / 2f
        val p1 = max(1f, d / REF_DIAMETER)

        fill.color = dominant
        c.drawCircle(r, r, r, fill)
        if (!img.isRecycled && img.width > 0 && img.height > 0) {
            // center / cover
            val s = max(d.toFloat() / img.width, d.toFloat() / img.height)
            matrix.reset()
            matrix.setScale(s, s)
            matrix.postTranslate((d - img.width * s) / 2f, (d - img.height * s) / 2f)
            // transform: translate(ox%, oy%) scale(s) -> scale autour du centre puis translation
            matrix.postScale(picScale, picScale, r, r)
            matrix.postTranslate(picOx / 100f * d, picOy / 100f * d)
            c.drawBitmap(img, matrix, atopPaint)
        }

        // Vignette interieure (inset 0 0 6vh rgba(0,0,0,.45))
        shaderPaint.shader = RadialGradient(
            r, r, r,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(115, 0, 0, 0)),
            floatArrayOf(0f, 0.8f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(r, r, r, shaderPaint)
        // Bord 1px blanc 8%
        stroke.strokeWidth = p1
        stroke.color = Color.argb(20, 255, 255, 255)
        c.drawCircle(r, r, r - p1 / 2f, stroke)

        drawHole(c, r, r, d.toFloat(), p1)
        shaderPaint.shader = null
        return bmp
    }

    /** Trou central : 4.5% du diametre du disque (discD, en px du bitmap), #060608, lisere 1px noir .7. */
    private fun drawHole(c: Canvas, x: Float, y: Float, discD: Float, p1: Float) {
        val hr = discD * HOLE / 2f
        fill.color = HOLE_COLOR
        c.drawCircle(x, y, hr, fill)
        stroke.strokeWidth = p1
        stroke.color = Color.argb(179, 0, 0, 0)
        c.drawCircle(x, y, hr + p1 / 2f, stroke)
    }

    // =====================================================================
    // Rotation (Choreographer)
    // =====================================================================

    private fun scheduleFrame() {
        if (frameScheduled) return
        frameScheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopFrames() {
        if (frameScheduled) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            frameScheduled = false
        }
        lastFrameNanos = 0L
    }

    // =====================================================================
    // Utilitaires couleur
    // =====================================================================

    private fun opaque(color: Int): Int = color or 0xFF000000.toInt()

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)
}
