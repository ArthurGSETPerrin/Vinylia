package fr.vinylia.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import java.net.HttpURLConnection
import java.net.URL

/** Telechargement + preparation des images (pochette, picture disc, reflet). */
object Images {

    /**
     * Charge l'image en la sous-echantillonnant pour ne pas descendre sous `maxSide` px
     * (le resultat fait entre maxSide et 2*maxSide de cote).
     */
    fun fetch(url: String, maxSide: Int, config: Bitmap.Config = Bitmap.Config.ARGB_8888): Bitmap? {
        val bytes = try {
            (URL(url).openConnection() as HttpURLConnection).run {
                connectTimeout = 8_000; readTimeout = 15_000
                inputStream.use { it.readBytes() }
            }
        } catch (_: Exception) { return null }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxSide && bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = config
        }
        val raw = try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) } catch (_: Throwable) { null } ?: return null
        // inSampleSize ne donne qu'une puissance de 2 (resultat entre maxSide et 2*maxSide) :
        // on ramene exactement le grand cote a maxSide et on libere l'intermediaire.
        val longSide = maxOf(raw.width, raw.height)
        if (longSide <= maxSide) return raw
        val k = maxSide.toFloat() / longSide
        val sw = (raw.width * k).toInt().coerceAtLeast(1)
        val sh = (raw.height * k).toInt().coerceAtLeast(1)
        return try {
            val scaled = Bitmap.createScaledBitmap(raw, sw, sh, true)
            if (scaled !== raw) raw.recycle()
            scaled
        } catch (_: Throwable) { raw.recycle(); null }
    }

    /**
     * Reflet de la pochette (.reflection) : bande du bas de la pochette, retournee,
     * adoucie (reduite a 256 px de large = flou gratuit), et fondue vers le bas
     * (mask : opaque .9 cote pochette -> transparent a 32 % de la hauteur).
     * `ratio` = hauteur / largeur du reflet (26 % en CSS). Calcule une seule fois par pochette ;
     * null si la memoire manque (le reflet est alors simplement omis).
     */
    /** `w` : largeur de travail (plus petit = plus flou), `topAlpha` : opacite cote pochette, `fade` : fraction de la hauteur ou le reflet disparait. */
    /**
     * Version floue de la pochette (profondeur de champ des cartes lointaines) : reduite a 64 px,
     * flou boite 3 passes (~gaussien) en logiciel, re-agrandie a 192 px. Calculee une fois par pochette.
     */
    fun soften(cover: Bitmap): Bitmap? = try {
        val n = 64
        val small = Bitmap.createScaledBitmap(cover, n, n, true)
        val px = IntArray(n * n)
        small.getPixels(px, 0, n, 0, 0, n, n)
        if (small !== cover) small.recycle()
        val tmp = IntArray(n * n)
        repeat(3) { boxBlur(px, tmp, n, 2) }
        val blurred = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
        val out = Bitmap.createScaledBitmap(blurred, 192, 192, true)
        if (out !== blurred) blurred.recycle()
        out
    } catch (_: Throwable) { null }

    /** Flou boite separable de rayon r sur une image carree n x n (bords repetes). */
    private fun boxBlur(src: IntArray, tmp: IntArray, n: Int, r: Int) {
        val cnt = 2 * r + 1
        for (y in 0 until n) for (x in 0 until n) {
            var rr = 0; var g = 0; var b = 0
            for (k in -r..r) { val p = src[y * n + (x + k).coerceIn(0, n - 1)]; rr += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255 }
            tmp[y * n + x] = (255 shl 24) or ((rr / cnt) shl 16) or ((g / cnt) shl 8) or (b / cnt)
        }
        for (y in 0 until n) for (x in 0 until n) {
            var rr = 0; var g = 0; var b = 0
            for (k in -r..r) { val p = tmp[(y + k).coerceIn(0, n - 1) * n + x]; rr += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255 }
            src[y * n + x] = (255 shl 24) or ((rr / cnt) shl 16) or ((g / cnt) shl 8) or (b / cnt)
        }
    }

    fun reflection(cover: Bitmap, ratio: Float = 0.26f, w: Int = 256, topAlpha: Float = 0.9f, fade: Float = 0.32f): Bitmap? =
        try { reflectionUnsafe(cover, ratio, w, topAlpha, fade) } catch (_: Throwable) { null }

    private fun reflectionUnsafe(cover: Bitmap, ratio: Float, w: Int, topAlpha: Float, fade: Float): Bitmap {
        val h = (w * ratio).toInt().coerceAtLeast(2)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        // Pochette etiree a w de large, retournee : son bord bas arrive en haut du reflet.
        val s = w.toFloat() / cover.width
        val m = Matrix().apply {
            setScale(s, -s)
            postTranslate(0f, cover.height * s)
        }
        c.drawBitmap(cover, m, Paint(Paint.FILTER_BITMAP_FLAG))
        // Masque alpha (DST_IN) : .9 en haut -> 0 a 32 % de la hauteur.
        val mask = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
                intArrayOf(Color.argb((topAlpha * 255).toInt().coerceIn(0, 255), 0, 0, 0), Color.TRANSPARENT, Color.TRANSPARENT),
                floatArrayOf(0f, fade.coerceIn(0.01f, 1f), 1f), Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), mask)
        return out
    }
}
