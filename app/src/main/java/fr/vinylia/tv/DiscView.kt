package fr.vinylia.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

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
        const val LABEL_MAX = 360           // taille max (px) du bitmap etiquette (etire au blit)
        const val HALF_RATE = true          // rotation rendue un vsync sur deux (30 fps)
        val VINYL_DEFAULT: Int = Color.rgb(0x0B, 0x0B, 0x0E)
        val DOM_DEFAULT: Int = Color.rgb(0x14, 0x14, 0x16)
        val HOLE_COLOR: Int = Color.rgb(0x06, 0x06, 0x08)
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
    /** Stries radiales asymetriques (tournent avec l'etiquette) : depend seulement de la taille. */
    private var streaksBmp: Bitmap? = null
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
    /** Masque radial des stries (applique sur tout le bitmap, donc en drawRect). */
    private val dstInMode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    /** Rectangle du disque dans la vue : cible des blits etires (picture disc, stries demi-resolution). */
    private val discDst = RectF()
    /** Rectangle de l'etiquette dans la vue : cible du blit etire du bitmap etiquette (<= LABEL_MAX px). */
    private val labelDst = RectF()
    /** Reflet haut-gauche FIXE, dessine par-dessus les stries qui tournent (shader prepare hors frame). */
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val wedgePath = Path()
    private val wedgeRect = RectF()
    private val matrix = Matrix()

    // ---- rotation ----
    private var angle = 0.0
    private var lastFrameNanos = 0L
    private var frameScheduled = false
    /** true = on saute ce vsync (rendu a 30 fps : 2.4 deg par image a 5 s/tour, assez fluide). */
    private var skipVsync = false
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameScheduled = false
            if (!spinning || !isAttachedToWindow) {
                lastFrameNanos = 0L
                return
            }
            if (HALF_RATE) {
                skipVsync = !Vsync.even(frameTimeNanos)
                if (skipVsync) {
                    scheduleFrame()          // un vsync sur deux sans redessiner
                    return
                }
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
        // Pas de calque materiel : le contenu change a chaque image, un calque serait re-rendu
        // PUIS recomposite (double remplissage). On dessine directement dans la fenetre.
        setLayerType(LAYER_TYPE_NONE, null)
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

    /**
     * Couleur du corps du vinyle (null = #0b0b0e). clear = verre teinte : le corps est la couleur
     * du vinyle a 60% d'alpha, uniforme sur tout le disque (le fond transparait), sillons visibles ;
     * l'etiquette reste 100% opaque.
     */
    fun setVinyl(color: Int?, clear: Boolean) {
        val c = opaque(color ?: VINYL_DEFAULT)
        if (c == vinyl && clear == this.clear) return
        if (clear != this.clear) shadowDirty = true
        vinyl = c
        this.clear = clear
        bodyDirty = true
        updateSheen()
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
        discDst.set(cx - radius, cy - radius, cx + radius, cy + radius)
        val lr = labelDiameter / 2f
        labelDst.set(cx - lr, cy - lr, cx + lr, cy + lr)
        updateSheen()
    }

    /** Reflet : blanc 20% (28% en clear) a 34%/26% du disque -> 0 a 42%, en coordonnees vue. */
    private fun updateSheen() {
        if (diameter < 4) {
            sheenPaint.shader = null
            return
        }
        val d = diameter.toFloat()
        sheenPaint.shader = RadialGradient(
            cx - radius + d * 0.34f, cy - radius + d * 0.26f, d * 0.42f,
            Color.argb(if (clear) 71 else 51, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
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
            canvas.drawBitmap(pic, null, discDst, bmpPaint)  // bitmap <= PIC_MAX px, etire au diametre
            canvas.restore()
        } else {
            // 1. corps fixe (fond + sillons concentriques + vignette + bord)
            bodyBmp?.let { canvas.drawBitmap(it, cx - radius, cy - radius, bmpPaint) }
            // 2. stries radiales + etiquette : tournent ensemble, meme angle
            canvas.save()
            canvas.rotate(a, cx, cy)
            streaksBmp?.let { canvas.drawBitmap(it, null, discDst, bmpPaint) }   // demi-resolution, etire x2
            labelBmp?.let { canvas.drawBitmap(it, null, labelDst, bmpPaint) }    // <= LABEL_MAX px, etire
            canvas.restore()
            // 3. reflet fixe en haut a gauche, par-dessus les stries (eclairage realiste)
            if (sheenPaint.shader != null) canvas.drawCircle(cx, cy, radius, sheenPaint)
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
            if (streaksBmp == null) streaksBmp = buildStreaks()
        }
    }

    private fun releaseBitmaps() {
        shadowBmp?.recycle(); shadowBmp = null
        bodyBmp?.recycle(); bodyBmp = null
        labelBmp?.recycle(); labelBmp = null
        picBmp?.recycle(); picBmp = null
        streaksBmp?.recycle(); streaksBmp = null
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
        val dark = Color.argb(if (clear) 128 else 153, 0, 0, 0)   // rgba(0,0,0,.6) ; .5 en clear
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

        // Meme pipeline pour un vinyle normal et un vinyle "clear" ; seuls les parametres changent.
        // clear = verre teinte : couleur UNIFORME a 60% d'alpha sur tout le disque (le fond
        // transparait uniformement), sillons sombres un peu plus legers + quelques anneaux clairs,
        // reflet moderé, vignette plus douce, bord blanc 35%.

        // Fond vinyle (uniforme)
        fill.color = if (clear) withAlpha(vinyl, 153) else vinyl
        c.drawCircle(r, r, r, fill)
        // Sillons sombres : 1.5px transparent / 3.5px rgba(0,0,0,.42) (.30 en clear), repetes
        val period = max(3f, 5f * p1)
        val dark = Color.argb(if (clear) 77 else 107, 0, 0, 0)
        shaderPaint.shader = RadialGradient(
            r, r, period,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, dark, dark),
            floatArrayOf(0f, 0.3f, 0.3f, 1f), Shader.TileMode.REPEAT
        )
        c.drawCircle(r, r, r, shaderPaint)
        if (clear) {
            // Quelques anneaux clairs espaces (blanc 6%, 1 anneau sur ~5 periodes) : scintillement du verre
            val light = Color.argb(15, 255, 255, 255)
            shaderPaint.shader = RadialGradient(
                r, r, period * 5f,
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, light, light, Color.TRANSPARENT, Color.TRANSPARENT),
                floatArrayOf(0f, 0.40f, 0.40f, 0.52f, 0.52f, 1f), Shader.TileMode.REPEAT
            )
            c.drawCircle(r, r, r, shaderPaint)
        }
        // (le reflet haut-gauche n'est PAS dans ce bitmap : il est dessine par-dessus les stries
        //  qui tournent, voir sheenPaint / onDraw)
        // Vignette interieure (inset 0 0 6vh rgba(0,0,0,.5) ; .25 en clear)
        shaderPaint.shader = RadialGradient(
            r, r, r,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(if (clear) 64 else 128, 0, 0, 0)),
            floatArrayOf(0f, 0.8f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(r, r, r, shaderPaint)
        // Bord : 1px blanc 5% (1.5px blanc 35% en clear)
        val rimW = if (clear) 1.5f * p1 else p1
        stroke.strokeWidth = rimW
        stroke.color = Color.argb(if (clear) 89 else 13, 255, 255, 255)
        c.drawCircle(r, r, r - rimW / 2f, stroke)

        // Lisere facon label papier autour de l'etiquette (0 0 0 .5vh rgba(0,0,0,.22)) : concentrique, donc fixe
        val lr = labelDiameter / 2f
        val ring = max(1f, d * 0.005f)
        stroke.strokeWidth = ring
        stroke.color = Color.argb(56, 0, 0, 0)
        c.drawCircle(r, r, lr + ring / 2f, stroke)

        shaderPaint.shader = null
        return bmp
    }

    /**
     * Stries radiales asymetriques (tournent avec l'etiquette) pour rendre la rotation du corps
     * perceptible : ~35 fines stries (0.6-2.5 deg) alternant blanc/noir TRES faibles (blanc <= 8,
     * noir <= 10 avant attenuation), a des angles pseudo-aleatoires deterministes (Random seede),
     * bords doux (triple passe), plus 3 larges "balayages" lumineux (20-30 deg, blanc ~6) : un
     * glint anisotrope qui derive, pas des veines. Un vinyle noir doit rester noir au premier regard.
     * Intensite : nulle au bord de l'etiquette, pleine seulement entre 60% et 78% du rayon,
     * nulle au bord (masque DST_IN). Hors du cercle : transparent.
     */
    private fun buildStreaks(): Bitmap? {
        val d = max(2, diameter / 2)                  // demi-resolution (motif doux), etire x2 au blit
        val bmp = newBitmap(d, d) ?: return null
        val c = Canvas(bmp)
        val r = d / 2f
        val rnd = Random(0x56494E59)                 // "VINY" : stable d'un lancement a l'autre
        val inner = r * 0.36f                         // juste sous le bord de l'etiquette (38%)
        val outer = r
        val midR = r * 0.68f
        val degToPx = (Math.PI / 180.0 * midR).toFloat()

        // Larges balayages lumineux (secteurs), bords adoucis par 3 secteurs imbriques
        wedgeRect.set(0f, 0f, d.toFloat(), d.toFloat())
        fill.style = Paint.Style.FILL
        for (i in 0 until 3) {
            val start = rnd.nextFloat() * 360f
            val sweep = 20f + rnd.nextFloat() * 10f                 // 20-30 deg : nappe douce
            for (pass in 0 until 3) {
                val shrink = pass * 3f
                fill.color = Color.argb(2, 255, 255, 255)          // 3 x 2 = ~6 au coeur
                wedgePath.reset()
                wedgePath.moveTo(r, r)
                wedgePath.arcTo(wedgeRect, start + shrink, sweep - 2f * shrink, false)
                wedgePath.close()
                c.drawPath(wedgePath, fill)
            }
        }

        // Fines stries : lignes radiales, triple passe (large/faible -> fine/forte) = bord doux
        val count = 35
        for (i in 0 until count) {
            val ang = Math.toRadians((rnd.nextFloat() * 360f).toDouble())
            val widthDeg = 0.6f + rnd.nextFloat() * 1.9f
            val w = max(1f, widthDeg * degToPx)
            val white = i % 2 == 0
            // blanc 4-8, noir 5-10 (avant la triple passe /4, /3, /2)
            val alpha = if (white) 4 + rnd.nextInt(5) else 5 + rnd.nextInt(6)
            val cosA = Math.cos(ang).toFloat()
            val sinA = Math.sin(ang).toFloat()
            val x0 = r + cosA * inner
            val y0 = r + sinA * inner
            val x1 = r + cosA * outer
            val y1 = r + sinA * outer
            val lum = if (white) 255 else 0
            streakPaint.strokeWidth = w * 2.2f
            streakPaint.color = Color.argb(alpha / 4, lum, lum, lum)
            c.drawLine(x0, y0, x1, y1, streakPaint)
            streakPaint.strokeWidth = w * 1.5f
            streakPaint.color = Color.argb(alpha / 3, lum, lum, lum)
            c.drawLine(x0, y0, x1, y1, streakPaint)
            streakPaint.strokeWidth = w
            streakPaint.color = Color.argb(alpha / 2, lum, lum, lum)
            c.drawLine(x0, y0, x1, y1, streakPaint)
        }

        // Masque radial (DST_IN sur TOUT le bitmap) : 0 sous l'etiquette (38%), montee douce,
        // plein seulement entre 60% et 78%, descente douce jusqu'a 0 au bord
        shaderPaint.shader = RadialGradient(
            r, r, r,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.WHITE, Color.WHITE, Color.TRANSPARENT),
            floatArrayOf(0f, 0.38f, 0.60f, 0.78f, 1f), Shader.TileMode.CLAMP
        )
        shaderPaint.xfermode = dstInMode
        c.drawRect(0f, 0f, d.toFloat(), d.toFloat(), shaderPaint)
        shaderPaint.xfermode = null
        shaderPaint.shader = null
        return bmp
    }

    /**
     * Etiquette (tourne) : pochette center-crop + vignette + anneau 1px + trou central.
     * Rendue a LABEL_MAX px maximum et etiree au blit (labelDst) ; les epaisseurs et le trou
     * sont exprimes dans l'echelle du bitmap (facteur k).
     */
    private fun buildLabel(): Bitmap? {
        val l = min(labelDiameter, LABEL_MAX)
        val bmp = newBitmap(l, l) ?: return null
        val c = Canvas(bmp)
        val r = l / 2f
        val k = l.toFloat() / labelDiameter            // echelle bitmap / vue (<= 1)
        val p1 = max(1f, px1() * k)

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

        drawHole(c, r, r, diameter * k, p1)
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
