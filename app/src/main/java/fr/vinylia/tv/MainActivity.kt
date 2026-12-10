package fr.vinylia.tv

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.StateListDrawable
import android.graphics.drawable.shapes.OvalShape
import android.graphics.drawable.shapes.RectShape
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Ecran Vinylia pour Android TV : port natif de public/index.html + style.css + app.js.
 * Ecoute le serveur en SSE, affiche l'album reconnu ; les lumieres restent cote serveur.
 * Toutes les tailles sont des vw/vh du CSS converties en px a partir de la taille reelle
 * de l'ecran (layoutForScreen).
 */
class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var root: FrameLayout
    private lateinit var mesh: MeshBackgroundView
    // Ecran d'attente
    private lateinit var idle: View
    private lateinit var idleRing: View
    private lateinit var wordmark: IdleWordmarkView
    private lateinit var rule: View
    private lateinit var tagline: TextView
    // Now playing
    private lateinit var now: View
    private lateinit var stage: View
    private lateinit var reflection: ImageView
    private lateinit var disc: DiscView
    private lateinit var glow: View
    private lateinit var sleeve: View
    private lateinit var sleeveShadow: View
    private var sleeveShadowBmp: Bitmap? = null
    private lateinit var cover: ImageView
    private lateinit var sheen: View
    private lateinit var info: LinearLayout
    private lateinit var eyebrow: View
    private lateinit var year: TextView
    private lateinit var dot: View
    private lateinit var genre: TextView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var edition: ChipRow
    private lateinit var pills: ChipRow
    private lateinit var playing: View
    private lateinit var wave: WaveView
    private lateinit var playingLabel: TextView
    private lateinit var factsBox: View
    private lateinit var factsK: TextView
    private lateinit var factsT: TextView
    private lateinit var status: TextView
    // Tuiles de l'ecran d'attente + ecrans « Choisir » / « Mur d'ecoute »
    private lateinit var idleTiles: View
    private lateinit var tilePick: View
    private lateinit var tileRandom: View
    private lateinit var updatePill: TextView
    private lateinit var updater: UpdateChecker
    private var randomBusy = false
    // Anti burn-in du now-playing : derive lente + attenuation apres 45 min sans changement
    private var nowDrift: SlowDrift? = null
    // Derive anti burn-in desactivee : la translation sous-pixel fait vibrer les textes a l oeil nu,
    // et la dalle est un LCD (pas de burn-in). Restent la respiration et l attenuation apres 45 min.
    private val DRIFT = false
    private var nowBreath: Breath? = null
    private var idleBreath: Breath? = null
    private val startNowBreath = Runnable { if (screen == Screen.NOW && now.visibility == View.VISIBLE) { if (nowBreath == null) nowBreath = Breath(listOf(stage to 0.015f), glow); nowBreath?.let { if (!it.running) it.start() } } }
    private val dimNow = Runnable {
        if (screen == Screen.NOW && now.visibility == View.VISIBLE) now.animate().alpha(0.78f).setDuration(2000).setInterpolator(easeCss)
    }
    private lateinit var pick: FlowScreen
    private lateinit var cache: CoverCache
    private lateinit var history: HistoryStore

    /** Ecran courant : l'attente, le now-playing, ou l'un des deux ecrans superposes. */
    private enum class Screen { IDLE, NOW, PICK }
    private var screen = Screen.IDLE
    private val overlayOpen get() = screen == Screen.PICK
    // Appui long sur OK (reglages), gere dans dispatchKeyEvent pour marcher meme quand une vue a le focus
    private var okLongFired = false
    private var wakeKey = -1               // touche qui n'a servi qu'a reveiller la vitrine : on avale aussi son relachement
    private val okLongPress = Runnable { okLongFired = true; currentFocus?.isPressed = false; showSettings() }

    // Tailles ecran (px) calculees au premier layout
    private var scrW = 0f
    private var scrH = 0f
    private var art = 0
    private var infoWidth = 0
    private val vw get() = scrW / 100f
    private val vh get() = scrH / 100f
    /** 1 "px CSS" du design 1080p, a l'echelle de l'ecran reel. */
    private val cssPx get() = scrW / 1920f

    private val easeCss: Interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
    private val easeEnter: Interpolator = PathInterpolator(0.2f, 0.7f, 0.2f, 1f)

    private var sse: SseClient? = null
    private var curId: String? = null
    private var currentCover: String? = null
    private var coverSeq = 0
    private var currentDisc: String? = null
    private var currentDiscBmp: Bitmap? = null
    private var discSeq = 0
    private var notfoundTimer: Runnable? = null
    private var facts: List<String> = emptyList()
    private var factIndex = 0
    private val factCycler = object : Runnable {
        override fun run() { showNextFact(); main.postDelayed(this, 9_000) }
    }
    private var idleDrift: SlowDrift? = null
    private val glowDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        gradientType = GradientDrawable.RADIAL_GRADIENT
    }
    private val ruleDrawable = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(Color.TRANSPARENT, Color.parseColor("#B98A5E"), Color.TRANSPARENT))
    private var paletteA3 = Color.parseColor("#B98A5E")

    private val serverUrl: String
        get() = prefs.getString("server", getString(R.string.settings_hint))!!

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("vinylia", MODE_PRIVATE)
        // Adresse passee par ADB : adb shell am start -n fr.vinylia.tv/.MainActivity --es server http://IP:3000
        intent?.getStringExtra("server")?.let { prefs.edit().putString("server", it).apply() }

        setContentView(R.layout.activity_main)
        root = findViewById(R.id.root); mesh = findViewById(R.id.mesh)
        idle = findViewById(R.id.idle); idleRing = findViewById(R.id.idle_ring)
        wordmark = findViewById(R.id.wordmark); rule = findViewById(R.id.rule); tagline = findViewById(R.id.tagline)
        now = findViewById(R.id.now); stage = findViewById(R.id.stage); reflection = findViewById(R.id.reflection)
        disc = findViewById(R.id.disc); glow = findViewById(R.id.glow); sleeve = findViewById(R.id.sleeve)
        sleeveShadow = findViewById(R.id.sleeve_shadow)
        cover = findViewById(R.id.cover); sheen = findViewById(R.id.sheen)
        info = findViewById(R.id.info); eyebrow = findViewById(R.id.eyebrow)
        year = findViewById(R.id.year); dot = findViewById(R.id.dot); genre = findViewById(R.id.genre)
        title = findViewById(R.id.title); artist = findViewById(R.id.artist)
        edition = findViewById(R.id.edition); pills = findViewById(R.id.pills)
        playing = findViewById(R.id.playing); wave = findViewById(R.id.wave); playingLabel = findViewById(R.id.playing_label)
        factsBox = findViewById(R.id.facts); factsK = findViewById(R.id.facts_k); factsT = findViewById(R.id.facts_t)
        status = findViewById(R.id.status)
        idleTiles = findViewById(R.id.idle_tiles); tilePick = findViewById(R.id.tile_pick)

        cache = CoverCache(io, main)
        history = HistoryStore(prefs)
        pick = FlowScreen(this, findViewById(R.id.flow), io, main, cache, easeCss, { serverUrl }, history, { col, bmp -> wallTint(col, bmp) }, { pickRandom() }) { id -> pickAlbum(id) }
        setupTile(tilePick) { openPick() }
        tileRandom = findViewById(R.id.tile_random); updatePill = findViewById(R.id.update_pill)
        setupTile(tileRandom) { pickRandom() }
        updater = UpdateChecker(this, io, main, prefs)
        updatePill.setFontVariationSettings("'wght' 500")
        updatePill.nextFocusUpId = R.id.tile_pick
        setupTile(updatePill) { onUpdateClick() }

        // Graisses des polices variables (Space Grotesk 400/500/600/700, Fraunces 600 / italique 400)
        tagline.setFontVariationSettings("'wght' 400")
        year.setFontVariationSettings("'wght' 500"); genre.setFontVariationSettings("'wght' 500")
        title.setFontVariationSettings("'wght' 600, 'opsz' 72")
        artist.setFontVariationSettings("'wght' 400, 'opsz' 30")
        playingLabel.setFontVariationSettings("'wght' 500")
        factsK.setFontVariationSettings("'wght' 700")
        factsT.setFontVariationSettings("'wght' 400, 'opsz' 23")
        status.setFontVariationSettings("'wght' 400")

        glow.background = glowDrawable
        rule.background = ruleDrawable
        dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(paletteA3) }

        // Palette par defaut du CSS (:root) tant qu'aucun album n'est affiche
        applyPalette(Color.parseColor("#2A2730"), Color.parseColor("#3A3550"),
            Color.parseColor("#6D5B7E"), Color.parseColor("#B98A5E"))

        muteSystemSounds(root)                      // pas de bip systeme de la TV au changement de focus
        root.post { firstLayout() }
    }

    private var layoutTries = 0
    /** Premier passage : tant que la racine n'est pas mesuree, on reessaie au prochain tour. */
    private fun firstLayout() {
        if (root.width <= 0 || root.height <= 0) {
            if (layoutTries++ < 120 && !isDestroyed) root.post { firstLayout() }
            return
        }
        layoutForScreen(); startIdleAnimations(); wordmark.start()
        tilePick.requestFocus()
        checkUpdates()
    }

    // ---------- Mise en page : vw/vh du CSS -> px ----------

    private fun layoutForScreen() {
        val w = root.width.toFloat(); val h = root.height.toFloat()
        if (w <= 0f || h <= 0f) return
        scrW = w; scrH = h
        art = (h * 0.60f).roundToInt()                 // --art: 60vh
        val px = cssPx
        val round = 10f * px                           // border-radius: 10px

        // --- Ecran d'attente ---
        val ringSize = (66 * vh).roundToInt()
        idleRing.layoutParams = (idleRing.layoutParams as FrameLayout.LayoutParams).apply { width = ringSize; height = ringSize }
        idleRing.background = ShapeDrawable(OvalShape()).apply {
            val ring = Color.argb(11, 255, 255, 255)   // rgba(255,255,255,.045)
            shaderFactory = object : ShapeDrawable.ShaderFactory() {
                override fun resize(sw: Int, sh: Int): Shader = RadialGradient(sw / 2f, sh / 2f, 8f * px,
                    intArrayOf(ring, ring, Color.TRANSPARENT, Color.TRANSPARENT),
                    floatArrayOf(0f, 0.125f, 0.125f, 1f), Shader.TileMode.REPEAT)
            }
        }
        wordmark.layoutParams = (wordmark.layoutParams as LinearLayout.LayoutParams).apply {
            width = (68 * vw).roundToInt(); height = (24 * vh).roundToInt()
        }
        rule.layoutParams = (rule.layoutParams as LinearLayout.LayoutParams).apply {
            width = (12 * vw).roundToInt(); height = max(1, px.roundToInt()); topMargin = (3.6f * vh).roundToInt()
        }
        tagline.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.35f * vw); tagline.letterSpacing = 0.14f
        (tagline.layoutParams as LinearLayout.LayoutParams).topMargin = (3 * vh).roundToInt()
        // Tuiles « Choisir » / « Au hasard »
        // Accueil minimaliste : pas de trait ni de phrase, tuiles icone seule (12vw x 11vh)
        rule.visibility = View.GONE; tagline.visibility = View.GONE
        (idleTiles.layoutParams as LinearLayout.LayoutParams).topMargin = (7 * vh).roundToInt()
        for ((i, t) in arrayOf(tilePick, tileRandom).withIndex()) {
            t.layoutParams = (t.layoutParams as LinearLayout.LayoutParams).apply {
                width = (12 * vw).roundToInt(); height = (11 * vh).roundToInt()
                marginStart = if (i == 0) 0 else (2 * vw).roundToInt()
            }
            t.background = tileBackground(16f * px)
            val icon = (t as ViewGroup).getChildAt(0)
            icon.layoutParams = (icon.layoutParams as LinearLayout.LayoutParams).apply {
                width = (4.6f * vh).roundToInt(); height = (4.6f * vh).roundToInt(); bottomMargin = 0
            }
            t.getChildAt(1).visibility = View.GONE
        }
        // Pastille de mise a jour : 1vw, trait accent, sous les tuiles
        updatePill.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1f * vw); updatePill.letterSpacing = 0.1f
        updatePill.setPadding((1.6f * vw).roundToInt(), (1.1f * vh).roundToInt(), (1.6f * vw).roundToInt(), (1.1f * vh).roundToInt())
        (updatePill.layoutParams as LinearLayout.LayoutParams).topMargin = (3 * vh).roundToInt()
        updatePill.background = StateListDrawable().apply {
            val line = max(1, px.roundToInt())
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = 999f; setColor(0x1FFFFFFF); setStroke(max(2, 2 * line), Color.parseColor("#B98A5E")) })
            addState(intArrayOf(), GradientDrawable().apply { cornerRadius = 999f; setColor(0x0DFFFFFF); setStroke(line, Color.parseColor("#B98A5E")) })
        }
        pick.layout(vw, vh, px)

        // --- Scene ---
        stage.layoutParams = (stage.layoutParams as FrameLayout.LayoutParams).apply {
            width = (art * 1.55f).roundToInt(); height = art; marginStart = (5 * vw).roundToInt()
        }
        reflection.layoutParams = (reflection.layoutParams as FrameLayout.LayoutParams).apply {
            width = art; height = (art * 0.26f).roundToInt(); leftMargin = 0; topMargin = art + (1 * vh).roundToInt()
        }
        reflection.outlineProvider = roundOutline(round); reflection.clipToOutline = true

        // DiscView carre de 1.14*art : ses marges internes de 7 % laissent un disque de exactement art,
        // dont le bord gauche tombe a 0.55*art (left = 0.55 - 0.07 ; top = -0.07).
        val discSize = (art * 1.14f).roundToInt()
        disc.layoutParams = (disc.layoutParams as FrameLayout.LayoutParams).apply {
            width = discSize; height = discSize
            leftMargin = (art * 0.48f).roundToInt(); topMargin = -(art * 0.07f).roundToInt()
        }

        // Halo colore (box-shadow 0 0 16vh -3vh var(--dom)) : ovale radial centre sur la pochette
        val glowSize = (art + 2 * 13 * vh).roundToInt()
        glow.layoutParams = (glow.layoutParams as FrameLayout.LayoutParams).apply {
            width = glowSize; height = glowSize
            leftMargin = (art - glowSize) / 2; topMargin = (art - glowSize) / 2
        }
        glowDrawable.gradientRadius = glowSize / 2f

        sleeve.layoutParams = (sleeve.layoutParams as FrameLayout.LayoutParams).apply { width = art; height = art }
        sleeve.outlineProvider = roundOutline(round); sleeve.clipToOutline = true
        sleeve.elevation = 0f                          // pas d'ombre materielle (recalculee a chaque image) :
        layoutSleeveShadow(round)                      // ombre statique pre-rendue, box-shadow 0 4vh 9vh rgba(0,0,0,.6)
        sheen.background = ShapeDrawable(RectShape()).apply {
            shaderFactory = object : ShapeDrawable.ShaderFactory() {
                override fun resize(sw: Int, sh: Int): Shader = LinearGradient(0f, 0f, sw.toFloat(), sh.toFloat(),
                    intArrayOf(Color.argb(51, 255, 255, 255), Color.TRANSPARENT, Color.TRANSPARENT),
                    floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP)
            }
        }

        // --- Fiche ---
        infoWidth = (36 * vw).roundToInt()
        info.layoutParams = (info.layoutParams as FrameLayout.LayoutParams).apply { width = infoWidth; marginEnd = (5 * vw).roundToInt() }

        year.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1f * vw); year.letterSpacing = 0.3f
        genre.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1f * vw); genre.letterSpacing = 0.3f
        val dotSize = max(2, (5 * px).roundToInt())
        dot.layoutParams = (dot.layoutParams as LinearLayout.LayoutParams).apply {
            width = dotSize; height = dotSize; marginStart = (1.1f * vw).roundToInt(); marginEnd = (1.1f * vw).roundToInt()
        }
        (eyebrow.layoutParams as LinearLayout.LayoutParams).bottomMargin = (2.6f * vh).roundToInt()

        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 4.9f * vw); title.letterSpacing = -0.005f
        setLineHeightEm(title, 0.98f)
        (title.layoutParams as LinearLayout.LayoutParams).bottomMargin = (2 * vh).roundToInt()

        artist.setTextSize(TypedValue.COMPLEX_UNIT_PX, 2.1f * vw); artist.letterSpacing = 0.005f
        (artist.layoutParams as LinearLayout.LayoutParams).bottomMargin = (3.6f * vh).roundToInt()

        edition.gapX = (0.7f * vw).roundToInt(); edition.gapY = (0.7f * vh).roundToInt()
        (edition.layoutParams as LinearLayout.LayoutParams).bottomMargin = (2.6f * vh).roundToInt()
        pills.gapX = (0.8f * vw).roundToInt(); pills.gapY = (0.8f * vh).roundToInt()

        (playing.layoutParams as LinearLayout.LayoutParams).topMargin = (4.2f * vh).roundToInt()
        wave.layoutParams = (wave.layoutParams as LinearLayout.LayoutParams).apply {
            width = (9 * 0.42f * vw).roundToInt(); height = (3.4f * vh).roundToInt()
        }
        playingLabel.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.92f * vw); playingLabel.letterSpacing = 0.26f
        (playingLabel.layoutParams as LinearLayout.LayoutParams).apply {   // gap: 1vw
            val gap = (1 * vw).roundToInt(); leftMargin = gap; marginStart = gap
        }

        (factsBox.layoutParams as LinearLayout.LayoutParams).topMargin = (3.4f * vh).roundToInt()
        factsK.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.9f * vw); factsK.letterSpacing = 0.26f
        (factsK.layoutParams as LinearLayout.LayoutParams).bottomMargin = (1.1f * vh).roundToInt()
        factsT.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.2f * vw)
        setLineHeightEm(factsT, 1.3f)                  // line-height: 1.3 (em, pas x la hauteur native de la police)

        status.setTextSize(TypedValue.COMPLEX_UNIT_PX, 1.5f * vw); status.letterSpacing = 0.1f
        (status.layoutParams as FrameLayout.LayoutParams).bottomMargin = (7 * vh).roundToInt()

        root.requestLayout()
    }

    /** line-height CSS en em : interligne = em * taille, quelle que soit la hauteur native (ascent+descent) de la police. */
    private fun setLineHeightEm(tv: TextView, em: Float) = tv.setLineSpacing(lineSpacingExtra(tv.paint, em), 1f)

    private fun lineSpacingExtra(paint: TextPaint, em: Float): Float {
        val fm = paint.fontMetrics
        return em * paint.textSize - (fm.descent - fm.ascent)
    }

    /**
     * Ombre de la pochette rendue UNE fois dans une bitmap au 1/4 (rect arrondi + BlurMaskFilter),
     * etiree par la vue : zero cout par image, contrairement a l'elevation materielle.
     */
    private fun layoutSleeveShadow(radius: Float) {
        val blur = 9 * vh                               // rayon de flou CSS
        val pad = (blur * 1.2f).roundToInt()            // marge pour la diffusion
        val size = art + 2 * pad
        sleeveShadow.layoutParams = (sleeveShadow.layoutParams as FrameLayout.LayoutParams).apply {
            width = size; height = size
            leftMargin = -pad; topMargin = -pad + (4 * vh).roundToInt()   // decalage 4vh vers le bas
        }
        val q = 4f                                      // 1/4 de resolution
        val bw = (size / q).roundToInt().coerceAtLeast(8)
        sleeveShadow.background = null; sleeveShadowBmp?.recycle()
        val bmp = try { Bitmap.createBitmap(bw, bw, Bitmap.Config.ARGB_8888) } catch (_: Throwable) { null }   // ~200 Ko
        sleeveShadowBmp = bmp
        if (bmp == null) { sleeveShadow.background = null; return }
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            maskFilter = android.graphics.BlurMaskFilter((blur / q) * 0.55f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        val inset = pad / q
        c.drawRoundRect(inset, inset, bw - inset, bw - inset, radius / q, radius / q, p)
        sleeveShadow.background = android.graphics.drawable.BitmapDrawable(resources, bmp).apply {
            isFilterBitmap = true
            alpha = 153                                 // rgba(0,0,0,.6)
        }
    }

    private fun roundOutline(radius: Float) = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius)
    }

    // ---------- Cycle de vie / connexion ----------

    override fun onStart() {
        super.onStart()
        sse = SseClient({ serverUrl }, ::render) { connected ->
            if (connected) hideStatusIf(R.string.offline) else showStatus(getString(R.string.offline), MUTED)
        }.also { it.start() }
    }

    override fun onStop() {
        sse?.stop(); sse = null
        main.removeCallbacks(factCycler)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        mesh.setActive(true)
        if (now.visibility == View.VISIBLE) {
            disc.setSpinning(true); wave.setRunning(true)
            if (facts.size > 1) { main.removeCallbacks(factCycler); main.postDelayed(factCycler, 9_000) }
            nowDrift?.resume(); nowBreath?.resume(); scheduleDim()
        }
        if (idle.visibility == View.VISIBLE) {
            wordmark.start()
            idleDrift?.resume(); idleBreath?.resume()
        }
    }

    override fun onPause() {
        mesh.setActive(false)
        disc.setSpinning(false); wave.setRunning(false)
        wordmark.stop()
        idleDrift?.pause(); idleBreath?.pause()
        main.removeCallbacks(factCycler)
        nowDrift?.pause(); nowBreath?.pause(); main.removeCallbacks(dimNow); main.removeCallbacks(startNowBreath)
        super.onPause()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    // ---------- Telecommande ----------
    // Tout passe par dispatchKeyEvent : une tuile ou une cellule qui a le focus consommerait
    // sinon OK avant l'Activity (et l'appui long « reglages » ne marcherait plus).
    private fun isOk(keyCode: Int) = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
    private val FLOW_KEYS = setOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN,
        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        if (down && screen == Screen.NOW) wakeNow()

        if (code == KeyEvent.KEYCODE_MENU) { if (down && event.repeatCount == 0) showSettings(); return true }

        // Cover Flow en vitrine : la premiere touche ne fait que reveiller l'ecran (appui ET relachement avales).
        if (screen == Screen.PICK) {
            if (down && pick.touch()) { wakeKey = code; return true }
            if (up && wakeKey == code) { wakeKey = -1; return true }
        }

        if (isOk(code)) {
            if (down && event.repeatCount == 0) {
                okLongFired = false
                main.removeCallbacks(okLongPress)
                main.postDelayed(okLongPress, ViewConfiguration.getLongPressTimeout().toLong() + 150L)
            } else if (up) {
                main.removeCallbacks(okLongPress)
                if (okLongFired) { okLongFired = false; currentFocus?.isPressed = false; return true }  // le dialogue est ouvert : pas de clic
                if (screen == Screen.PICK) { pick.ok(); return true }
            }
            if (screen == Screen.PICK) return true           // pas de vue focusable sur le Cover Flow
            return super.dispatchKeyEvent(event)             // tuile / cellule : clic normal au relachement
        }

        if (code == KeyEvent.KEYCODE_BACK && overlayOpen) { if (up) closeOverlay(); return true }
        // Retour pendant la lecture : on revient a l accueil (tuiles) en arretant la lecture cote
        // serveur (lampe comprise) ; le serveur diffuse "idle" et l ecran suit. Retour sur l accueil = quitte.
        if (code == KeyEvent.KEYCODE_BACK && screen == Screen.NOW) {
            if (up) { val url = serverUrl; io.execute { Api.stop(url) }; showIdle() }
            return true
        }

        // Cover Flow : gauche/droite album, haut/bas le de, CH+/CH- (page, piste) artiste suivant.
        if (screen == Screen.PICK && code in FLOW_KEYS) {
            if (down) when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> pick.move(-1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> pick.move(1)
                KeyEvent.KEYCODE_DPAD_UP -> pick.vertical(true)
                KeyEvent.KEYCODE_DPAD_DOWN -> pick.vertical(false)
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> pick.jumpArtist(1)
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> pick.jumpArtist(-1)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------- Tuiles et ecrans superposes ----------

    /** Fond des tuiles : repos = blanc 5 % + trait 1px ; focus = blanc 12 % + trait 2px accent. */
    private fun tileBackground(radius: Float): StateListDrawable {
        val line = max(1, cssPx.roundToInt())
        val normal = GradientDrawable().apply { cornerRadius = radius; setColor(0x0DFFFFFF); setStroke(line, 0x29F6F2EA) }
        val focused = GradientDrawable().apply { cornerRadius = radius; setColor(0x1FFFFFFF); setStroke(max(2, 2 * line), Color.parseColor("#B98A5E")) }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), normal)
        }
    }

    private fun setupTile(t: View, onOpen: () -> Unit) {
        t.setOnClickListener { onOpen() }
        t.setOnFocusChangeListener { v, focused ->
            val s = if (focused) 1.04f else 1f
            v.animate().scaleX(s).scaleY(s).setDuration(150).setInterpolator(easeCss)
        }
    }

    private fun openPick() {
        if (overlayOpen) return
        screen = Screen.PICK
        hideIdleForOverlay()
        pick.show()
    }

    /** L'ecran d'attente passe sous l'overlay (invisible, sans focus) ; la derive continue a tourner. */
    private fun hideIdleForOverlay() {
        if (idle.visibility == View.VISIBLE) {
            idle.animate().cancel()
            idle.visibility = View.INVISIBLE
            wordmark.stop()
        }
    }

    /** Retour (touche Back) : on revient a l'attente, ou au now-playing s'il y a un album. */
    private fun closeOverlay() {
        if (!overlayOpen) return
        pick.hide()
        if (now.visibility == View.VISIBLE && curId != null) {
            screen = Screen.NOW
        } else {
            screen = Screen.IDLE
            now.visibility = View.GONE
            stopNowDrift()
            idle.visibility = View.VISIBLE; idle.alpha = 1f
            wordmark.start(); startIdleAnimations()
            tilePick.requestFocus()
        }
    }

    /** OK sur un album (Cover Flow ou de) : le serveur le diffuse sur /events, l'ecran now-playing suit. */
    private fun pickAlbum(id: String) {
        val url = serverUrl
        io.execute { Api.show(url, id) }
        pick.hide()
        screen = if (now.visibility == View.VISIBLE && curId != null) Screen.NOW else Screen.IDLE
        if (screen == Screen.IDLE) { idle.visibility = View.VISIBLE; idle.alpha = 1f; wordmark.start() }
        showStatus(getString(R.string.searching), MUTED)
    }

    private fun showSettings() {
        val input = EditText(this).apply {
            setText(serverUrl); inputType = InputType.TYPE_TEXT_VARIATION_URI; setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setMessage(R.string.settings_help)
            .setView(input)
            .setPositiveButton(R.string.settings_ok) { _, _ ->
                prefs.edit().putString("server", input.text.toString().trim()).apply()
                sse?.restart()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------- Rendu des etats (render de app.js) ----------

    private fun render(s: JSONObject) {
        when (s.optString("type")) {
            "ping" -> {}
            "album" -> showAlbum(s)
            "searching" -> { cancelNotfound(); showStatus(getString(R.string.searching), MUTED) }
            "notfound" -> {
                cancelNotfound()
                showStatus(getString(R.string.notfound), Color.parseColor("#E9B4B4"))
                notfoundTimer = Runnable { if (now.visibility != View.VISIBLE) showIdle() else hideStatus() }
                    .also { main.postDelayed(it, 3_500) }
            }
            "idle" -> { cancelNotfound(); showIdle() }
        }
    }

    private fun cancelNotfound() { notfoundTimer?.let { main.removeCallbacks(it) }; notfoundTimer = null }

    private fun showIdle() {
        curId = null
        if (now.visibility == View.VISIBLE) {
            now.animate().alpha(0f).setDuration(700).setInterpolator(easeCss).withEndAction { now.visibility = View.GONE }
        }
        disc.setSpinning(false); wave.setRunning(false)
        stopFacts()
        if (overlayOpen) { hideStatus(); return }       // l'overlay reste ouvert ; l'attente reviendra a sa fermeture
        stopNowDrift()
        screen = Screen.IDLE
        tilePick.requestFocus()
        idle.animate().cancel()
        checkUpdates()
        if (idle.visibility != View.VISIBLE) { idle.visibility = View.VISIBLE; idle.alpha = 0f }
        idle.animate().alpha(1f).setDuration(700).setInterpolator(easeCss)
        wordmark.start()
        startIdleAnimations()
        hideStatus()
    }

    private fun showAlbum(s: JSONObject) {
        cancelNotfound()
        setPalette(s.optJSONObject("palette"))

        // Meme album deja affiche (infos de pressage arrivees apres coup) : on complete
        // en douceur, sans recharger la pochette ni relancer les facts.
        val id = if (s.has("id") && !s.isNull("id")) s.opt("id").toString() else null
        if (id != null && id == curId) {
            setVinyl(s); setDisc(s); setYear(s); setEdition(s)
            return
        }
        curId = id
        // Nouvel album : un ecran superpose se referme, et l'ecoute entre dans l'historique local.
        if (overlayOpen) { pick.hide() }
        scheduleDim()
        screen = Screen.NOW
        if (id != null) history.add(Played(id, s.str("title"), s.str("artist"), s.str("cover"), System.currentTimeMillis()))

        setVinyl(s); setDisc(s)
        fitTitle(s.str("title"))
        artist.text = s.str("artist")
        setYear(s); setEdition(s)

        pills.removeAllViews()
        for (st in strings(s.optJSONArray("styles")).take(3)) pills.addView(makePill(st))

        // Pochette : telechargee en fond (pleine HD, ARGB pour eviter le banding), puis
        // fondue ; la meme bitmap sert a la pochette, au disque et au fond.
        val coverPath = s.str("cover")
        val coverUrl = serverUrl.trimEnd('/') + coverPath
        if (coverPath.isNotBlank() && coverUrl != currentCover) {
            val seq = ++coverSeq
            // Comme sur le web (img.onload -> swap) : l'ancienne pochette reste affichee pendant le
            // telechargement, puis chaque vue recoit la nouvelle bitmap, ce qui lache l'ancienne
            // reference au meme instant (deux pochettes HD ne coexistent que le temps du swap).
            io.execute {
                val bmp = Images.fetch(coverUrl, 1080, Bitmap.Config.ARGB_8888) ?: return@execute
                val refl = Images.reflection(bmp, 0.26f)          // null si la memoire manque
                main.post {
                    if (seq != coverSeq || isDestroyed) { bmp.recycle(); refl?.recycle(); return@post }
                    currentCover = coverUrl
                    cover.setImageBitmap(bmp)                     // remplace (et libere) l'ancienne
                    if (cover.alpha < 1f) cover.animate().alpha(1f).setDuration(800).setInterpolator(easeCss)
                    if (refl != null) reflection.setImageBitmap(refl) else reflection.setImageDrawable(null)
                    disc.setCover(bmp)
                    // Fond floute = couche optionnelle : s'il manque de memoire, on la saute.
                    try { mesh.setCover(bmp) } catch (_: Throwable) { try { mesh.setCover(null) } catch (_: Throwable) {} }
                }
            }
        }

        hideStatus()
        if (idle.visibility == View.VISIBLE) {
            idle.animate().alpha(0f).setDuration(700).setInterpolator(easeCss).withEndAction {
                idle.visibility = View.GONE
                wordmark.stop(); stopIdleAnimations()
            }
        } else if (idle.visibility == View.INVISIBLE) {
            // Cache sous un overlay qui vient de se fermer : plus besoin de la derive.
            idle.visibility = View.GONE; stopIdleAnimations()
        }
        // Un fondu de sortie encore en cours (idle arrive puis album aussitot) est annule.
        now.animate().cancel()
        if (now.visibility != View.VISIBLE || now.alpha < 1f) enterNow()
        disc.setSpinning(true); wave.setRunning(true)
        startFacts(strings(s.optJSONArray("facts")))
    }

    /** Animation d'entree de #now.enter : fondu, disque, pochette, puis la fiche en cascade. */
    private fun enterNow() {
        now.visibility = View.VISIBLE
        now.alpha = 0f
        now.animate().alpha(1f).setDuration(650).setInterpolator(easeCss)
        startNowDrift()
        main.removeCallbacks(startNowBreath); nowBreath?.stop(); main.postDelayed(startNowBreath, 1200)

        val discSize = if (disc.width > 0) disc.width.toFloat() else art * 1.14f
        disc.alpha = 0f; disc.translationX = -0.14f * discSize
        disc.animate().alpha(1f).translationX(0f).setDuration(1100).setInterpolator(easeEnter).withLayer()

        for (v in arrayOf(sleeve, sleeveShadow, glow)) {
            v.alpha = 0f; v.translationY = 2 * vh; v.scaleX = 0.95f; v.scaleY = 0.95f
            v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(900).setInterpolator(easeEnter).withLayer()
        }

        val rows = arrayOf(eyebrow, title, artist, edition, pills, playing)
        val delays = longArrayOf(150, 250, 350, 450, 520, 600)
        for (i in rows.indices) {
            val v = rows[i]
            if (v.visibility != View.VISIBLE) continue
            v.alpha = 0f; v.translationY = 1.6f * vh
            v.animate().alpha(1f).translationY(0f).setDuration(800).setStartDelay(delays[i]).setInterpolator(easeCss).withLayer()
        }
    }

    // ---------- Palette (setPalette de app.js) ----------

    private var curPalette = intArrayOf(Color.parseColor("#2A2730"), Color.parseColor("#3A3550"), Color.parseColor("#6D5B7E"), Color.parseColor("#B98A5E"))

    /** Cover Flow : le fond prend la couleur de la pochette au centre ; null = retour a la palette courante. */
    private fun wallTint(col: Int?, bmp: Bitmap?) {
        if (col == null) {
            mesh.setPalette(curPalette[0], intArrayOf(curPalette[1], curPalette[2], curPalette[3]))
            val cur = if (now.visibility == View.VISIBLE && curId != null) (cover.drawable as? BitmapDrawable)?.bitmap else null
            try { mesh.setCover(cur) } catch (_: Throwable) {}
            return
        }
        val hsv = FloatArray(3); Color.colorToHSV(col, hsv)
        val dark = FloatArray(3).also { it[0] = hsv[0]; it[1] = hsv[1]; it[2] = (hsv[2] * 0.55f).coerceAtLeast(0.12f) }
        val light = FloatArray(3).also { it[0] = hsv[0]; it[1] = (hsv[1] * 0.7f); it[2] = (hsv[2] * 1.25f).coerceAtMost(0.85f) }
        mesh.setPalette(col, intArrayOf(Color.HSVToColor(dark), col, Color.HSVToColor(light)))
        try { mesh.setCover(bmp) } catch (_: Throwable) {}
    }


    private fun setPalette(p: JSONObject?) {
        if (p == null) return
        val dom = parseColor(p.str("dominant"), "#2A2730")
        val cols = strings(p.optJSONArray("colors"))
        val a1 = parseColor(cols.getOrNull(0), p.str("dominant").ifBlank { "#3A3550" })
        val a2 = parseColor(cols.getOrNull(1) ?: cols.getOrNull(0), p.str("dominant").ifBlank { "#6D5B7E" })
        val a3 = parseColor(cols.getOrNull(2) ?: cols.getOrNull(0), p.str("dominant").ifBlank { "#B98A5E" })
        applyPalette(dom, a1, a2, a3)
    }

    private fun applyPalette(dom: Int, a1: Int, a2: Int, a3: Int) {
        paletteA3 = a3
        curPalette = intArrayOf(dom, a1, a2, a3)
        mesh.setPalette(dom, intArrayOf(a1, a2, a3))
        disc.setDominant(dom)
        wave.setColors(a2, a3)
        (dot.background as? GradientDrawable)?.setColor(a3)
        ruleDrawable.colors = intArrayOf(Color.TRANSPARENT, a3, Color.TRANSPARENT)
        glowDrawable.colors = intArrayOf(withAlpha(dom, 140), withAlpha(dom, 50), withAlpha(dom, 0))
        // .facts-k : color-mix(in srgb, var(--a3) 35%, #f7f2e9 65%)
        factsK.setTextColor(mix(a3, Color.parseColor("#F7F2E9"), 0.35f))
    }

    // ---------- Vinyle / picture disc / annee / edition ----------

    private fun setVinyl(s: JSONObject) {
        val v = s.optJSONObject("vinyl")
        disc.setVinyl(parseColorOrNull(v?.str("color")), v?.optBoolean("clear", false) ?: false)
    }

    private fun setDisc(s: JSONObject) {
        val path = s.str("disc")
        if (path.isBlank()) {
            discSeq++
            currentDisc = null; currentDiscBmp = null
            disc.setPictureDisc(null, 0f, 0f, 1f)
            return
        }
        val adj = s.optJSONObject("discAdj")
        val ox = adj?.optDouble("x", 0.0)?.toFloat() ?: 0f
        val oy = adj?.optDouble("y", 0.0)?.toFloat() ?: 0f
        val sc = adj?.optDouble("s", 1.0)?.toFloat() ?: 1f
        val url = serverUrl.trimEnd('/') + path
        val have = currentDiscBmp
        if (url == currentDisc && have != null) {
            disc.setPictureDisc(have, ox, oy, sc)
            return
        }
        currentDisc = null; currentDiscBmp = null
        disc.setPictureDisc(null, 0f, 0f, 1f)           // l'ancien picture disc part avant le telechargement
        val seq = ++discSeq
        io.execute {
            val bmp = Images.fetch(url, 1080, Bitmap.Config.ARGB_8888) ?: return@execute
            main.post {
                if (seq != discSeq || isDestroyed) { bmp.recycle(); return@post }
                currentDisc = url; currentDiscBmp = bmp
                disc.setPictureDisc(bmp, ox, oy, sc)
            }
        }
    }

    /** Au-dessus du titre : la vraie annee de sortie (originalYear), sinon celle du pressage. */
    private fun setYear(s: JSONObject) {
        val d = s.optJSONObject("details")
        val y = (d?.str("originalYear") ?: "").ifBlank { s.str("year") }
        year.text = y
        val g = strings(s.optJSONArray("genres")).firstOrNull() ?: ""
        genre.text = g
        val showGenre = g.isNotBlank()
        dot.visibility = if (showGenre && y.isNotBlank()) View.VISIBLE else View.GONE
        genre.visibility = if (showGenre) View.VISIBLE else View.GONE
    }

    /** Ligne "edition" : couleur du vinyle, poids, edition limitee, numerote, RSD, ... (setEdition de app.js). */
    private fun setEdition(s: JSONObject) {
        edition.removeAllViews()
        val v = s.optJSONObject("vinyl")
        val d = s.optJSONObject("details")
        val tags = strings(d?.optJSONArray("edition"))
        fun has(re: Regex) = tags.any { re.containsMatchIn(it) }
        val chips = ArrayList<Pair<Int?, String>>()

        val label = v?.str("label") ?: ""
        if (label.isNotBlank()) chips.add(parseColorOrNull(v?.str("color")) to label)
        val weight = v?.str("weight") ?: ""
        if (weight.isNotBlank()) chips.add(null to weight)
        val qty = if (d != null && !d.isNull("qty")) d.optInt("qty", 0) else 0
        if (qty > 0) chips.add(null to "Édition limitée · ${frNumber(qty)} ex.")
        else if (has(Regex("limited", RegexOption.IGNORE_CASE))) chips.add(null to "Édition limitée")
        if (has(Regex("numbered", RegexOption.IGNORE_CASE))) chips.add(null to "Numéroté")
        if (has(Regex("record store day|rsd", RegexOption.IGNORE_CASE))) chips.add(null to "Record Store Day")
        if (has(Regex("picture disc", RegexOption.IGNORE_CASE))) chips.add(null to "Picture Disc")
        if (has(Regex("marbled|marble|marbré", RegexOption.IGNORE_CASE))) chips.add(null to "Marbré")
        if (has(Regex("splatter|éclabouss", RegexOption.IGNORE_CASE))) chips.add(null to "Splatter")
        if (has(Regex("signed|autograph|dédicac", RegexOption.IGNORE_CASE))) chips.add(null to "✒ Signé")
        if (has(Regex("etched", RegexOption.IGNORE_CASE))) chips.add(null to "Face gravée")
        if (has(Regex("anniversary", RegexOption.IGNORE_CASE))) chips.add(null to "Édition anniversaire")
        else if (has(Regex("reissue|repress", RegexOption.IGNORE_CASE))) chips.add(null to "Réédition")

        for ((dotColor, text) in chips) edition.addView(makeChip(text, dotColor))
        edition.visibility = if (chips.isEmpty()) View.GONE else View.VISIBLE
    }

    /** #edition li */
    private fun makeChip(text: String, dotColor: Int?): TextView = TextView(this).apply {
        this.text = text
        typeface = resources.getFont(R.font.space_grotesk)
        setFontVariationSettings("'wght' 500")
        setTextColor(INK); alpha = 0.92f
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.92f * vw); letterSpacing = 0.06f
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.pill_bg)
        val ph = (1.3f * vh).roundToInt(); val pv = (0.72f * vh).roundToInt()
        setPadding(ph, pv, ph, pv)
        if (dotColor != null) {
            val size = (0.82f * vw).roundToInt()
            val d = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(dotColor)
                setStroke(max(1, cssPx.roundToInt()), Color.argb(77, 255, 255, 255))
                setBounds(0, 0, size, size)
            }
            setCompoundDrawablesRelative(d, null, null, null)
            compoundDrawablePadding = (0.55f * vw).roundToInt()
        }
    }

    /** #pills li */
    private fun makePill(text: String): TextView = TextView(this).apply {
        this.text = text
        typeface = resources.getFont(R.font.space_grotesk)
        setFontVariationSettings("'wght' 500")
        setTextColor(INK)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.9f * vw); letterSpacing = 0.14f
        isAllCaps = true
        includeFontPadding = false
        setBackgroundResource(R.drawable.pill_bg)
        val ph = (1.5f * vh).roundToInt(); val pv = (0.95f * vh).roundToInt()
        setPadding(ph, pv, ph, pv)
    }

    /** fitTitle : on part de 4.9vw et on reduit de 5 % tant que le titre depasse 2 lignes. */
    private fun fitTitle(text: String) {
        var size = 4.9f * vw
        val width = if (infoWidth > 0) infoWidth else (36 * vw).roundToInt()
        if (width > 0 && text.isNotEmpty()) {
            val paint = TextPaint(title.paint)
            var guard = 0
            while (size > 22f * cssPx && guard++ < 40) {
                paint.textSize = size
                val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                    .setLineSpacing(lineSpacingExtra(paint, 0.98f), 1f).setIncludePad(false).build()
                if (layout.lineCount <= 2) break
                size *= 0.95f
            }
        }
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        setLineHeightEm(title, 0.98f)                  // l'interligne suit la taille reduite
        title.text = text
    }

    // ---------- Fun facts : rotation 9 s, fondu 350 ms ----------

    private fun startFacts(list: List<String>) {
        stopFacts()
        facts = list
        if (facts.isEmpty()) return
        factIndex = 0
        factsT.text = facts[0]
        factsT.alpha = 0.9f
        factsBox.animate().alpha(1f).setDuration(500).setInterpolator(easeCss)
        if (facts.size > 1) main.postDelayed(factCycler, 9_000)
    }

    private fun stopFacts() {
        main.removeCallbacks(factCycler)
        facts = emptyList()
        factsBox.animate().alpha(0f).setDuration(500).setInterpolator(easeCss)
    }

    private fun showNextFact() {
        if (facts.isEmpty()) return
        factIndex = (factIndex + 1) % facts.size
        val next = facts[factIndex]
        factsT.animate().alpha(0f).setDuration(350).setInterpolator(easeCss).withEndAction {
            factsT.text = next
            factsT.animate().alpha(0.9f).setDuration(350).setInterpolator(easeCss)
        }
    }

    // ---------- Ecran d'attente : derive lente ±0.7vw / ±0.9vh sur 120 s (anti burn-in) ----------

    private fun startIdleAnimations() {
        if (scrW == 0f) return
        idleDrift?.let { if (it.running) return; it.resume(); return }
        if (DRIFT) idleDrift = SlowDrift(idle, 0.7f * vw, 0.9f * vh, main).also { it.start() }
        if (idleBreath == null) idleBreath = Breath(listOf(wordmark to 0.012f))
        idleBreath?.let { if (!it.running) it.start() }
    }

    private fun stopIdleAnimations() {
        idleDrift?.stop(); idleDrift = null
        idleBreath?.stop()
    }

    // ---------- Now-playing : derive ±0.6vw / ±0.8vh sur 120 s + attenuation a 0.78 apres 45 min ----------

    private fun startNowDrift() {
        if (scrW == 0f) return
        nowDrift?.let { if (!it.running) it.resume(); scheduleDim(); return }
        if (DRIFT) nowDrift = SlowDrift(now, 0.6f * vw, 0.8f * vh, main).also { it.start() }
        scheduleDim()
    }

    private fun stopNowDrift() {
        nowDrift?.stop(); nowDrift = null
        main.removeCallbacks(startNowBreath); nowBreath?.stop()
        main.removeCallbacks(dimNow)
    }

    private fun scheduleDim() {
        main.removeCallbacks(dimNow)
        main.postDelayed(dimNow, 45 * 60_000L)
    }

    /** Touche ou nouvel album : on revient a pleine intensite et on repart pour 45 min. */
    private fun wakeNow() {
        main.removeCallbacks(dimNow)
        if (now.visibility == View.VISIBLE && now.alpha < 1f && now.alpha >= 0.78f) now.animate().alpha(1f).setDuration(400).setInterpolator(easeCss)
        scheduleDim()
    }

    // ---------- Tuile / de « Au hasard » ----------

    private fun pickRandom() {
        if (randomBusy) return
        randomBusy = true
        showStatus(getString(R.string.searching), MUTED)
        val recent = history.list(5).map { it.id }.toSet()   // pas les 5 dernieres ecoutes
        pick.randomId(recent) { id ->
            randomBusy = false
            if (id == null) showStatus(getString(R.string.random_empty), Color.parseColor("#E9B4B4")) else pickAlbum(id)
        }
    }

    // ---------- Mise a jour depuis la TV ----------

    private fun checkUpdates() {
        updater.check { r ->
            if (r != null) showUpdatePill(getString(R.string.update_available, r.version)) else hideUpdatePill()
        }
    }

    private fun showUpdatePill(text: String) {
        updatePill.text = text
        if (updatePill.visibility != View.VISIBLE) {
            updatePill.visibility = View.VISIBLE; updatePill.alpha = 0f
            updatePill.animate().alpha(1f).setDuration(400).setInterpolator(easeCss)
        }
        for (t in arrayOf(tilePick, tileRandom)) t.nextFocusDownId = R.id.update_pill
    }

    private fun hideUpdatePill() {
        if (updatePill.isFocused) tilePick.requestFocus()
        updatePill.visibility = View.GONE
        for (t in arrayOf(tilePick, tileRandom)) t.nextFocusDownId = View.NO_ID
    }

    private fun onUpdateClick() {
        val r = updater.latest ?: return
        if (updater.downloading) return
        if (!updater.canInstall()) {
            // Reglage TV a faire une fois : « Installer des applis inconnues » pour Vinylia.
            updatePill.text = getString(R.string.update_permission)
            updater.openInstallPermission()
            return
        }
        updater.download(r, { pct -> updatePill.text = getString(R.string.update_downloading, pct) }) { file ->
            if (file == null) { updatePill.text = getString(R.string.update_error); return@download }
            updatePill.text = getString(R.string.update_installing)
            if (!updater.install(file)) updatePill.text = getString(R.string.update_error)
        }
    }

    // ---------- Message d'etat (#status) ----------

    private var statusKey: String? = null
    private fun showStatus(text: String, color: Int) {
        statusKey = text
        status.text = text; status.setTextColor(color)
        status.animate().alpha(1f).translationY(0f).setDuration(400).setInterpolator(easeCss)
    }
    private fun hideStatus() {
        statusKey = null
        status.animate().alpha(0f).translationY(1 * vh).setDuration(400).setInterpolator(easeCss)
    }
    private fun hideStatusIf(resId: Int) { if (statusKey == getString(resId)) hideStatus() }

    // ---------- Utilitaires ----------

    private fun strings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            if (arr.isNull(i)) continue
            val s = arr.optString(i)
            if (s.isNotBlank()) out.add(s)
        }
        return out
    }

    private fun parseColor(s: String?, fallback: String): Int =
        parseColorOrNull(s) ?: try { Color.parseColor(fallback) } catch (_: Exception) { Color.DKGRAY }

    private fun parseColorOrNull(s: String?): Int? {
        if (s.isNullOrBlank()) return null
        return try { Color.parseColor(s.trim()) } catch (_: Exception) { null }
    }

    /** Desactive le son systeme (focus / clic) sur toute la hierarchie : la TV bipe sinon a chaque tuile. */
    private fun muteSystemSounds(v: View) {
        v.isSoundEffectsEnabled = false
        if (v is ViewGroup) for (i in 0 until v.childCount) muteSystemSounds(v.getChildAt(i))
    }

    private fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    /** Melange srgb : t de `a`, (1-t) de `b`. */
    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, y: Int) = (x * t + y * (1f - t)).roundToInt().coerceIn(0, 255)
        return Color.rgb(ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }

    /** 2025 -> "2 025" avec espace fine insecable (toLocaleString fr-FR). */
    private fun frNumber(n: Int): String {
        val digits = n.toString()
        val sb = StringBuilder()
        for (i in digits.indices) {
            if (i > 0 && (digits.length - i) % 3 == 0) sb.append(' ')
            sb.append(digits[i])
        }
        return sb.toString()
    }

    private companion object {
        val INK: Int = Color.parseColor("#F6F2EA")
        val MUTED: Int = Color.argb(143, 246, 242, 234)   // rgba(246,242,234,.56)
    }
}

/**
 * Rangee de puces qui passe a la ligne (flex-wrap) : utilisee pour #edition et #pills.
 * `gapX` / `gapY` = l'ecart CSS entre puces.
 */
class ChipRow @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : ViewGroup(ctx, attrs) {

    var gapX = 0
    var gapY = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec)
        val childW = MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST)
        val childH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var x = 0; var y = 0; var rowH = 0; var usedW = 0; var any = false
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            c.measure(childW, childH)
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gapY; rowH = 0 }
            x += c.measuredWidth + gapX
            rowH = max(rowH, c.measuredHeight)
            usedW = max(usedW, x - gapX)
            any = true
        }
        val h = if (any) y + rowH else 0
        setMeasuredDimension(resolveSize(usedW, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gapY; rowH = 0 }
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            x += c.measuredWidth + gapX
            rowH = max(rowH, c.measuredHeight)
        }
    }

    override fun shouldDelayChildPressedState() = false
}
