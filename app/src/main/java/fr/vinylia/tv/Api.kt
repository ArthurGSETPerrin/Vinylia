package fr.vinylia.tv

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** optString qui renvoie "" (et non "null") pour une valeur JSON null ou absente. */
internal fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key)

/** Un album de la collection (GET /api/albums). */
class Album(val id: String, val artist: String, val title: String, val year: String, val cover: String)

/** Une ecoute (historique local ou GET /api/history). `ts` en millisecondes. */
class Played(val id: String, val title: String, val artist: String, val cover: String, val ts: Long)

/** Appels HTTP vers le serveur Vinylia (a executer sur l'executor, jamais sur le thread principal). */
object Api {

    private fun get(url: String): String? = try {
        (URL(url).openConnection() as HttpURLConnection).run {
            connectTimeout = 8_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            if (responseCode != 200) { disconnect(); return null }
            inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        }
    } catch (_: Exception) { null }

    /** La collection, triee par artiste puis titre ; null si le serveur ne repond pas. */
    fun albums(server: String): List<Album>? {
        val body = get(server.trimEnd('/') + "/api/albums") ?: return null
        val arr = try { JSONArray(body) } catch (_: Exception) { return null }
        val out = ArrayList<Album>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.str("id")
            if (id.isBlank()) continue
            out.add(Album(id, o.str("artist"), o.str("title"),
                o.str("oyear").ifBlank { o.str("year") }, o.str("cover")))
        }
        out.sortWith(compareBy<Album>({ it.artist.lowercase() }, { it.title.lowercase() }))
        return out
    }

    /** Historique cote serveur (optionnel) : null si absent / non 200 / illisible. */
    fun history(server: String, limit: Int): List<Played>? {
        val body = get(server.trimEnd('/') + "/api/history?limit=" + limit) ?: return null
        val arr = try { JSONArray(body) } catch (_: Exception) { return null }
        val out = ArrayList<Played>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.str("id")
            if (id.isBlank()) continue
            out.add(Played(id, o.str("title"), o.str("artist"), o.str("cover"), normTs(o.optLong("ts", 0L))))
        }
        return out
    }

    /** Demande au serveur de diffuser cet album sur /events (l'ecran now-playing suit par SSE). */
    fun show(server: String, id: String) {
        try {
            (URL(server.trimEnd('/') + "/show?id=" + URLEncoder.encode(id, "UTF-8")).openConnection() as HttpURLConnection).run {
                connectTimeout = 8_000; readTimeout = 15_000
                responseCode
                disconnect()
            }
        } catch (_: Exception) {}
    }

    /** Retour a l ecran d attente cote serveur (POST /api/stop) : le serveur diffuse "idle" sur /events. */
    fun stop(server: String) {
        try {
            (URL(server.trimEnd('/') + "/api/stop").openConnection() as HttpURLConnection).run {
                requestMethod = "POST"; connectTimeout = 8_000; readTimeout = 15_000
                responseCode
                disconnect()
            }
        } catch (_: Exception) {}
    }

    /** Les horodatages en secondes (< 1e12) sont ramenes en millisecondes. */
    fun normTs(ts: Long): Long = if (ts in 1..999_999_999_999L) ts * 1000 else ts
}

/**
 * Historique local des ecoutes (SharedPreferences "vinylia", cle "history") :
 * tableau JSON de {id, title, artist, cover, ts}, plus recent en premier, 30 max, deduplique par id.
 */
class HistoryStore(private val prefs: SharedPreferences) {

    fun list(limit: Int = 30): List<Played> {
        val arr = try { JSONArray(prefs.getString(KEY, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val out = ArrayList<Played>(minOf(limit, arr.length()))
        for (i in 0 until arr.length()) {
            if (out.size >= limit) break
            val o = arr.optJSONObject(i) ?: continue
            val id = o.str("id")
            if (id.isBlank()) continue
            out.add(Played(id, o.str("title"), o.str("artist"), o.str("cover"), Api.normTs(o.optLong("ts", 0L))))
        }
        return out
    }

    fun add(p: Played) {
        val rest = list(MAX).filter { it.id != p.id }.take(MAX - 1)
        val arr = JSONArray()
        arr.put(toJson(p))
        for (r in rest) arr.put(toJson(r))
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private fun toJson(p: Played) = JSONObject()
        .put("id", p.id).put("title", p.title).put("artist", p.artist).put("cover", p.cover).put("ts", p.ts)

    private companion object {
        const val KEY = "history"
        const val MAX = 30
    }
}
