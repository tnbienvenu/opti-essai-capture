package ci.optimum.transcribe.essai

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Copie un essai dans Téléchargements, sur demande explicite. L'original reste dans l'application. */
object Envoi {
    fun dernier(c: Context): File? = ServiceCapture.racine(c).listFiles().orEmpty()
        .filter { d -> d.isDirectory && d.listFiles().orEmpty().any { it.name.startsWith("capture") && it.name.endsWith(".wav") } }.maxByOrNull { it.name }

    fun copier(c: Context, essai: File): Uri {
        val r = c.contentResolver
        val v = ContentValues().apply {
            put("_display_name", "OPTI-${essai.name}.zip"); put("mime_type", "application/zip")
            put("relative_path", "Download/OPTI Essai"); put("is_pending", 1)
        }
        val uri = r.insert(Uri.parse("content://media/external/downloads"), v) ?: error("Téléchargements inaccessible")
        try {
            ZipOutputStream((r.openOutputStream(uri) ?: error("Écriture refusée")).buffered()).use { z ->
                essai.listFiles().orEmpty().filter { !it.name.startsWith("frag-") && !it.name.endsWith(".part") }.sorted().forEach { f ->
                    z.putNextEntry(ZipEntry("${essai.name}/${f.name}")); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
                }
            }
            r.update(uri, ContentValues().apply { put("is_pending", 0) }, null, null)
            return uri
        } catch (e: Exception) { r.delete(uri, null, null); throw e }
    }
}
