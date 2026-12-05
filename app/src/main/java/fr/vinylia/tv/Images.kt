package fr.vinylia.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import java.net.HttpURLConnection
import java.net.URL

/** Telechargement + preparation des pochettes, en gardant la memoire basse. */
object Images {

    /** Charge l'image en la sous-echantillonnant pour ne pas depasser `maxSide` px. */
    fun fetch(url: String, maxSide: Int): Bitmap? {
        val bytes = try {
            (URL(url).openConnection() as HttpURLConnection).run {
                connectTimeout = 8_000; readTimeout = 15_000
                inputStream.use { it.readBytes() }
            }
        } catch (_: Exception) { return null }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxSide && bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565   // 2 octets/pixel suffisent
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /**
     * Fond "floute" gratuit : on reduit la pochette a 24x24 (filtre bilineaire),
     * l'ImageView l'etire ensuite sur tout l'ecran. Saturation 1.35, luminosite 0.62
     * appliquees une fois ici, pas a chaque image.
     */
    fun blurredBackground(cover: Bitmap): Bitmap {
        val mid = Bitmap.createScaledBitmap(cover, 96, 96, true)
        val small = Bitmap.createScaledBitmap(mid, 24, 24, true)
        if (mid !== small) mid.recycle()
        val out = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val cm = ColorMatrix().apply {
            setSaturation(1.35f)
            postConcat(ColorMatrix().apply { setScale(0.62f, 0.62f, 0.62f, 1f) })
        }
        Canvas(out).drawBitmap(small, 0f, 0f, Paint().apply {
            colorFilter = ColorMatrixColorFilter(cm); isFilterBitmap = true
        })
        small.recycle()
        return out
    }
}
