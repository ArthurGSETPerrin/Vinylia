package fr.vinylia.tv

import android.graphics.Bitmap
import android.os.Handler
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.Executor

/**
 * Vignettes de pochettes (300 px, RGB_565 ~ 180 Ko) en cache LRU (~40 entrees, ~7 Mo).
 * `load` ne pose la bitmap que si l'ImageView attend toujours la meme URL (tag).
 */
class CoverCache(private val io: Executor, private val main: Handler) {

    private val cache = LruCache<String, Bitmap>(40)
    private val pending = HashSet<String>()

    fun get(url: String): Bitmap? = cache.get(url)

    fun load(url: String, target: ImageView) {
        target.tag = url
        val hit = cache.get(url)
        if (hit != null) { target.setImageBitmap(hit); return }
        target.setImageDrawable(null)
        if (!pending.add(url)) return            // deja en cours : la cible sera servie par le post
        io.execute {
            val bmp = Images.fetch(url, 300, Bitmap.Config.RGB_565)
            main.post {
                pending.remove(url)
                if (bmp == null) return@post
                cache.put(url, bmp)
                // Toutes les cibles qui attendent cette URL : on ne connait que la derniere ;
                // les autres sont servies au prochain passage de loadVisible().
                if (target.tag == url) target.setImageBitmap(bmp)
            }
        }
    }

    /** Re-pose la bitmap si elle est arrivee entre-temps (appele lors des rafraichissements). */
    fun refresh(target: ImageView) {
        val url = target.tag as? String ?: return
        if (target.drawable == null) cache.get(url)?.let { target.setImageBitmap(it) }
    }
}
