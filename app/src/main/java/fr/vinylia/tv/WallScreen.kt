package fr.vinylia.tv

import android.app.Activity
import android.graphics.Bitmap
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
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Ecran « Mur d'ecoute » : carrousel des 7 derniers albums distincts (facon tableau de bord
 * Xbox) : la selection au centre en grand avec lisere, halo et pastille « 7x », les voisines
 * plus petites et assombries avec la distance ; glissade de 650 ms. Le fond (mesh) prend la
 * couleur de la pochette selectionnee via `onTint`. Une ligne de stats discrete en haut a droite.
 * Source : l'historique local complet (HistoryStore).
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
    private val onTint: (Int?, Bitmap?) -> Unit,
    private val onPick: (String) -> Unit
) {
    private val items: FrameLayout = overlay.findViewById(R.id.wall_items)
    private val eyebrow: TextView = overlay.findViewById(R.id.wall_eyebrow)
    private val statsTv: TextView = overlay.findViewById(R.id.wall_stats)
    private val meta: View = overlay.findViewById(R.id.wall_meta)
    private val title: TextView = overlay.findViewById(R.id.wall_title)
    private val artist: TextView = overlay.findViewById(R.id.wall_artist)
    private val whenTv: TextView = overlay.findViewById(R.id.wall_when)
    private val dots: LinearLayout = overlay.findViewById(R.id.wall_dots)
    private val hint: TextView = overlay.findViewById(R.id.wall_hint)
    private val empty: TextView = overlay.findViewById(R.id.wall_empty)

    private val slide: Interpolator = PathInterpolator(0.2f, 0.7f, 0.2f, 1f)

    private var vw = 0f; private var vh = 0f; private var px = 1f
    private var list: List<Played> = emptyList()
    private var counts: Map<String, Int> = emptyMap()
    private val cards = ArrayList<Card>()
    private var sel = 0
    private var tintSeq = 0

    private class Card(val root: FrameLayout, val image: ImageView, val frame: View, val badge: TextView)

    val isShowing get() = overlay.visibility == View.VISIBLE

    init {
        title.setFontVariationSettings("'wght' 600, 'opsz' 72")
        artist.setFontVariationSettings("'wght' 400, 'opsz' 30")
        for (t in arrayOf(eyebrow, statsTv, whenTv, hint)) t.setFontVariationSettings("'wght' 500")
        empty.setFontVariationSettings("'wght' 400")
    }

    fun layout(vw: Float, vh: Float, cssPx: Float) {
        this.vw = vw; this.vh = vh; this.px = cssPx
        eyebrow.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.15f * vw); eyebrow.letterSpacing = 0.22f
        statsTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.95f * vw); statsTv.letterSpacing = 0.2f
        for (t in arrayOf(eyebrow, statsTv)) (t.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = (5.5f * vh).roundToInt(); marginStart = (5 * vw).roundToInt(); marginEnd = (5 * vw).roundToInt()
        }
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 3.4f * vw)
        artist.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.7f * vw)
        whenTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1f * vw); whenTv.letterSpacing = 0.2f
        hint.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.85f * vw); hint.letterSpacing = 0.18f
        empty.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.2f * vw); empty.letterSpacing = 0.1f
        (meta.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = (4.2f * vh).roundToInt(); width = (70 * vw).roundToInt() }
        (artist.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (0.8f * vh).roundToInt()
        (whenTv.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (1.8f * vh).roundToInt()
        (dots.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (2.4f * vh).roundToInt()
        (hint.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = (4 * vh).roundToInt(); marginEnd = (5 * vw).roundToInt() }
        if (list.isNotEmpty()) { rebuild(); place(false) }
    }

    fun show() {
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f
        overlay.animate().alpha(1f).setDuration(250).setInterpolator(ease)
        val all = local.list()
        counts = all.groupingBy { it.id }.eachCount()
        setList(local.recentAlbums(7))
        showStats()
    }

    /** Ferme ET libere les pochettes (reconstruit au prochain show()) ; le fond reprend sa palette. */
    fun hide() {
        if (overlay.visibility == View.GONE) return
        overlay.animate().cancel()
        overlay.visibility = View.GONE
        for (c in cards) { c.root.animate().cancel(); c.image.setImageDrawable(null); c.image.tag = null }
        items.removeAllViews(); cards.clear()
        list = emptyList()
        tintSeq++
        cache.evictAll()
        onTint(null, null)
    }

    /** Fleches gauche / droite. */
    fun move(dir: Int) {
        if (list.isEmpty()) return
        val n = (sel + dir).coerceIn(0, list.size - 1)
        if (n == sel) return
        sel = n
        place(true)
        showMeta(true)
        tintFromSelection()
    }

    fun pickCurrent() {
        val p = list.getOrNull(sel) ?: return
        onPick(p.id)
    }

    private fun setList(l: List<Played>) {
        list = l
        sel = 0
        rebuild()
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        meta.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        hint.visibility = meta.visibility
        eyebrow.text = activity.getString(R.string.wall_eyebrow, list.size)
        place(false)
        showMeta(false)
        tintFromSelection()
    }

    private fun showStats() {
        val s = local.stats()
        if (s.total == 0) { statsTv.text = ""; return }
        val plays = if (s.total == 1) activity.getString(R.string.wall_plays_one) else activity.getString(R.string.wall_plays_n, s.total)
        val albums = if (s.albums == 1) activity.getString(R.string.wall_stats_album) else activity.getString(R.string.wall_stats_albums, s.albums)
        statsTv.text = if (s.topArtist.isBlank()) "$plays  ·  $albums"
        else activity.getString(R.string.wall_stats, plays, albums, s.topArtist, s.week)
    }

    private fun rebuild() {
        items.removeAllViews(); cards.clear()
        dots.removeAllViews()
        if (vw == 0f) return
        val size = (46 * vh).roundToInt()               // taille de la carte selectionnee ; les autres par echelle
        val radius = 14f * px
        val base = server().trimEnd('/')
        for (p in list) {
            val root = FrameLayout(activity).apply { clipChildren = false; clipToPadding = false }
            val iv = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#141416"))
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius)
                }
                clipToOutline = true
                elevation = 3 * vh
            }
            root.addView(iv, FrameLayout.LayoutParams(size, size))
            // Lisere blanc fin de la selection
            val frame = View(activity).apply {
                background = GradientDrawable().apply { cornerRadius = radius; setColor(0); setStroke(max(2, (1.5f * px).roundToInt()), 0x40FFFFFF) }
                alpha = 0f; elevation = 3 * vh + 1
            }
            root.addView(frame, FrameLayout.LayoutParams(size, size))
            // Pastille « 7x » (ecoutes de cet album)
            val n = counts[p.id] ?: 1
            val badge = TextView(activity).apply {
                text = "${n}×"
                setTextColor(Color.parseColor("#1A1410"))
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.95f * vw)
                typeface = activity.resources.getFont(R.font.space_grotesk)
                setFontVariationSettings("'wght' 700")
                includeFontPadding = false; gravity = Gravity.CENTER; letterSpacing = 0.04f
                val h = (2.2f * vw).roundToInt()
                minWidth = h; minimumWidth = h
                setPadding((0.7f * vw).roundToInt(), 0, (0.7f * vw).roundToInt(), 0)
                background = GradientDrawable().apply { cornerRadius = 999f; setColor(Color.parseColor("#B98A5E")) }
                elevation = 3 * vh + 2
                alpha = 0f; scaleX = 0.6f; scaleY = 0.6f
            }
            root.addView(badge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (2.2f * vw).roundToInt(), Gravity.TOP or Gravity.END).apply {
                topMargin = (-0.6f * vw).roundToInt(); marginEnd = (-0.6f * vw).roundToInt()
            })
            // Centre du carrousel a 46 % de la hauteur (comme la maquette)
            items.addView(root, FrameLayout.LayoutParams(size, size, Gravity.CENTER).apply { bottomMargin = (8 * vh).roundToInt() })
            cards.add(Card(root, iv, frame, badge))
            if (p.cover.isNotBlank()) cache.load(base + p.cover, iv)
            dots.addView(View(activity).apply {
                background = GradientDrawable().apply { cornerRadius = 999f; setColor(0x40F6F2EA) }
            }, LinearLayout.LayoutParams((0.45f * vw).roundToInt(), (0.45f * vw).roundToInt()).apply { marginStart = (0.25f * vw).roundToInt(); marginEnd = (0.25f * vw).roundToInt() })
        }
    }

    /** Position / echelle / opacite de chaque carte selon sa distance a la selection (650 ms). */
    private fun place(animated: Boolean) {
        if (vw == 0f) return
        for ((i, c) in cards.withIndex()) {
            val d = i - sel
            val ad = abs(d)
            val x = (d * 36f + sign(d.toFloat()) * 12f) * vh
            val s = if (ad == 0) 1f else max(0.5f, 0.74f - (ad - 1) * 0.12f) * 34f / 46f
            val a = when { ad > 3 -> 0f; ad == 0 -> 1f; else -> 0.9f - ad * 0.18f }
            val z = (10 - ad) * px
            if (animated) {
                c.root.animate().translationX(x).scaleX(s).scaleY(s).alpha(a).translationZ(z).setDuration(650).setInterpolator(slide)
                c.frame.animate().alpha(if (ad == 0) 1f else 0f).setDuration(400).setInterpolator(ease)
                c.badge.animate().alpha(if (ad == 0) 1f else 0f).scaleX(if (ad == 0) 1f else 0.6f).scaleY(if (ad == 0) 1f else 0.6f)
                    .setStartDelay(if (ad == 0) 250 else 0).setDuration(400).setInterpolator(ease)
            } else {
                c.root.animate().cancel(); c.frame.animate().cancel(); c.badge.animate().cancel()
                c.root.translationX = x; c.root.scaleX = s; c.root.scaleY = s; c.root.alpha = a; c.root.translationZ = z
                c.frame.alpha = if (ad == 0) 1f else 0f
                val b = if (ad == 0) 1f else 0f; c.badge.alpha = b; c.badge.scaleX = if (ad == 0) 1f else 0.6f; c.badge.scaleY = c.badge.scaleX
            }
            // Les voisines sont assombries : on joue sur la teinte de l'image plutot qu'un filtre
            c.image.setColorFilter(if (ad == 0) 0 else Color.argb(((0.25f + ad * 0.1f).coerceAtMost(0.6f) * 255).roundToInt(), 0, 0, 0))
        }
        for ((i, v) in dots.children().withIndex()) {
            val on = i == sel
            (v.background as GradientDrawable).setColor(if (on) Color.parseColor("#B98A5E") else 0x40F6F2EA)
            v.layoutParams = (v.layoutParams as LinearLayout.LayoutParams).apply { width = ((if (on) 1.6f else 0.45f) * vw).roundToInt() }
        }
    }

    private fun LinearLayout.children(): List<View> = (0 until childCount).map { getChildAt(it) }

    private fun showMeta(animated: Boolean) {
        val p = list.getOrNull(sel) ?: return
        val n = counts[p.id] ?: 1
        val plays = if (n == 1) activity.getString(R.string.wall_plays_one) else activity.getString(R.string.wall_plays_n, n)
        val apply = {
            title.text = p.title
            artist.text = p.artist
            whenTv.text = playedLabel(p.ts) + "  ·  " + plays
        }
        val rows = arrayOf<View>(title, artist, whenTv)
        if (animated) {
            for (v in rows) v.animate().alpha(0f).translationY(0.6f * vh).setDuration(220).setInterpolator(ease)
            main.postDelayed({
                if (!isShowing || list.getOrNull(sel) !== p) return@postDelayed
                apply()
                for (v in rows) v.animate().alpha(if (v === artist) 0.78f else 1f).translationY(0f).setDuration(300).setInterpolator(ease)
            }, 230)
        } else {
            for (v in rows) { v.animate().cancel(); v.alpha = if (v === artist) 0.78f else 1f; v.translationY = 0f }
            apply()
        }
    }

    /** Couleur moyenne de la vignette selectionnee -> fond. Attend la vignette si elle charge encore. */
    private fun tintFromSelection() {
        val p = list.getOrNull(sel) ?: return
        val url = server().trimEnd('/') + p.cover
        val seq = ++tintSeq
        var tries = 0
        val attempt = object : Runnable {
            override fun run() {
                if (seq != tintSeq || !isShowing) return
                val bmp = cache.get(url)
                if (bmp == null) { if (tries++ < 20) main.postDelayed(this, 150); return }
                onTint(averageColor(bmp), bmp)
            }
        }
        attempt.run()
    }

    private fun averageColor(b: Bitmap): Int {
        var r = 0L; var g = 0L; var bl = 0L; var n = 0L
        val step = max(1, b.width / 40)
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val c = b.getPixel(x, y)
                r += Color.red(c); g += Color.green(c); bl += Color.blue(c); n++
                x += step
            }
            y += step
        }
        if (n == 0L) return Color.parseColor("#3A3550")
        val hsv = FloatArray(3)
        Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (bl / n).toInt(), hsv)
        hsv[1] = (hsv[1] * 1.35f).coerceIn(0.18f, 0.75f)      // un peu plus sature, jamais criard
        hsv[2] = hsv[2].coerceIn(0.35f, 0.7f)                   // ni noir ni blanc
        return Color.HSVToColor(hsv)
    }

    /** « Joué il y a 12 min / 3 h / 2 j » ou « Joué le 4 déc. ». */
    private fun playedLabel(ts: Long): String {
        if (ts <= 0L) return activity.getString(R.string.wall_played_unknown)
        val diff = System.currentTimeMillis() - ts
        val min = diff / 60_000
        return when {
            min < 1 -> activity.getString(R.string.wall_played_now)
            min < 60 -> activity.getString(R.string.wall_played_min, min)
            min < 24 * 60 -> activity.getString(R.string.wall_played_h, min / 60)
            min < 7 * 24 * 60 -> activity.getString(R.string.wall_played_d, min / (24 * 60))
            else -> {
                val c = Calendar.getInstance().apply { timeInMillis = ts }
                activity.getString(R.string.wall_played_date, c.get(Calendar.DAY_OF_MONTH), MOIS[c.get(Calendar.MONTH)])
            }
        }
    }

    private companion object {
        val MOIS = arrayOf("janv.", "févr.", "mars", "avr.", "mai", "juin", "juil.", "août", "sept.", "oct.", "nov.", "déc.")
    }
}
