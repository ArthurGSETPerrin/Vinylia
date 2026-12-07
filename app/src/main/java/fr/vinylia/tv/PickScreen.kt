package fr.vinylia.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.Interpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Ecran « Choisir » : grille de la collection (GET /api/albums), 6 colonnes, cellules
 * focusables au D-pad. OK sur une cellule -> GET /show?id=ID (le now-playing suit par SSE).
 * Les vignettes ne sont chargees que pour les rangees visibles (+/- 1), via CoverCache.
 */
class PickScreen(
    private val activity: Activity,
    private val overlay: View,
    private val io: Executor,
    private val main: Handler,
    private val cache: CoverCache,
    private val ease: Interpolator,
    private val server: () -> String,
    private val onPick: (String) -> Unit
) {
    private val title: TextView = overlay.findViewById(R.id.pick_title)
    private val count: TextView = overlay.findViewById(R.id.pick_count)
    private val scroll: ScrollView = overlay.findViewById(R.id.pick_scroll)
    private val grid: LinearLayout = overlay.findViewById(R.id.pick_grid)
    private val empty: TextView = overlay.findViewById(R.id.pick_empty)

    private var vw = 0f; private var vh = 0f; private var px = 1f
    private var albums: List<Album> = emptyList()
    private var builtKey = ""
    private val cells = ArrayList<Cell>()
    private var loadSeq = 0
    private var pendingFocus = false

    private class Cell(val view: View, val thumb: ImageView, val album: Album, val row: View)

    val isShowing get() = overlay.visibility == View.VISIBLE

    init {
        title.setFontVariationSettings("'wght' 600, 'opsz' 40")
        count.setFontVariationSettings("'wght' 500")
        empty.setFontVariationSettings("'wght' 400")
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> loadVisible() }
        scroll.isSmoothScrollingEnabled = true
    }

    /** Tailles en px des vw/vh du design (appele depuis MainActivity.layoutForScreen). */
    fun layout(vw: Float, vh: Float, cssPx: Float) {
        this.vw = vw; this.vh = vh; this.px = cssPx
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 2f * vw)
        count.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1f * vw); count.letterSpacing = 0.18f
        empty.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.2f * vw); empty.letterSpacing = 0.1f
        val header = title.parent as View
        header.setPadding((5 * vw).roundToInt(), (5 * vh).roundToInt(), (5 * vw).roundToInt(), (2.5f * vh).roundToInt())
        (count.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (0.8f * vh).roundToInt()
        scroll.setPadding((5 * vw).roundToInt(), (1.5f * vh).roundToInt(), (5 * vw).roundToInt(), (6 * vh).roundToInt())
        builtKey = ""                                  // tailles changees : on reconstruit
        if (albums.isNotEmpty()) build()
    }

    fun show() {
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f
        overlay.animate().alpha(1f).setDuration(250).setInterpolator(ease)
        if (albums.isEmpty()) { empty.text = activity.getString(R.string.pick_loading); empty.visibility = View.VISIBLE }
        pendingFocus = true
        if (albums.isNotEmpty()) build()                // grille reconstruite (liberee a la fermeture)
        refresh()
    }

    /** Ferme ET libere : les ~500 vues de la grille et toutes les vignettes partent ; seule la liste reste. */
    fun hide() {
        overlay.animate().cancel()
        overlay.visibility = View.GONE
        pendingFocus = false
        for (c in cells) { c.thumb.setImageDrawable(null); c.thumb.tag = null }
        grid.removeAllViews(); cells.clear()
        builtKey = ""
        cache.evictAll()
    }

    /** Recharge la collection (on garde l'ancienne liste pendant la requete). */
    private fun refresh() {
        val seq = ++loadSeq
        val url = server()
        io.execute {
            val list = Api.albums(url)
            main.post {
                if (seq != loadSeq || activity.isDestroyed) return@post
                if (list == null) {
                    if (albums.isEmpty()) { empty.text = activity.getString(R.string.pick_offline); empty.visibility = View.VISIBLE }
                    return@post
                }
                albums = list
                count.text = activity.resources.getQuantityString(R.plurals.pick_count, list.size, list.size)
                if (list.isEmpty()) { empty.text = activity.getString(R.string.pick_empty); empty.visibility = View.VISIBLE }
                else empty.visibility = View.GONE
                build()
            }
        }
    }

    private fun build() {
        if (vw == 0f) return
        val key = albums.joinToString(",") { it.id }
        if (key == builtKey) { loadVisible(); if (pendingFocus) focusFirst(); return }
        builtKey = key
        grid.removeAllViews(); cells.clear()

        val cols = COLS
        val cellW = (13 * vw).roundToInt()
        val gapX = max(0f, ((90 * vw) - cols * cellW) / (cols - 1)).roundToInt()
        val gapY = (3 * vh).roundToInt()
        var row: LinearLayout? = null
        for ((i, a) in albums.withIndex()) {
            if (i % cols == 0) {
                row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    clipChildren = false; clipToPadding = false
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { if (i > 0) topMargin = gapY }
                }
                grid.addView(row)
            }
            val cell = makeCell(a, cellW, row!!)
            row.addView(cell.view, LinearLayout.LayoutParams(cellW, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { if (i % cols != cols - 1) marginEnd = gapX })
            cells.add(cell)
        }
        grid.post { loadVisible(); if (pendingFocus) focusFirst() }
    }

    private fun makeCell(a: Album, size: Int, row: View): Cell {
        val radius = 8f * px
        val thumb = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.parseColor("#141416"))
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius)
            }
            clipToOutline = true
        }
        val stroke = GradientDrawable().apply {
            cornerRadius = radius
            setColor(Color.TRANSPARENT)
            setStroke(max(2, (2 * px).roundToInt()), Color.parseColor("#B98A5E"))
        }
        val t = TextView(activity).apply {
            text = a.title
            typeface = activity.resources.getFont(R.font.space_grotesk); setFontVariationSettings("'wght' 500")
            setTextColor(Color.parseColor("#F6F2EA"))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.9f * vw)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val ar = TextView(activity).apply {
            text = a.artist
            typeface = activity.resources.getFont(R.font.space_grotesk); setFontVariationSettings("'wght' 400")
            setTextColor(Color.argb(143, 246, 242, 234))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.8f * vw)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val v = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true; isClickable = true; isSoundEffectsEnabled = false
            clipChildren = false; clipToPadding = false
            addView(thumb, LinearLayout.LayoutParams(size, size))
            addView(t, LinearLayout.LayoutParams(size, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (1.2f * vh).roundToInt() })
            addView(ar, LinearLayout.LayoutParams(size, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (0.4f * vh).roundToInt() })
            setOnClickListener { onPick(a.id) }
            setOnFocusChangeListener { view, focused ->
                val s = if (focused) 1.06f else 1f
                view.animate().scaleX(s).scaleY(s).setDuration(150).setInterpolator(ease)
                thumb.foreground = if (focused) stroke else null
                if (focused) {
                    view.translationZ = 1f
                    // La ScrollView suit le focus ; on garde une marge pour l'echelle 1.06.
                    val r = android.graphics.Rect(0, -(2 * vh).roundToInt(), view.width, view.height + (2 * vh).roundToInt())
                    view.requestRectangleOnScreen(r, false)
                } else view.translationZ = 0f
            }
        }
        return Cell(v, thumb, a, row)
    }

    /** Charge les vignettes des rangees visibles (+/- une rangee). */
    private fun loadVisible() {
        if (cells.isEmpty()) return
        val top = scroll.scrollY - scroll.height
        val bottom = scroll.scrollY + 2 * scroll.height
        val base = server().trimEnd('/')
        for (c in cells) {
            val rt = c.row.top; val rb = c.row.bottom
            if (rb < top || rt > bottom) continue
            if (c.album.cover.isBlank()) continue
            val url = base + c.album.cover
            if (c.thumb.tag == url) { cache.refresh(c.thumb); continue }
            cache.load(url, c.thumb)
        }
    }

    /**
     * Bouclage vertical : HAUT sur la premiere rangee -> meme colonne de la derniere rangee
     * (ou sa derniere cellule si elle est plus courte) ; BAS sur la derniere rangee -> meme
     * colonne de la premiere. Retourne false si on n'est pas sur un bord (navigation normale).
     * Gere a la main : la ScrollView refuse un saut de focus au-dela d'un ecran (arrowScroll).
     */
    fun wrapVertical(down: Boolean): Boolean {
        if (cells.isEmpty() || !isShowing) return false
        val cur = cells.indexOfFirst { it.view.isFocused }
        if (cur < 0) return false
        val cols = COLS
        val n = cells.size
        val lastRowStart = ((n - 1) / cols) * cols
        val col = cur % cols
        val target: Int = when {
            down && cur >= lastRowStart -> col                                   // derniere rangee -> premiere
            !down && cur < cols -> minOf(lastRowStart + col, n - 1)             // premiere rangee -> derniere
            else -> return false
        }
        val v = cells[target].view
        // Defilement instantane vers le bon bout de la grille, puis focus (la ScrollView ajuste le reste).
        scroll.scrollTo(0, if (down) 0 else grid.height)
        v.requestFocus()
        loadVisible()
        return true
    }

    /**
     * Tuile « Au hasard » : un id au hasard dans la collection (chargee si besoin), en evitant
     * `exclude` (les dernieres ecoutes) tant que c'est possible. `cb(null)` si la collection est inaccessible.
     */
    fun randomId(exclude: Set<String>, cb: (String?) -> Unit) {
        fun choose(list: List<Album>): String? {
            if (list.isEmpty()) return null
            val pool = list.filter { it.id !in exclude }.ifEmpty { list }
            return pool[java.util.Random().nextInt(pool.size)].id
        }
        if (albums.isNotEmpty()) { cb(choose(albums)); return }
        val url = server()
        io.execute {
            val list = Api.albums(url)
            main.post {
                if (activity.isDestroyed) return@post
                if (list != null) albums = list
                cb(choose(albums))
            }
        }
    }

    private fun focusFirst() {
        val first = cells.firstOrNull()?.view ?: return
        pendingFocus = false
        scroll.scrollTo(0, 0)
        first.requestFocus()
    }

    private companion object { const val COLS = 6 }
}
