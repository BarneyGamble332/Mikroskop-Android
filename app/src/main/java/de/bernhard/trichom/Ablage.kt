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

    /**
     * Dateiname mit Pflanze und Phase, z. B. "Gorilla_BW3-T17_Messung_2026-12-06_07-41-00.jpg"
     * (BW3 = Blüte Woche 3, T17 = Tag 17 der Phase).
     */
    fun dateiname(ctx: Context, pflanze: String, art: String, zeit: Long = System.currentTimeMillis()): String {
        val tag = java.time.Instant.ofEpochMilli(zeit).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val phase = Pflanzen.info(ctx, pflanze)?.phaseAm(tag)?.let { (p, t) -> "_${phasenWoche(p, t)}-T$t" } ?: ""
        val name = ordnerName(pflanze).replace(' ', '-')
        return "${name}${phase}_${art}_${zeitFmt.format(Date(zeit))}.jpg"
    }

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

    /** vorhandenes Bild (eigener Eintrag oder Datei) mit neuem Inhalt überschreiben */
    fun ueberschreibe(ctx: Context, ort: String, bmp: Bitmap, qualitaet: Int = 90): Boolean = runCatching {
        if (ort.startsWith("content:")) ctx.contentResolver.openOutputStream(Uri.parse(ort), "wt")!!.use { bmp.compress(Bitmap.CompressFormat.JPEG, qualitaet, it) }
        else File(ort).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, qualitaet, it) }
        true
    }.getOrDefault(false)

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
