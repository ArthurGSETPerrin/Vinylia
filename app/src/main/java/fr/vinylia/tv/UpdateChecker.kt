package fr.vinylia.tv

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executor

/**
 * Mise a jour depuis la TV : derniere release GitHub (api.github.com, sans auth), asset
 * `vinylia-tv.apk`, comparee numeriquement a BuildConfig.VERSION_NAME. Verifie au plus une
 * fois toutes les 6 h (horodatage en SharedPreferences). Tout le reseau sur l'executor,
 * tous les callbacks sur le thread principal.
 */
class UpdateChecker(private val ctx: Context, private val io: Executor, private val main: Handler, private val prefs: SharedPreferences) {

    class Release(val version: String, val url: String, val size: Long)

    @Volatile private var checking = false
    @Volatile var downloading = false
        private set
    var latest: Release? = null
        private set

    /** Verifie si besoin (6 h) ; `cb(release)` avec null quand rien de plus recent n'est disponible. */
    fun check(force: Boolean = false, cb: (Release?) -> Unit) {
        val last = prefs.getLong(KEY_CHECKED, 0L)
        if (!force && System.currentTimeMillis() - last < SIX_H) { cb(latest); return }
        if (checking) return
        checking = true
        io.execute {
            val r = fetchLatest()
            main.post {
                checking = false
                prefs.edit().putLong(KEY_CHECKED, System.currentTimeMillis()).apply()
                latest = if (r != null && isNewer(r.version, BuildConfig.VERSION_NAME)) r else null
                cb(latest)
            }
        }
    }

    private fun fetchLatest(): Release? {
        val body = try {
            (URL(API).openConnection() as HttpURLConnection).run {
                connectTimeout = 8_000; readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "vinylia-tv")
                if (responseCode != 200) { disconnect(); return null }
                inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            }
        } catch (_: Exception) { return null }
        return try {
            val o = JSONObject(body)
            val tag = o.str("tag_name").removePrefix("v").trim()
            val assets = o.optJSONArray("assets")
            var url = ""; var size = 0L
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                if (a.str("name") == ASSET) { url = a.str("browser_download_url"); size = a.optLong("size", 0L); break }
            }
            if (tag.isBlank() || url.isBlank()) null else Release(tag, url, size)
        } catch (_: Exception) { null }
    }

    /**
     * Telecharge l'APK dans cacheDir/updates/vinylia-tv.apk. `onProgress` en % (0..100),
     * `onDone(file)` avec null en cas d'echec (taille differente de l'asset incluse).
     */
    fun download(r: Release, onProgress: (Int) -> Unit, onDone: (File?) -> Unit) {
        if (downloading) return
        downloading = true
        io.execute {
            val dir = File(ctx.cacheDir, ApkProvider.DIR)
            val out = File(dir, ASSET)
            val ok = try {
                dir.mkdirs()
                if (out.exists()) out.delete()
                val c = URL(r.url).openConnection() as HttpURLConnection
                c.connectTimeout = 8_000; c.readTimeout = 30_000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "vinylia-tv")
                if (c.responseCode != 200) throw IllegalStateException("HTTP " + c.responseCode)
                val total = if (r.size > 0) r.size else c.contentLength.toLong()
                var done = 0L; var lastPct = -1
                c.inputStream.use { input ->
                    out.outputStream().use { fo ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            fo.write(buf, 0, n); done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) { lastPct = pct; main.post { onProgress(pct) } }
                            }
                        }
                    }
                }
                r.size <= 0L || out.length() == r.size
            } catch (_: Exception) { false }
            if (!ok) try { out.delete() } catch (_: Exception) {}
            main.post { downloading = false; onDone(if (ok) out else null) }
        }
    }

    /** Lance l'installeur systeme ; false si l'activite n'a pu etre demarree. */
    fun install(file: File): Boolean = try {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(ApkProvider.uriFor(file.name), ApkProvider.MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        true
    } catch (_: Exception) { false }

    fun canInstall(): Boolean = try { ctx.packageManager.canRequestPackageInstalls() } catch (_: Exception) { false }

    /** Ouvre le reglage « Installer des applis inconnues » pour Vinylia (une fois, sur la TV). */
    fun openInstallPermission(): Boolean = try {
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) { false }

    companion object {
        private const val API = "https://api.github.com/repos/ArthurGSETPerrin/Vinylia/releases/latest"
        private const val ASSET = "vinylia-tv.apk"
        private const val KEY_CHECKED = "update_checked_at"
        private const val SIX_H = 6 * 3600_000L

        /** "0.3.5" > "0.3.4" ; comparaison numerique segment par segment (segments manquants = 0). */
        fun isNewer(candidate: String, current: String): Boolean {
            val a = candidate.removePrefix("v").split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val b = current.removePrefix("v").split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }
}
