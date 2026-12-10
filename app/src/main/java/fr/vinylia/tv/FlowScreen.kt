package fr.vinylia.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.Normalizer
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Ecran « Choisir » : Cover Flow de toute la collection (GET /api/albums), classee par artiste.
 * La pochette choisie est de face au centre, les autres inclinees a 60 degres de chaque cote, avec
 * un reflet flou au sol ; le fond (mesh) prend la couleur de la pochette centrale via `onTint`.
 * Gauche / droite : album suivant ; CH+/CH- (ou page) : artiste suivant ; haut : le de « Au hasard » ;
 * OK : ecouter. Sans touche pendant IDLE_MS, l'ecran passe en vitrine : les pochettes defilent
 * seules toutes les STEP_MS et une anecdote (GET /api/facts) s'affiche sous le titre.
 */
class FlowScreen(
    private val activity: Activity,
    private val overlay: View,
    private val io: Executor,
    private val main: Handler,
    private val cache: CoverCache,
    private val ease: Interpolator,
    private val server: () -> String,
    private val local: HistoryStore,
    private val onTint: (Int?, Bitmap?) -> Unit,
    private val onRandom: () -> Unit,
    private val onPick: (String) -> Unit
) {
    private val items: FrameLayout = overlay.findViewById(R.id.flow_items)
    private val eyebrow: TextView = overlay.findViewById(R.id.flow_eyebrow)
    private val topEnd: LinearLayout = overlay.findViewById(R.id.flow_top_end)
    private val recentTv: TextView = overlay.findViewById(R.id.flow_recent)
    private val dice: FrameLayout = overlay.findViewById(R.id.flow_dice)
    private val diceIcon: ImageView = overlay.findViewById(R.id.flow_dice_icon)
    private val letter: TextView = overlay.findViewById(R.id.flow_letter)
    private val meta: View = overlay.findViewById(R.id.flow_meta)
    private val title: TextView = overlay.findViewById(R.id.flow_title)
    private val artist: TextView = overlay.findViewById(R.id.flow_artist)
    private val yearTv: TextView = overlay.findViewById(R.id.flow_year)
    private val factBox: View = overlay.findViewById(R.id.flow_fact)
    private val factK: TextView = overlay.findViewById(R.id.flow_fact_k)
    private val factT: TextView = overlay.findViewById(R.id.flow_fact_t)
    private val scrub: FrameLayout = overlay.findViewById(R.id.flow_scrub)
    private val scrubLine: View = overlay.findViewById(R.id.flow_scrub_line)
    private val cursor: View = overlay.findViewById(R.id.flow_cursor)
    private val pos: TextView = overlay.findViewById(R.id.flow_pos)
    private val hint: TextView = overlay.findViewById(R.id.flow_hint)
    private val empty: TextView = overlay.findViewById(R.id.flow_empty)

    private val slide: Interpolator = PathInterpolator(0.2f, 0.7f, 0.2f, 1f)      // navigation : 420 ms
    private val glide: Interpolator = PathInterpolator(0.45f, 0f, 0.2f, 1f)      // vitrine : 1400 ms

    private var vw = 0f; private var vh = 0f; private var px = 1f
    private var size = 0
    private var albums: List<Album> = emptyList()
    private var recent: Set<String> = emptySet()
    private val cards = ArrayList<Card>()
    private var builtKey = ""
    private var sel = 0
    private var loadSeq = 0
    private var tintSeq = 0
    private var factSeq = 0
    private var attract = false
    private var diceFocused = false
    private lateinit var diceNormal: GradientDrawable
    private lateinit var diceFocus: GradientDrawable

    private class Card(val root: FrameLayout, val image: ImageView, val refl: ImageView, val frame: View, val soft: ImageView)

    val isShowing get() = overlay.visibility == View.VISIBLE
    val isAttract get() = attract

    private val idleTick = Runnable { if (isShowing && albums.isNotEmpty() && !attract) startAttract() }
    private val stepTick = object : Runnable {
        override fun run() { if (!attract || !isShowing) return; step(); main.postDelayed(this, STEP_MS) }
    }

    init {
        title.setFontVariationSettings("'wght' 600, 'opsz' 72")
        artist.setFontVariationSettings("'wght' 400, 'opsz' 30")
        letter.setFontVariationSettings("'wght' 600, 'opsz' 144")
        factT.setFontVariationSettings("'wght' 400, 'opsz' 30")
        for (t in arrayOf(eyebrow, recentTv, yearTv, hint, pos, factK)) t.setFontVariationSettings("'wght' 500")
        empty.setFontVariationSettings("'wght' 400")
    }

    fun layout(vw: Float, vh: Float, cssPx: Float) {
        this.vw = vw; this.vh = vh; this.px = cssPx
        size = (44 * vh).roundToInt()
        items.pivotX = 50 * vw; items.pivotY = 44 * vh
        // Voile sombre + grain (meme bruit que le fond) sur tout l'ecran Choisir
        overlay.background = LayerDrawable(arrayOf(ColorDrawable(0x59060608), BitmapDrawable(activity.resources, MeshBackgroundView.makeGrain()).apply { setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT); alpha = 30 }))
        eyebrow.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.15f * vw); eyebrow.letterSpacing = 0.22f
        (eyebrow.layoutParams as FrameLayout.LayoutParams).apply { topMargin = (5.5f * vh).roundToInt(); marginStart = (5 * vw).roundToInt() }
        recentTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.95f * vw); recentTv.letterSpacing = 0.2f
        (recentTv.layoutParams as LinearLayout.LayoutParams).marginEnd = (2.2f * vw).roundToInt()
        (topEnd.layoutParams as FrameLayout.LayoutParams).apply { topMargin = (3.4f * vh).roundToInt(); marginEnd = (5 * vw).roundToInt() }
        // Le de « Au hasard » : 5.6vh de cote, coins 12px, meme habillage que les tuiles de l'accueil
        val d = (5.6f * vh).roundToInt()
        dice.layoutParams = (dice.layoutParams as LinearLayout.LayoutParams).apply { width = d; height = d }
        diceIcon.layoutParams = (diceIcon.layoutParams as FrameLayout.LayoutParams).apply { width = (3.2f * vh).roundToInt(); height = (3.2f * vh).roundToInt() }
        val line = max(1, px.roundToInt())
        diceNormal = GradientDrawable().apply { cornerRadius = 12 * px; setColor(0x0DFFFFFF); setStroke(line, 0x29F6F2EA) }
        diceFocus = GradientDrawable().apply { cornerRadius = 12 * px; setColor(0x1FFFFFFF); setStroke(max(2, 2 * line), Color.parseColor("#B98A5E")) }
        refreshDice(false)
        letter.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16f * vw)
        (letter.layoutParams as FrameLayout.LayoutParams).apply { marginEnd = (5 * vw).roundToInt(); bottomMargin = (10 * vh).roundToInt() }
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 3.2f * vw)
        artist.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.65f * vw)
        yearTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1f * vw); yearTv.letterSpacing = 0.2f
        (meta.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = (10.5f * vh).roundToInt(); width = (70 * vw).roundToInt() }
        (artist.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (0.7f * vh).roundToInt()
        (yearTv.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (1.6f * vh).roundToInt()
        factK.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.9f * vw); factK.letterSpacing = 0.22f
        factT.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.45f * vw)
        factT.maxLines = 3; factT.ellipsize = android.text.TextUtils.TruncateAt.END
        (factT.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (1.2f * vh).roundToInt()
        (factBox.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = (3.6f * vh).roundToInt(); width = (52 * vw).roundToInt() }
        (scrub.layoutParams as FrameLayout.LayoutParams).apply { width = (60 * vw).roundToInt(); height = (8 * px).roundToInt(); bottomMargin = (4.4f * vh).roundToInt() }
        scrubLine.layoutParams = (scrubLine.layoutParams as FrameLayout.LayoutParams).apply { height = max(1, (2 * px).roundToInt()) }
        cursor.layoutParams = (cursor.layoutParams as FrameLayout.LayoutParams).apply { width = (1.4f * vw).roundToInt(); height = (8 * px).roundToInt() }
        cursor.background = GradientDrawable().apply { cornerRadius = 4 * px; setColor(Color.parseColor("#B98A5E")) }
        pos.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.85f * vw); pos.letterSpacing = 0.14f
        (pos.layoutParams as FrameLayout.LayoutParams).apply { marginStart = (20 * vw).roundToInt(); bottomMargin = (4.4f * vh + 1.9f * vw).roundToInt() }
        hint.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.85f * vw); hint.letterSpacing = 0.18f
        // Aide sous le titre « Choisir », pour ne plus chevaucher la barre de position
        (hint.layoutParams as FrameLayout.LayoutParams).apply { gravity = Gravity.TOP or Gravity.START; topMargin = (9.4f * vh).roundToInt(); marginStart = (5 * vw).roundToInt(); bottomMargin = 0; marginEnd = 0 }
        empty.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.2f * vw); empty.letterSpacing = 0.1f
        for (v in arrayOf<View>(eyebrow, recentTv, topEnd, dice, letter, meta, factBox, scrub, pos, hint)) v.layoutParams = v.layoutParams
        builtKey = ""
        if (albums.isNotEmpty() && isShowing) build()
    }

    fun show() {
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f
        overlay.animate().alpha(1f).setDuration(250).setInterpolator(ease)
        diceFocused = false; refreshDice(false)
        recent = local.recentAlbums(5).map { it.id }.toSet()
        if (albums.isEmpty()) { empty.text = activity.getString(R.string.pick_loading); empty.visibility = View.VISIBLE }
        else build()
        refresh()
        armIdle()
    }

    /** Ferme ET libere : toutes les cartes et vignettes partent ; seule la liste reste. Le fond reprend sa palette. */
    fun hide() {
        if (overlay.visibility == View.GONE) return
        main.removeCallbacks(idleTick); main.removeCallbacks(stepTick); main.removeCallbacks(tintRun)
        attract = false
        overlay.animate().cancel()
        overlay.visibility = View.GONE
        items.animate().cancel(); meta.animate().cancel(); factBox.animate().cancel()
        items.scaleX = 1f; items.scaleY = 1f; items.translationY = 0f; meta.translationY = 0f; factBox.alpha = 0f
        for (v in arrayOf(letter, scrub, pos, hint, topEnd)) { v.animate().cancel(); v.alpha = 1f }
        for (c in cards) { c.root.animate().cancel(); c.image.setImageDrawable(null); c.image.tag = null; c.refl.setImageDrawable(null); c.soft.setImageDrawable(null) }
        items.removeAllViews(); cards.clear()
        builtKey = ""
        tintSeq++; factSeq++; loadSeq++
        cache.evictAll()
        onTint(null, null)
    }

    // ---------- Telecommande ----------

    /** Toute touche : re-arme la vitrine. Renvoie true si la touche n'a servi qu'a reveiller l'ecran. */
    fun touch(): Boolean {
        armIdle()
        if (!attract) return false
        stopAttract()
        return true
    }

    /** Gauche / droite : album precedent / suivant. */
    fun move(dir: Int) {
        if (albums.isEmpty()) return
        val n = (sel + dir).coerceIn(0, albums.size - 1)
        if (n == sel) return
        select(n, true, false)
    }

    /** CH+ / CH- : premier album de l'artiste suivant / precedent. */
    fun jumpArtist(dir: Int) {
        if (albums.isEmpty()) return
        val cur = norm(albums[sel].artist)
        var i = sel
        while (i + dir in albums.indices && norm(albums[i + dir].artist) == cur) i += dir
        if (i + dir in albums.indices) i += dir
        if (dir < 0) { val a2 = norm(albums[i].artist); while (i - 1 >= 0 && norm(albums[i - 1].artist) == a2) i-- }
        if (i != sel) select(i, true, false)
    }

    /** Haut : le de « Au hasard » prend le focus ; bas : retour au ruban. */
    fun vertical(up: Boolean) {
        if (albums.isEmpty()) return
        if (diceFocused == up) return
        diceFocused = up
        refreshDice(true)
    }

    /** OK : lance le de s'il a le focus, sinon ecoute l'album au centre. */
    fun ok() {
        if (diceFocused) { onRandom(); return }
        val a = albums.getOrNull(sel) ?: return
        onPick(a.id)
    }

    /**
     * Tuile / de « Au hasard » : un id au hasard dans la collection (chargee si besoin), en evitant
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
                if (list != null) albums = sorted(list)
                cb(choose(albums))
            }
        }
    }

    // ---------- Donnees ----------

    private fun refresh() {
        val seq = ++loadSeq
        val url = server()
        io.execute {
            val list = Api.albums(url)
            main.post {
                if (seq != loadSeq || activity.isDestroyed || !isShowing) return@post
                if (list == null) {
                    if (albums.isEmpty()) { empty.text = activity.getString(R.string.pick_offline); empty.visibility = View.VISIBLE }
                    return@post
                }
                albums = sorted(list)
                if (albums.isEmpty()) { empty.text = activity.getString(R.string.pick_empty); empty.visibility = View.VISIBLE }
                else empty.visibility = View.GONE
                build()
            }
        }
    }

    /** Classement : artiste (sans article ni accents), puis annee, puis titre. */
    private fun sorted(list: List<Album>): List<Album> =
        list.sortedWith(compareBy<Album>({ norm(it.artist) }, { it.year.toIntOrNull() ?: 9999 }, { it.title.lowercase() }))

    private fun norm(s: String): String {
        val t = Normalizer.normalize(s.trim(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").uppercase()
        return t.replace(Regex("^(THE|LES|LE|LA) "), "")
    }

    // ---------- Construction ----------

    private fun build() {
        if (vw == 0f || !isShowing) return
        val n = albums.size
        eyebrow.text = activity.getString(R.string.flow_eyebrow, activity.resources.getQuantityString(R.plurals.pick_count, n, n))
        val key = albums.joinToString(",") { it.id }
        if (key == builtKey) { place(false); loadAround(); return }
        builtKey = key
        for (c in cards) { c.root.animate().cancel(); c.image.setImageDrawable(null); c.image.tag = null; c.refl.setImageDrawable(null); c.soft.setImageDrawable(null) }
        items.removeAllViews(); cards.clear()
        sel = sel.coerceIn(0, max(0, n - 1))
        val radius = 6f * px
        val rootH = (size * 1.5f).roundToInt()
        for (a in albums) {
            val root = FrameLayout(activity).apply {
                clipChildren = false; clipToPadding = false
                pivotX = size / 2f; pivotY = size / 2f
                cameraDistance = 6f * size
            }
            val refl = ImageView(activity).apply { scaleType = ImageView.ScaleType.FIT_XY }
            root.addView(refl, FrameLayout.LayoutParams(size, size / 2).apply { topMargin = size - (1.4f * vh).roundToInt() })
            val iv = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#141416"))
            }
            root.addView(iv, FrameLayout.LayoutParams(size, size))
            // Copie adoucie par-dessus : son opacite monte avec la distance (profondeur de champ gratuite)
            val soft = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
            root.addView(soft, FrameLayout.LayoutParams(size, size))
            val frame = View(activity).apply {
                background = GradientDrawable().apply { cornerRadius = radius; setColor(0); setStroke(max(2, (1.5f * px).roundToInt()), 0x47FFFFFF) }
                alpha = 0f
            }
            root.addView(frame, FrameLayout.LayoutParams(size, size))
            if (a.id in recent) {
                val dot = View(activity).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#B98A5E")) }; alpha = 0.9f }
                val ds = (0.5f * vw).roundToInt()
                root.addView(dot, FrameLayout.LayoutParams(ds, ds, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = size + (2.3f * vh).roundToInt() - ds / 2 })
            }
            // Centre de la pochette a 44 % de la hauteur
            items.addView(root, FrameLayout.LayoutParams(size, rootH, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (22 * vh).roundToInt() })
            cards.add(Card(root, iv, refl, frame, soft))
        }
        meta.visibility = if (n == 0) View.GONE else View.VISIBLE
        hint.visibility = meta.visibility; scrub.visibility = meta.visibility; pos.visibility = meta.visibility; letter.visibility = meta.visibility
        place(false)
        showMeta(false)
        loadAround()
        tintFromSelection()
    }

    private fun select(n: Int, animated: Boolean, vitrine: Boolean) {
        sel = n
        place(animated, vitrine)
        showMeta(animated)
        loadAround()
        tintFromSelection()
    }

    /** Position / rotation / echelle de chaque carte selon sa distance a la selection. */
    private fun place(animated: Boolean, vitrine: Boolean = attract) {
        if (vw == 0f) return
        val dur = if (vitrine) 1400L else 420L
        val interp = if (vitrine) glide else slide
        for ((i, c) in cards.withIndex()) {
            val k = i - sel
            val a = abs(k)
            val s = sign(k.toFloat())
            val x = if (a == 0) 0f else s * (30f + (a - 1) * 8.2f) * vh
            // Bord exterieur vers le spectateur, comme la page web (rotationY > 0 = bord droit qui s'eloigne)
            val rot = if (a == 0) 0f else -s * 60f
            val sc = if (a == 0) 1.3f else max(0.68f, 0.84f - (a - 1) * 0.03f)
            val blur = ((a - 1.5f) / 3f).coerceIn(0f, 1f)   // nette jusqu'a 1, floue a partir de 5
            val alpha = if (a > VIS) 0f else 1f
            c.root.translationZ = (VIS + 3 - a).coerceAtLeast(0) * px
            if (a > VIS + 2) {
                // Hors champ : on garde la position (pas de surgissement au bord) mais on ne dessine pas.
                c.root.animate().cancel()
                c.root.translationX = x; c.root.rotationY = rot; c.root.scaleX = sc; c.root.scaleY = sc; c.root.alpha = 0f
                c.root.visibility = View.INVISIBLE
                c.root.setLayerType(View.LAYER_TYPE_NONE, null)
                c.frame.alpha = 0f
                continue
            }
            c.root.visibility = View.VISIBLE
            // Calque materiel : la carte (pochette + reflet) devient une texture, rotation et glissade sont gratuites
            if (c.root.layerType != View.LAYER_TYPE_HARDWARE) c.root.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            if (animated) {
                c.root.animate().translationX(x).rotationY(rot).scaleX(sc).scaleY(sc).alpha(alpha).setDuration(dur).setInterpolator(interp)
                c.soft.alpha = blur   // pose d'un coup : animer un enfant forcerait le re-rendu du calque materiel a chaque image
                c.frame.animate().alpha(if (a == 0) 1f else 0f).setDuration(dur).setInterpolator(ease)
            } else {
                c.root.animate().cancel(); c.frame.animate().cancel(); c.soft.alpha = blur
                c.root.translationX = x; c.root.rotationY = rot; c.root.scaleX = sc; c.root.scaleY = sc; c.root.alpha = alpha
                c.frame.alpha = if (a == 0) 1f else 0f
            }
            // Les voisines s'assombrissent avec la distance (brightness .82 - a*.06, plancher .45)
            val dark = 1f - max(0.45f, 0.82f - a * 0.06f)
            val filter = if (a == 0) 0 else Color.argb((dark * 255).roundToInt(), 0, 0, 0)
            c.image.setColorFilter(filter); c.soft.setColorFilter(filter)
        }
        updateScrub()
        val a = albums.getOrNull(sel)
        letter.text = a?.let { norm(it.artist).firstOrNull()?.toString() } ?: "#"
    }

    /** Vignettes des cartes proches (+/- LOAD) ; celles qui s'eloignent sont liberees. */
    private fun loadAround() {
        val base = server().trimEnd('/')
        for ((i, c) in cards.withIndex()) {
            val a = abs(i - sel)
            val al = albums[i]
            if (a <= LOAD) {
                if (al.cover.isBlank()) continue
                val url = base + al.cover
                if (c.image.tag == url && c.image.drawable != null) continue
                cache.load(url, c.image) { bmp -> c.refl.setImageBitmap(Images.reflection(bmp, 0.5f, 64, 0.26f, 0.96f)); c.soft.setImageBitmap(Images.soften(bmp)) }
            } else if (a > LOAD + 4 && c.image.tag != null) {
                c.image.setImageDrawable(null); c.image.tag = null; c.refl.setImageDrawable(null); c.soft.setImageDrawable(null)
            }
        }
    }

    private fun showMeta(animated: Boolean) {
        val a = albums.getOrNull(sel) ?: return
        val apply = {
            title.text = a.title
            artist.text = a.artist
            yearTv.text = a.year
            yearTv.visibility = if (a.year.isBlank()) View.INVISIBLE else View.VISIBLE
        }
        val rows = arrayOf<View>(title, artist, yearTv)
        if (animated) {
            for (v in rows) v.animate().alpha(0f).translationY(0.5f * vh).setDuration(200).setInterpolator(ease)
            main.postDelayed({
                if (!isShowing || albums.getOrNull(sel) !== a) return@postDelayed
                apply()
                for (v in rows) v.animate().alpha(if (v === artist) 0.78f else 1f).translationY(0f).setDuration(260).setInterpolator(ease)
            }, 190)
        } else {
            for (v in rows) { v.animate().cancel(); v.alpha = if (v === artist) 0.78f else 1f; v.translationY = 0f }
            apply()
        }
    }

    private fun updateScrub() {
        val n = albums.size
        if (n == 0) return
        val p = if (n == 1) 0f else sel.toFloat() / (n - 1)
        val w = if (scrub.width > 0) scrub.width.toFloat() else 60 * vw
        val cx = p * w
        cursor.animate().translationX(cx - (0.7f * vw)).setDuration(300).setInterpolator(slide)
        pos.text = activity.getString(R.string.flow_pos, sel + 1, n)
        val tw = pos.paint.measureText(pos.text.toString()) + pos.letterSpacing * pos.textSize * pos.text.length
        pos.animate().translationX(cx - tw / 2f).setDuration(300).setInterpolator(slide)
    }

    private fun refreshDice(animated: Boolean) {
        if (!::diceNormal.isInitialized) return
        dice.background = if (diceFocused) diceFocus else diceNormal
        val s = if (diceFocused) 1.08f else 1f
        if (animated) dice.animate().scaleX(s).scaleY(s).setDuration(150).setInterpolator(ease)
        else { dice.animate().cancel(); dice.scaleX = s; dice.scaleY = s }
    }

    // ---------- Vitrine ----------

    private fun armIdle() {
        main.removeCallbacks(idleTick)
        if (isShowing) main.postDelayed(idleTick, IDLE_MS)
    }

    private fun startAttract() {
        attract = true
        diceFocused = false; refreshDice(true)
        items.animate().scaleX(0.88f).scaleY(0.88f).translationY(-8 * vh).setDuration(900).setInterpolator(slide)
        meta.animate().translationY(-10 * vh).setDuration(900).setInterpolator(slide)
        for (v in arrayOf(letter, scrub, pos, hint, topEnd)) v.animate().alpha(0f).setDuration(600).setInterpolator(ease)
        showFact()
        main.removeCallbacks(stepTick); main.postDelayed(stepTick, STEP_MS)
    }

    private fun stopAttract() {
        attract = false
        main.removeCallbacks(stepTick)
        factSeq++
        items.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(700).setInterpolator(slide)
        meta.animate().translationY(0f).setDuration(700).setInterpolator(slide)
        factBox.animate().alpha(0f).setStartDelay(0).setDuration(300).setInterpolator(ease)
        for (v in arrayOf(letter, scrub, pos, hint, topEnd)) v.animate().alpha(1f).setDuration(500).setInterpolator(ease)
        // La glissade en cours (1400 ms) reprend le rythme normal
        place(true, false)
    }

    private fun step() {
        if (albums.isEmpty()) return
        select((sel + 1) % albums.size, true, true)
        showFact()
    }

    /** Une anecdote au hasard sur l'album au centre (GET /api/facts?id=) ; rien si l'album n'en a pas. */
    private fun showFact() {
        val a = albums.getOrNull(sel) ?: return
        val seq = ++factSeq
        factBox.animate().alpha(0f).setStartDelay(0).setDuration(300).setInterpolator(ease)
        if (a.nfacts == 0) return
        val url = server()
        io.execute {
            val facts = Api.facts(url, a.id)
            main.post {
                if (seq != factSeq || !attract || !isShowing || facts.isNullOrEmpty()) return@post
                factT.text = facts[java.util.Random().nextInt(facts.size)]
                factBox.animate().alpha(1f).setStartDelay(350).setDuration(600).setInterpolator(ease)
            }
        }
    }

    // ---------- Fond ----------

    /** Couleur moyenne de la vignette selectionnee -> fond. Attend la vignette si elle charge encore. */
    private val tintRun = Runnable { tintNow() }
    private fun tintFromSelection() { main.removeCallbacks(tintRun); main.postDelayed(tintRun, TINT_MS) }

    private fun tintNow() {
        val a = albums.getOrNull(sel) ?: return
        val url = server().trimEnd('/') + a.cover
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

    private companion object {
        const val VIS = 7          // cartes dessinees de chaque cote
        const val LOAD = 8         // vignettes chargees de chaque cote
        const val TINT_MS = 350L   // le fond ne suit la pochette qu'une fois le defilement pose
        const val IDLE_MS = 20_000L
        const val STEP_MS = 6_500L
    }
}
