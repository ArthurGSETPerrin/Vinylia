package fr.vinylia.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Outline
import android.os.Handler
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.Interpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.util.Calendar
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Ecran « Mur d'ecoute » : les 7 dernieres ecoutes en casier, l'album selectionne au
 * centre en grand, les autres plus petits et plus sombres avec la distance.
 * Source : GET /api/history?limit=7 si disponible, sinon l'historique local.
 */
class WallScreen(
    private val activity: Activity,
    private val overlay: View,
    private val io: Executor,
    private val main: Handler,
    private val cache: CoverCache,
    private val ease: Interpolator,
    private val server: () -> String,
    private val local: HistoryStore,
    private val onPick: (String) -> Unit
) {
    private val items: FrameLayout = overlay.findViewById(R.id.wall_items)
    private val meta: View = overlay.findViewById(R.id.wall_meta)
    private val title: TextView = overlay.findViewById(R.id.wall_title)
    private val artist: TextView = overlay.findViewById(R.id.wall_artist)
    private val whenTv: TextView = overlay.findViewById(R.id.wall_when)
    private val empty: TextView = overlay.findViewById(R.id.wall_empty)

    private var vw = 0f; private var vh = 0f; private var px = 1f
    private var list: List<Played> = emptyList()
    private val views = ArrayList<ImageView>()
    private var sel = 0
    private var loadSeq = 0

    val isShowing get() = overlay.visibility == View.VISIBLE

    init {
        title.setFontVariationSettings("'wght' 600, 'opsz' 48")
        artist.setFontVariationSettings("'wght' 400, 'opsz' 30")
        whenTv.setFontVariationSettings("'wght' 500")
        empty.setFontVariationSettings("'wght' 400")
    }

    fun layout(vw: Float, vh: Float, cssPx: Float) {
        this.vw = vw; this.vh = vh; this.px = cssPx
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 2.4f * vw)
        artist.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.4f * vw)
        whenTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.9f * vw); whenTv.letterSpacing = 0.2f
        empty.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.2f * vw); empty.letterSpacing = 0.1f
        val lp = meta.layoutParams as FrameLayout.LayoutParams
        lp.topMargin = (50 * vh + 15 * vh + 4 * vh).roundToInt()
        lp.width = (60 * vw).roundToInt()
        (artist.layoutParams as android.view.ViewGroup.MarginLayoutParams).topMargin = (0.8f * vh).roundToInt()
        (whenTv.layoutParams as android.view.ViewGroup.MarginLayoutParams).topMargin = (1.6f * vh).roundToInt()
        if (list.isNotEmpty()) { rebuild(); place(false) }
    }

    fun show() {
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f
        overlay.animate().alpha(1f).setDuration(250).setInterpolator(ease)
        setList(local.list(7))
        val seq = ++loadSeq
        val url = server()
        io.execute {
            val remote = Api.history(url, 7)
            if (remote == null) return@execute
            main.post { if (seq == loadSeq && isShowing && !activity.isDestroyed) setList(remote) }
        }
    }

    /** Ferme ET libere les pochettes du casier (reconstruit au prochain show()). */
    fun hide() {
        overlay.animate().cancel()
        overlay.visibility = View.GONE
        for (v in views) { v.animate().cancel(); v.setImageDrawable(null); v.tag = null }
        items.removeAllViews(); views.clear()
        list = emptyList()
        cache.evictAll()
    }

    /** Fleches gauche / droite. */
    fun move(dir: Int) {
        if (list.isEmpty()) return
        val n = (sel + dir).coerceIn(0, list.size - 1)
        if (n == sel) return
        sel = n
        place(true)
        showMeta(true)
    }

    fun pickCurrent() {
        val p = list.getOrNull(sel) ?: return
        onPick(p.id)
    }

    private fun setList(l: List<Played>) {
        val same = l.size == list.size && l.indices.all { l[it].id == list[it].id }
        list = l
        if (!same) { sel = 0; rebuild() }
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        meta.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        place(false)
        showMeta(false)
    }

    private fun rebuild() {
        items.removeAllViews(); views.clear()
        if (vw == 0f) return
        val size = (30 * vh).roundToInt()
        val radius = 10f * px
        val base = server().trimEnd('/')
        for (p in list) {
            val iv = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#141416"))
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius)
                }
                clipToOutline = true
                elevation = 3 * vh
            }
            items.addView(iv, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            views.add(iv)
            if (p.cover.isNotBlank()) cache.load(base + p.cover, iv)
        }
    }

    /** Position / echelle / opacite de chaque item selon sa distance a la selection. */
    private fun place(animated: Boolean) {
        if (vw == 0f) return
        val big = 30 * vh
        for ((i, v) in views.withIndex()) {
            val d = i - sel
            val ad = abs(d)
            val s = when (ad) { 0 -> 1f; 1 -> 0.72f; else -> 0.6f }
            val a = when (ad) { 0 -> 1f; 1 -> 0.55f; 2, 3 -> 0.35f; else -> 0f }
            var x = 0f
            if (ad >= 1) x += big / 2f + big * 0.72f / 2f + 2 * vw
            if (ad >= 2) x += big * 0.72f / 2f + big * 0.6f / 2f + 1.5f * vw
            if (ad >= 3) x += (ad - 2) * (big * 0.6f + 1.5f * vw)
            if (d < 0) x = -x
            val z = (10 - ad) * px
            if (animated) {
                v.animate().translationX(x).scaleX(s).scaleY(s).alpha(a).translationZ(z).setDuration(250).setInterpolator(ease)
            } else {
                v.animate().cancel()
                v.translationX = x; v.scaleX = s; v.scaleY = s; v.alpha = a; v.translationZ = z
            }
        }
    }

    private fun showMeta(animated: Boolean) {
        val p = list.getOrNull(sel) ?: return
        val apply = {
            title.text = p.title
            artist.text = p.artist
            whenTv.text = playedLabel(p.ts)
        }
        if (animated) {
            meta.animate().alpha(0f).setDuration(120).setInterpolator(ease).withEndAction {
                apply(); meta.animate().alpha(1f).setDuration(150).setInterpolator(ease)
            }
        } else { meta.animate().cancel(); meta.alpha = 1f; apply() }
    }

    /** « Joué il y a 12 min / 3 h / 2 j » ou « Joué le 4 déc. ». */
    private fun playedLabel(ts: Long): String {
        if (ts <= 0L) return activity.getString(R.string.wall_played_unknown)
        val diff = System.currentTimeMillis() - ts
        val min = diff / 60_000
        val rel = when {
            min < 1 -> activity.getString(R.string.wall_played_now)
            min < 60 -> activity.getString(R.string.wall_played_min, min)
            min < 24 * 60 -> activity.getString(R.string.wall_played_h, min / 60)
            min < 7 * 24 * 60 -> activity.getString(R.string.wall_played_d, min / (24 * 60))
            else -> {
                val c = Calendar.getInstance().apply { timeInMillis = ts }
                activity.getString(R.string.wall_played_date, c.get(Calendar.DAY_OF_MONTH), MOIS[c.get(Calendar.MONTH)])
            }
        }
        return rel
    }

    private companion object {
        val MOIS = arrayOf("janv.", "févr.", "mars", "avr.", "mai", "juin", "juil.", "août", "sept.", "oct.", "nov.", "déc.")
    }
}
