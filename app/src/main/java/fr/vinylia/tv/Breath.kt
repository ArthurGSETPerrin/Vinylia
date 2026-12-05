package fr.vinylia.tv

import android.view.Choreographer
import android.view.View
import kotlin.math.PI
import kotlin.math.cos

/**
 * Respiration lente : les vues grossissent de `amp` (1.5 % = 0.015) puis reviennent, sur un
 * cycle `periodMs` en ease-in-out (cosinus). Le halo optionnel s'eclaircit en phase
 * (alpha glowMin -> 1). Mise a jour sur les vsync pairs uniquement (voir Vsync) : simples
 * proprietes de transformation, aucun redessin supplementaire.
 */
class Breath(private val views: List<Pair<View, Float>>, private val glow: View? = null,
             private val glowMin: Float = 0.82f, private val periodMs: Long = 9_000L) {
    private var t0 = 0L
    private var pausedAt = 0L
    var running = false
        private set
    private val cb = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (Vsync.even(frameTimeNanos)) {
                val t = ((System.currentTimeMillis() - t0) % periodMs).toDouble() / periodMs
                val k = ((1.0 - cos(2 * PI * t)) / 2.0).toFloat()      // 0 -> 1 -> 0, ease-in-out
                for ((v, amp) in views) { val s = 1f + amp * k; v.scaleX = s; v.scaleY = s }
                glow?.alpha = glowMin + (1f - glowMin) * k
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun start() { if (running) return; running = true; t0 = System.currentTimeMillis(); Choreographer.getInstance().postFrameCallback(cb) }
    fun pause() { if (!running) return; running = false; pausedAt = System.currentTimeMillis(); Choreographer.getInstance().removeFrameCallback(cb) }
    fun resume() { if (running) return; if (pausedAt > 0) t0 += System.currentTimeMillis() - pausedAt; running = true; Choreographer.getInstance().postFrameCallback(cb) }
    fun stop() {
        running = false; pausedAt = 0; Choreographer.getInstance().removeFrameCallback(cb)
        for ((v, _) in views) { v.scaleX = 1f; v.scaleY = 1f }
        glow?.alpha = 1f
    }
}
