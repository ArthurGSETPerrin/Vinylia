package fr.vinylia.tv

import android.os.Handler
import android.view.View
import kotlin.math.cos
import kotlin.math.PI

/**
 * Derive anti burn-in a tres basse frequence : la vue est deplacee d'un pas toutes les
 * `stepMs` (au lieu d'un ObjectAnimator qui force un rendu a chaque vsync). Trajectoire
 * en cosinus sur `periodMs`, amplitude ±dx / ±dy ; on garde l'ecran a 30 fps.
 */
class SlowDrift(private val view: View, private val dx: Float, private val dy: Float, private val main: Handler,
                private val periodMs: Long = 120_000L, private val stepMs: Long = 1_500L) {
    private var t0 = 0L
    private var pausedAt = 0L
    var running = false
        private set
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val t = (System.currentTimeMillis() - t0).toDouble() / periodMs
            view.translationX = (-dx * cos(2 * PI * t)).toFloat()
            view.translationY = (-dy * cos(2 * PI * t * 0.73)).toFloat()
            main.postDelayed(this, stepMs)
        }
    }

    fun start() { if (running) return; running = true; t0 = System.currentTimeMillis(); main.post(tick) }
    fun pause() { if (!running) return; running = false; pausedAt = System.currentTimeMillis(); main.removeCallbacks(tick) }
    fun resume() { if (running) return; if (pausedAt > 0) t0 += System.currentTimeMillis() - pausedAt; running = true; main.post(tick) }
    fun stop() { running = false; main.removeCallbacks(tick); view.translationX = 0f; view.translationY = 0f; pausedAt = 0 }
}
