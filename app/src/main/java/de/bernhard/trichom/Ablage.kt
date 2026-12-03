package de.bernhard.trichom

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Liste der Pflanzen und die aktuell gewählte. */
object Pflanzen {
    private const val NAME = "pflanzen"

    fun alle(ctx: Context): List<String> {
        val sp = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        val gespeichert = sp.getString("liste", null)?.let { s ->
            runCatching { JSONArray(s).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrNull()
        }
        if (gespeichert != null) return gespeichert
        // Erststart / Übernahme aus älterer Version
        val alt = (Messungen.alle(ctx).map { it.pflanze } + Einstellungen.pflanze(ctx)).distinct()
        speichere(ctx, alt)
        return alt
    }

    private fun speichere(ctx: Context, l: List<String>) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString("liste", JSONArray(l).toString()).apply()

    fun aktiv(ctx: Context): String {
        val a = Einstellungen.pflanze(ctx)
        val l = alle(ctx)
        return if (a in l || l.isEmpty()) a else l.first()
    }

    fun waehle(ctx: Context, n: String) = Einstellungen.setzePflanze(ctx, n)

    fun neu(ctx: Context, n: String): Boolean {
        val l = alle(ctx)
        if (n.isBlank() || l.any { it.equals(n, true) }) return false
        speichere(ctx, l + n); waehle(ctx, n); return true
    }

    fun umbenennen(ctx: Context, alt: String, neu: String): Boolean {
        val l = alle(ctx)
        if (neu.isBlank() || (l.any { it.equals(neu, true) } && !alt.equals(neu, true))) return false
        speichere(ctx, l.map { if (it == alt) neu else it })
        Messungen.pflanzeUmbenennen(ctx, alt, neu)
        if (Einstellungen.pflanze(ctx) == alt) waehle(ctx, neu)
        return true
    }

    /** Entfernt die Pflanze samt Messungen und Bildern. */
    fun loesche(ctx: Context, n: String) {
        Messungen.alle(ctx).filter { it.pflanze == n }.forEach { Messungen.loesche(ctx, it.id) }
        val rest = alle(ctx) - n
        speichere(ctx, rest.ifEmpty { listOf("Pflanze 1") })
        if (Einstellungen.pflanze(ctx) == n) waehle(ctx, rest.firstOrNull() ?: "Pflanze 1")
    }
}

/**
 * Bilder in öffentlichen Ordnern je Pflanze: Bilder/TrichomScope/<Pflanze>/
 * (in der Galerie als eigenes Album sichtbar).
 */
object Bildablage {
    const val HAUPTORDNER = "TrichomScope"
    private val zeitFmt = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.GERMANY)

    fun ordnerName(pflanze: String) =
        pflanze.trim().replace(Regex("[^\\p{L}\\p{N} _.-]"), "_").ifBlank { "Unbenannt" }

    fun relativerPfad(pflanze: String) = "${Environment.DIRECTORY_PICTURES}/$HAUPTORDNER/${ordnerName(pflanze)}/"

    fun dateiname(art: String, zeit: Long = System.currentTimeMillis()) = "${art}_${zeitFmt.format(Date(zeit))}.jpg"

    /** Legt einen leeren Bildeintrag an (z. B. als Ziel für die Kamera-App). */
    fun neuerEintrag(ctx: Context, pflanze: String, name: String): Uri? {
        return if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, relativerPfad(pflanze))
            }
            ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
        } else {
            val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), ordnerName(pflanze)).apply { mkdirs() }
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.dateien", File(dir, name))
        }
    }

    fun speichere(ctx: Context, pflanze: String, name: String, bmp: Bitmap, qualitaet: Int = 92): Uri? {
        val uri = neuerEintrag(ctx, pflanze, name) ?: return null
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.JPEG, qualitaet, it) }
        }.isSuccess
        if (!ok) { loesche(ctx, uri.toString()); return null }
        return uri
    }

    fun speichereDatei(ctx: Context, pflanze: String, name: String, quelle: File): Uri? {
        val uri = neuerEintrag(ctx, pflanze, name) ?: return null
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(uri)!!.use { aus -> quelle.inputStream().use { it.copyTo(aus) } }
        }.isSuccess
        if (!ok) { loesche(ctx, uri.toString()); return null }
        return uri
    }

    fun loesche(ctx: Context, ort: String) {
        if (ort.isBlank()) return
        runCatching {
            if (ort.startsWith("content:")) ctx.contentResolver.delete(Uri.parse(ort), null, null)
            else File(ort).delete()
        }
    }

    /** Verschiebt ein Bild in den Ordner einer anderen Pflanze (nur eigene Einträge, ab Android 10). */
    fun verschiebe(ctx: Context, ort: String, pflanze: String) {
        if (!ort.startsWith("content:") || Build.VERSION.SDK_INT < 29) return
        runCatching {
            val cv = ContentValues().apply { put(MediaStore.Images.Media.RELATIVE_PATH, relativerPfad(pflanze)) }
            ctx.contentResolver.update(Uri.parse(ort), cv, null, null)
        }
    }

    fun lade(ctx: Context, ort: String, maxKante: Int = 2400): Bitmap? = runCatching {
        fun oeffne() = if (ort.startsWith("content:")) ctx.contentResolver.openInputStream(Uri.parse(ort)) else File(ort).inputStream()
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        oeffne()!!.use { BitmapFactory.decodeStream(it, null, o) }
        var stufe = 1
        while (maxOf(o.outWidth, o.outHeight) / (stufe * 2) >= maxKante) stufe *= 2
        oeffne()!!.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = stufe }) }
    }.getOrNull()

    fun vorschau(ctx: Context, ort: String): Bitmap? = runCatching {
        if (ort.startsWith("content:") && Build.VERSION.SDK_INT >= 29)
            ctx.contentResolver.loadThumbnail(Uri.parse(ort), Size(160, 160), null)
        else lade(ctx, ort, 200)
    }.getOrNull()
}
