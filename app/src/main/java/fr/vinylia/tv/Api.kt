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
class Album(val id: String, val artist: String, val title: String, val year: String, val cover: String, val nfacts: Int = 0)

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
                o.str("oyear").ifBlank { o.str("year") }, o.str("cover"), o.optInt("nfacts", 0)))
        }
        out.sortWith(compareBy<Album>({ it.artist.lowercase() }, { it.title.lowercase() }))
        return out
    }

    /** Anecdotes d'un album (GET /api/facts?id=) : null si le serveur ne repond pas. */
    fun facts(server: String, id: String): List<String>? {
        val body = get(server.trimEnd('/') + "/api/facts?id=" + URLEncoder.encode(id, "UTF-8")) ?: return null
        val arr = try { JSONObject(body).optJSONArray("facts") } catch (_: Exception) { null } ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) { val f = arr.optString(i); if (f.isNotBlank()) out.add(f) }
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
 * Historique local des ecoutes (SharedPreferences "vinylia", cle "history") : journal JSON de
 * {id, title, artist, cover, ts}, plus recent en premier, 400 entrees max, TOUTES les ecoutes
 * (un meme album re-pose dans le quart d'heure ne compte qu'une fois).
 */
class HistoryStore(private val prefs: SharedPreferences) {

    class Stats(val total: Int, val albums: Int, val topArtist: String, val topArtistCount: Int, val week: Int, val streak: Int)

    /** Journal brut, plus recent en premier. */
    fun list(limit: Int = MAX): List<Played> {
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

    /** Les `n` derniers albums distincts (derniere ecoute de chacun), plus recent en premier. */
    fun recentAlbums(n: Int): List<Played> {
        val seen = HashSet<String>()
        val out = ArrayList<Played>(n)
        for (p in list()) { if (seen.add(p.id)) { out.add(p); if (out.size >= n) break } }
        return out
    }

    fun count(id: String): Int = list().count { it.id == id }

    fun stats(): Stats {
        val all = list()
        val byArtist = HashMap<String, Int>()
        for (p in all) if (p.artist.isNotBlank()) byArtist[p.artist] = (byArtist[p.artist] ?: 0) + 1
        val top = byArtist.maxByOrNull { it.value }
        val now = System.currentTimeMillis()
        val week = all.count { now - it.ts < 7 * 24 * 3600_000L }
        // Serie : jours consecutifs avec au moins une ecoute, en remontant depuis aujourd'hui (ou hier).
        val days = HashSet<Long>()
        for (p in all) if (p.ts > 0) days.add(dayIndex(p.ts))
        var d = dayIndex(now)
        if (!days.contains(d)) d -= 1
        var streak = 0
        while (days.contains(d)) { streak++; d -= 1 }
        return Stats(all.size, all.map { it.id }.toSet().size, top?.key ?: "", top?.value ?: 0, week, streak)
    }

    fun add(p: Played) {
        val cur = list()
        val last = cur.firstOrNull()
        val arr = JSONArray()
        if (last != null && last.id == p.id && p.ts - last.ts < REPLAY_MS) {
            // Meme album re-pose dans le quart d'heure : on rafraichit l'horodatage sans compter une ecoute.
            arr.put(toJson(p))
            for (r in cur.drop(1)) arr.put(toJson(r))
        } else {
            arr.put(toJson(p))
            for (r in cur.take(MAX - 1)) arr.put(toJson(r))
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private fun toJson(p: Played) = JSONObject()
        .put("id", p.id).put("title", p.title).put("artist", p.artist).put("cover", p.cover).put("ts", p.ts)

    private fun dayIndex(ts: Long): Long {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = ts }
        return (ts + c.get(java.util.Calendar.ZONE_OFFSET) + c.get(java.util.Calendar.DST_OFFSET)) / (24 * 3600_000L)
    }

    private companion object {
        const val KEY = "history"
        const val MAX = 400
        const val REPLAY_MS = 15 * 60_000L
    }
}
