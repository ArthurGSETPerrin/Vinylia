package fr.vinylia.tv

import android.graphics.Bitmap
import android.os.Handler
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.Executor

/**
 * Vignettes de pochettes (`side` px, RGB_565 : 360 px ~ 260 Ko) en cache LRU (`entries` entrees, ~6,7 Mo).
 * `load` ne pose la bitmap que si l'ImageView attend toujours la meme URL (tag) ; toutes les cibles
 * qui attendent une meme URL sont servies, et `onReady` est appele avec la bitmap (reflet, teinte).
 */
class CoverCache(private val io: Executor, private val main: Handler, private val side: Int = 360, entries: Int = 26) {

    private val cache = LruCache<String, Bitmap>(entries)
    private val waiting = HashMap<String, ArrayList<Pair<ImageView, ((Bitmap) -> Unit)?>>>()

    fun get(url: String): Bitmap? = cache.get(url)

    /** Vide le cache (a la fermeture de l'ecran Choisir : on rend la memoire a la TV). */
    fun evictAll() { cache.evictAll() }

    fun load(url: String, target: ImageView, onReady: ((Bitmap) -> Unit)? = null) {
        target.tag = url
        val hit = cache.get(url)
        if (hit != null) { target.setImageBitmap(hit); onReady?.invoke(hit); return }
        target.setImageDrawable(null)
        val list = waiting[url]
        if (list != null) { list.add(target to onReady); return }       // deja en cours : servie a l'arrivee
        waiting[url] = arrayListOf(target to onReady)
        io.execute {
            val bmp = Images.fetch(url, side, Bitmap.Config.RGB_565)
            main.post {
                val targets = waiting.remove(url) ?: return@post
                if (bmp == null) return@post
                cache.put(url, bmp)
                for ((t, cb) in targets) if (t.tag == url) { t.setImageBitmap(bmp); cb?.invoke(bmp) }
            }
        }
    }

    /** Re-pose la bitmap si elle est arrivee entre-temps (appele lors des rafraichissements). */
    fun refresh(target: ImageView) {
        val url = target.tag as? String ?: return
        if (target.drawable == null) cache.get(url)?.let { target.setImageBitmap(it) }
    }
}
