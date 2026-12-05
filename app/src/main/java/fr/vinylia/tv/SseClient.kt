package fr.vinylia.tv

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Client Server-Sent Events minimal (meme flux /events que la page web).
 * - reconnexion automatique avec un petit backoff ;
 * - chien de garde : si rien n'arrive (meme pas le "ping" du serveur toutes
 *   les 15 s) pendant 45 s, on coupe et on relance -> indispensable quand la TV
 *   met son Wi-Fi en veille.
 * Les callbacks sont livres sur le thread principal.
 */
class SseClient(
    private val urlProvider: () -> String,
    private val onEvent: (JSONObject) -> Unit,
    private val onStatus: (connected: Boolean) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var conn: HttpURLConnection? = null
    private var thread: Thread? = null
    private var generation = 0
    private val watchdog = Runnable { restart() }

    fun start() {
        if (running) return
        running = true
        connect()
    }

    fun stop() {
        running = false
        main.removeCallbacks(watchdog)
        closeConn()
    }

    /** Coupe la connexion courante ; la boucle se relance d'elle-meme. */
    fun restart() {
        closeConn()
    }

    private fun arm() {
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, 45_000)
    }

    private fun closeConn() {
        try { conn?.disconnect() } catch (_: Exception) {}
        conn = null
    }

    private fun connect() {
        val gen = ++generation
        thread = Thread {
            var delay = 2_000L
            while (running && gen == generation) {
                var ok = false
                try {
                    val c = (URL(urlProvider().trimEnd('/') + "/events").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8_000
                        readTimeout = 60_000
                        setRequestProperty("Accept", "text/event-stream")
                        setRequestProperty("Cache-Control", "no-cache")
                    }
                    conn = c
                    c.connect()
                    if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
                    ok = true
                    delay = 2_000L
                    main.post { onStatus(true); arm() }

                    val reader = BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8))
                    val data = StringBuilder()
                    while (running && gen == generation) {
                        val line = reader.readLine() ?: break
                        when {
                            line.startsWith("data:") -> data.append(line.substring(5).trim())
                            line.isEmpty() -> {
                                if (data.isNotEmpty()) {
                                    val payload = data.toString()
                                    data.setLength(0)
                                    try {
                                        val obj = JSONObject(payload)
                                        main.post { arm(); onEvent(obj) }
                                    } catch (_: Exception) { /* ligne non JSON : ignoree */ }
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // reseau coupe, serveur arrete, adresse fausse : on retente
                } finally {
                    closeConn()
                }
                if (!running || gen != generation) break
                main.post { onStatus(false) }
                try { Thread.sleep(delay) } catch (_: InterruptedException) { break }
                if (!ok) delay = (delay * 2).coerceAtMost(15_000L)
            }
        }.apply { isDaemon = true; start() }
    }
}
