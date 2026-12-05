package fr.vinylia.tv

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Mini FileProvider sans androidx : sert les APK telecharges dans `cacheDir/updates/`
 * a l'installeur du systeme via content://fr.vinylia.tv.apk/<fichier>.
 * Non exporte ; l'acces passe par FLAG_GRANT_READ_URI_PERMISSION sur l'intent d'installation.
 */
class ApkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun fileFor(uri: Uri): File? {
        val ctx = context ?: return null
        val name = uri.lastPathSegment ?: return null
        if (name.isBlank() || name.contains('/') || name.contains("..")) return null
        val dir = File(ctx.cacheDir, DIR)
        val f = File(dir, name)
        // Le fichier doit rester dans le dossier des mises a jour.
        if (!f.canonicalPath.startsWith(dir.canonicalPath + File.separator)) return null
        return f
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = fileFor(uri)
        if (f == null || !f.isFile) throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = MIME

    /** L'installeur interroge le nom et la taille (OpenableColumns). */
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? {
        val f = fileFor(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols, 1)
        val row = ArrayList<Any?>(cols.size)
        for (col in cols) row.add(when (col) {
            OpenableColumns.DISPLAY_NAME -> f.name
            OpenableColumns.SIZE -> f.length()
            else -> null
        })
        c.addRow(row)
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    companion object {
        const val AUTHORITY = "fr.vinylia.tv.apk"
        const val DIR = "updates"
        const val MIME = "application/vnd.android.package-archive"
        fun uriFor(name: String): Uri = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(name).build()
    }
}
