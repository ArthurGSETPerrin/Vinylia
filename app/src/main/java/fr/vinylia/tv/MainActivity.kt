package fr.vinylia.tv

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Ecran Vinylia pour Android TV. Reprend la page web (public/index.html) en natif :
 * ecoute le serveur en SSE, affiche l'album reconnu, les lumieres restent cote serveur.
 */
class MainActivity : Activity() {

    private lateinit var prefs: android.content.SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var bg: ImageView
    private lateinit var tint: View
    private lateinit var idle: View
    private lateinit var wordmark: TextView
    private lateinit var tagline: TextView
    private lateinit var now: View
    private lateinit var stage: View
    private lateinit var disc: DiscView
    private lateinit var cover: ImageView
    private lateinit var gap: Space
    private lateinit var info: View
    private lateinit var eyebrow: TextView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var pills: LinearLayout
    private lateinit var wave: WaveView
    private lateinit var fact: TextView
    private lateinit var status: TextView

    private var sse: SseClient? = null
    private var currentCover: String? = null
    private var loadSeq = 0
    private var notfoundTimer: Runnable? = null
    private var facts: List<String> = emptyList()
    private var factIndex = 0
    private val factCycler = object : Runnable {
        override fun run() { showNextFact(); main.postDelayed(this, 12_000) }
    }
    private var idleDrift: ObjectAnimator? = null
    private var breathe: ObjectAnimator? = null

    private val serverUrl: String
        get() = prefs.getString("server", getString(R.string.settings_hint))!!

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("vinylia", MODE_PRIVATE)
        // Adresse passee par ADB : adb shell am start -n fr.vinylia.tv/.MainActivity --es server http://IP:3000
        intent?.getStringExtra("server")?.let { prefs.edit().putString("server", it).apply() }

        setContentView(R.layout.activity_main)
        bg = findViewById(R.id.bg); tint = findViewById(R.id.tint)
        idle = findViewById(R.id.idle); wordmark = findViewById(R.id.wordmark); tagline = findViewById(R.id.tagline)
        now = findViewById(R.id.now); stage = findViewById(R.id.stage); disc = findViewById(R.id.disc)
        cover = findViewById(R.id.cover); gap = findViewById(R.id.gap); info = findViewById(R.id.info)
        eyebrow = findViewById(R.id.eyebrow); title = findViewById(R.id.title); artist = findViewById(R.id.artist)
        pills = findViewById(R.id.pills); wave = findViewById(R.id.wave); fact = findViewById(R.id.fact)
        status = findViewById(R.id.status)

        // Voile : radial + lineaire, comme en CSS
        tint.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(71, 0, 0, 0), Color.argb(128, 0, 0, 0)))
        // Coins arrondis de la pochette
        cover.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, 8f * resources.displayMetrics.density)
        }
        cover.clipToOutline = true

        findViewById<View>(R.id.root).post { layoutForScreen() }
        startIdleAnimations()
    }

    /** Tailles en % de l'ecran, memes ratios que le CSS (vh/vw). */
    private fun layoutForScreen() {
        val root = findViewById<View>(R.id.root)
        val w = root.width.toFloat(); val h = root.height.toFloat()
        val art = (h * 0.46f).toInt()

        stage.layoutParams = (stage.layoutParams as LinearLayout.LayoutParams).apply { width = (art * 1.4f).toInt(); height = art }
        disc.layoutParams = (disc.layoutParams as ViewGroup.MarginLayoutParams).apply { width = art; height = art; leftMargin = (art * 0.44f).toInt() }
        cover.layoutParams = (cover.layoutParams as ViewGroup.MarginLayoutParams).apply { width = art; height = art }
        gap.layoutParams = gap.layoutParams.apply { width = (w * 0.065f).toInt() }
        info.layoutParams = info.layoutParams.apply { width = (w * 0.40f).toInt() }

        wordmark.setTextSize(TypedValue.COMPLEX_UNIT_PX, w * 0.08f)
        wordmark.letterSpacing = 0.06f
        tagline.setTextSize(TypedValue.COMPLEX_UNIT_PX, w * 0.015f)
        (tagline.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (h * 0.024f).toInt()

        eyebrow.setTextSize(TypedValue.COMPLEX_UNIT_PX, w * 0.0105f); eyebrow.letterSpacing = 0.26f
        (eyebrow.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = (h * 0.024f).toInt()
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, w * 0.042f); title.letterSpacing = -0.018f
        title.setLineSpacing(0f, 0.95f)
        (title.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = (h * 0.016f).toInt()
        artist.setTextSize(TypedValue.COMPLEX_UNIT_PX, w * 0.021f)
        (artist.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = (h * 0.034f).toInt()
        wave.layoutParams = wave.layoutParams.apply { width = (w * 0.05f).toInt(); height = (h * 0.04f).toInt() }
        (wave.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (h * 0.04f).toInt()
        fact.setTextSize(TypedValue.COMPLEX_UNIT_PX, w * 0.0125f)
        (fact.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (h * 0.04f).toInt()
        status.setTextSize(TypedValue.COMPLEX_UNIT_PX, w * 0.016f); status.letterSpacing = 0.06f
        (status.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = (h * 0.08f).toInt()
    }

    // ---------- Cycle de vie / connexion ----------

    override fun onStart() {
        super.onStart()
        sse = SseClient({ serverUrl }, ::render) { connected ->
            if (connected) hideStatusIf(R.string.offline) else showStatus(getString(R.string.offline), Color.parseColor("#8FF5F1EA"))
        }.also { it.start() }
    }

    override fun onStop() {
        sse?.stop(); sse = null
        main.removeCallbacks(factCycler)
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) { showSettings(); return true }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) { showSettings(); return true }
        return super.onKeyLongPress(keyCode, event)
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

    // ---------- Rendu des etats ----------

    private fun render(s: JSONObject) {
        when (s.optString("type")) {
            "ping" -> {}
            "album" -> showAlbum(s)
            "searching" -> { cancelNotfound(); showStatus(getString(R.string.searching), Color.parseColor("#8FF5F1EA")) }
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
        now.animate().alpha(0f).setDuration(700).withEndAction { now.visibility = View.GONE }
        disc.setSpinning(false); wave.setRunning(false)
        main.removeCallbacks(factCycler)
        idle.visibility = View.VISIBLE
        idle.animate().alpha(1f).setDuration(700)
        bg.animate().alpha(0f).setDuration(1200)
        startIdleAnimations()
        hideStatus()
    }

    private fun showAlbum(s: JSONObject) {
        cancelNotfound()
        val palette = s.optJSONObject("palette")
        val dominant = parseColor(palette?.optString("dominant"), "#2A2730")
        val colors = palette?.optJSONArray("colors")
        val a2 = parseColor(colors?.optString(1), "#6D5B7E")
        val a3 = parseColor(colors?.optString(2), "#B98A5E")
        disc.setLabelColor(dominant)
        wave.setColors(a2, a3)

        title.text = s.optString("title")
        artist.text = s.optString("artist")
        val genre = s.optJSONArray("genres")?.optString(0) ?: ""
        val year = s.optString("year")
        eyebrow.text = listOf(year, genre).filter { it.isNotBlank() }.joinToString("   ·   ")

        pills.removeAllViews()
        val styles = s.optJSONArray("styles")
        val w = findViewById<View>(R.id.root).width.toFloat(); val h = findViewById<View>(R.id.root).height.toFloat()
        for (i in 0 until minOf(4, styles?.length() ?: 0)) {
            pills.addView(TextView(this).apply {
                text = styles!!.optString(i).uppercase()
                setTextColor(Color.parseColor("#F5F1EA"))
                setTextSize(TypedValue.COMPLEX_UNIT_PX, w * 0.0095f); letterSpacing = 0.12f
                setBackgroundResource(R.drawable.pill_bg)
                setPadding((h * 0.016f).toInt(), (h * 0.009f).toInt(), (h * 0.016f).toInt(), (h * 0.009f).toInt())
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { rightMargin = (w * 0.009f).toInt() }
            })
        }

        // Facts (optionnels : envoyes par le serveur s'il en a)
        facts = s.optJSONArray("facts")?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() } } ?: emptyList()
        factIndex = 0
        main.removeCallbacks(factCycler)
        if (facts.isNotEmpty()) main.post(factCycler) else fact.alpha = 0f

        // Pochette : telechargee en fond, puis cross-fade pochette + fond.
        // Si le fichier manque, on garde l'ancienne image plutot qu'un trou.
        val coverUrl = serverUrl.trimEnd('/') + s.optString("cover")
        if (coverUrl != currentCover) {
            val seq = ++loadSeq
            val art = (h * 0.46f).toInt().coerceAtLeast(300)
            io.execute {
                val bmp = Images.fetch(coverUrl, art) ?: return@execute
                val blurred = Images.blurredBackground(bmp)
                main.post {
                    if (seq != loadSeq) { bmp.recycle(); blurred.recycle(); return@post }
                    currentCover = coverUrl
                    cover.setImageBitmap(bmp); cover.animate().alpha(1f).setDuration(800)
                    bg.setImageBitmap(blurred); bg.animate().alpha(1f).setDuration(1200)
                }
            }
        }

        hideStatus()
        idleDrift?.cancel(); breathe?.cancel()
        idle.animate().alpha(0f).setDuration(700).withEndAction { idle.visibility = View.GONE }
        if (now.visibility != View.VISIBLE) {
            now.visibility = View.VISIBLE
            now.alpha = 0f; now.translationY = h * 0.022f
            now.animate().alpha(1f).translationY(0f).setDuration(900)
        }
        disc.setSpinning(true); wave.setRunning(true)
    }

    private fun showNextFact() {
        if (facts.isEmpty()) return
        val next = facts[factIndex % facts.size]; factIndex++
        fact.animate().alpha(0f).setDuration(400).withEndAction {
            fact.text = next
            fact.animate().alpha(1f).setDuration(600)
        }
    }

    // ---------- Ecran d'attente : derive lente (anti burn-in) + respiration ----------

    private fun startIdleAnimations() {
        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()
        if (idleDrift?.isRunning == true) return
        idle.translationX = -w * 0.006f; idle.translationY = -h * 0.008f
        idleDrift = ObjectAnimator.ofFloat(idle, View.TRANSLATION_X, -w * 0.006f, w * 0.006f).apply {
            duration = 110_000; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
            addUpdateListener { idle.translationY = (it.animatedValue as Float) / w * h * 0.008f / 0.006f }
            start()
        }
        breathe = ObjectAnimator.ofFloat(wordmark, View.ALPHA, 0.82f, 0.98f).apply {
            duration = 3_500; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator(); start()
        }
    }

    // ---------- Message d'etat ----------

    private var statusKey: String? = null
    private fun showStatus(text: String, color: Int) {
        statusKey = text
        status.text = text; status.setTextColor(color)
        status.translationY = resources.displayMetrics.heightPixels * 0.01f
        status.animate().alpha(1f).translationY(0f).setDuration(400)
    }
    private fun hideStatus() { statusKey = null; status.animate().alpha(0f).setDuration(400) }
    private fun hideStatusIf(resId: Int) { if (statusKey == getString(resId)) hideStatus() }

    private fun parseColor(s: String?, fallback: String): Int =
        try { Color.parseColor(if (s.isNullOrBlank()) fallback else s) } catch (_: Exception) { Color.parseColor(fallback) }
}
