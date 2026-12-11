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
 * Bildablage je Pflanze.
 * Mit "Zugriff auf alle Dateien": Eigene Dateien → Interner Speicher → TrichomScope/<Pflanze>/ (normale Dateien,
 * Ort = absoluter Pfad). Ohne diese Berechtigung: Bilder/TrichomScope/<Pflanze>/ über MediaStore (Ort = content://).
 * Alle Funktionen kommen mit beiden Arten von Orten zurecht.
 */
object Bildablage {
    const val HAUPTORDNER = "TrichomScope"
    private val zeitFmt = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.GERMANY)

    fun ordnerName(pflanze: String) =
        pflanze.trim().replace(Regex("[^\\p{L}\\p{N} _.-]"), "_").ifBlank { "Unbenannt" }

    fun relativerPfad(pflanze: String) = "${Environment.DIRECTORY_PICTURES}/$HAUPTORDNER/${ordnerName(pflanze)}/"

    /** eigener Ordner im internen Speicher erlaubt? (Berechtigung "Zugriff auf alle Dateien") */
    fun vollzugriff(): Boolean = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

    /** Basisordner im internen Speicher: /storage/emulated/0/TrichomScope */
    fun basis() = File(Environment.getExternalStorageDirectory(), HAUPTORDNER)
    private fun ordner(pflanze: String) = File(basis(), ordnerName(pflanze)).apply { mkdirs() }

    /** Anzeige des Ablageorts für Texte */
    fun ortText(pflanze: String) =
        if (vollzugriff()) "Eigene Dateien/$HAUPTORDNER/${ordnerName(pflanze)}" else "Bilder/$HAUPTORDNER/${ordnerName(pflanze)}"

    fun dateiname(art: String, zeit: Long = System.currentTimeMillis()) = "${art}_${zeitFmt.format(Date(zeit))}.jpg"

    /**
     * Dateiname mit Pflanze und Phasenwoche, z. B. "Gorilla_BW3_Messung_2026-12-06_07-41-00.jpg"
     * (BW3 = Blüte Woche 3).
     */
    fun dateiname(ctx: Context, pflanze: String, art: String, zeit: Long = System.currentTimeMillis()): String {
        val tag = java.time.Instant.ofEpochMilli(zeit).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val phase = Pflanzen.info(ctx, pflanze)?.phaseAm(tag)?.let { (p, t) -> "_${phasenWoche(p, t)}" } ?: ""
        val name = ordnerName(pflanze).replace(' ', '-')
        return "${name}${phase}_${art}_${zeitFmt.format(Date(zeit))}.jpg"
    }

    /** Ziel zum Schreiben: uri (auch für die Kamera-App) und ort (was gespeichert wird) */
    data class Ziel(val uri: Uri, val ort: String)

    fun neuesZiel(ctx: Context, pflanze: String, name: String): Ziel? {
        if (vollzugriff()) {
            val f = File(ordner(pflanze), name)
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.dateien", f)
            return Ziel(uri, f.absolutePath)
        }
        return if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, relativerPfad(pflanze))
            }
            ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)?.let { Ziel(it, it.toString()) }
        } else {
            val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), ordnerName(pflanze)).apply { mkdirs() }
            val f = File(dir, name)
            Ziel(FileProvider.getUriForFile(ctx, "${ctx.packageName}.dateien", f), f.absolutePath)
        }
    }

    private fun schreibe(ctx: Context, ziel: Ziel, schreiben: (java.io.OutputStream) -> Unit): String? {
        val ok = runCatching {
            if (ziel.ort.startsWith("content:")) ctx.contentResolver.openOutputStream(ziel.uri)!!.use(schreiben)
            else File(ziel.ort).outputStream().use(schreiben)
        }.isSuccess
        if (!ok) { loesche(ctx, ziel.ort); return null }
        bekanntMachen(ctx, ziel.ort)
        return ziel.ort
    }

    /** speichert und liefert den Ort (Pfad oder content://) */
    fun speichere(ctx: Context, pflanze: String, name: String, bmp: Bitmap, qualitaet: Int = 92): String? {
        val z = neuesZiel(ctx, pflanze, name) ?: return null
        return schreibe(ctx, z) { bmp.compress(Bitmap.CompressFormat.JPEG, qualitaet, it) }
    }

    fun speichereDatei(ctx: Context, pflanze: String, name: String, quelle: File): String? {
        val z = neuesZiel(ctx, pflanze, name) ?: return null
        return schreibe(ctx, z) { aus -> quelle.inputStream().use { it.copyTo(aus) } }
    }

    /** neue/geänderte Datei der Galerie bekannt machen */
    /** leere Pflanzenordner entfernen (bleiben z. B. nach dem Umbenennen zurück) */
    fun leereOrdnerEntfernen(): Int {
        if (!vollzugriff()) return 0
        val leer = basis().listFiles()?.filter { it.isDirectory && (it.listFiles()?.isEmpty() ?: false) } ?: return 0
        return leer.count { it.delete() }
    }

    fun bekanntMachen(ctx: Context, ort: String) {
        if (!ort.startsWith("content:")) runCatching { android.media.MediaScannerConnection.scanFile(ctx, arrayOf(ort), arrayOf("image/jpeg"), null) }
    }

    /** vorhandenes Bild (eigener Eintrag oder Datei) mit neuem Inhalt überschreiben */
    fun ueberschreibe(ctx: Context, ort: String, bmp: Bitmap, qualitaet: Int = 90): Boolean = runCatching {
        if (ort.startsWith("content:")) ctx.contentResolver.openOutputStream(Uri.parse(ort), "wt")!!.use { bmp.compress(Bitmap.CompressFormat.JPEG, qualitaet, it) }
        else { File(ort).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, qualitaet, it) }; bekanntMachen(ctx, ort) }
        true
    }.getOrDefault(false)

    fun loesche(ctx: Context, ort: String) {
        if (ort.isBlank()) return
        runCatching {
            if (ort.startsWith("content:")) ctx.contentResolver.delete(Uri.parse(ort), null, null)
            else { File(ort).delete(); bekanntMachen(ctx, ort) }
        }
    }

    /** Bild in den Ordner einer anderen Pflanze verschieben; liefert den neuen Ort */
    fun verschiebe(ctx: Context, ort: String, pflanze: String): String {
        if (ort.isBlank()) return ort
        if (ort.startsWith("content:")) {
            if (Build.VERSION.SDK_INT >= 29) runCatching {
                val cv = ContentValues().apply { put(MediaStore.Images.Media.RELATIVE_PATH, relativerPfad(pflanze)) }
                ctx.contentResolver.update(Uri.parse(ort), cv, null, null)
            }
            return ort
        }
        val alt = File(ort)
        if (!alt.exists() || !alt.absolutePath.startsWith(basis().absolutePath)) return ort
        val neu = File(ordner(pflanze), alt.name)
        if (neu.absolutePath == alt.absolutePath) return ort
        val ok = alt.renameTo(neu) || runCatching { alt.copyTo(neu, overwrite = true); alt.delete() }.isSuccess
        if (!ok) return ort
        bekanntMachen(ctx, alt.absolutePath); bekanntMachen(ctx, neu.absolutePath)
        return neu.absolutePath
    }

    /** Bild aus der Galerie-Ablage (content://) in den eigenen Ordner umziehen; liefert den neuen Ort */
    /** Bild liegt nur im App-Speicher (alte Versionen) – im Dateimanager unsichtbar */
    fun istIntern(ctx: Context, ort: String): Boolean {
        if (ort.isBlank() || ort.startsWith("content:")) return false
        val privat = listOfNotNull(ctx.filesDir.absolutePath, ctx.getExternalFilesDir(null)?.parentFile?.absolutePath)
        return privat.any { ort.startsWith(it) }
    }

    /** muss umgezogen werden, damit es im Ordner TrichomScope sichtbar ist */
    fun istAlt(ctx: Context, ort: String) =
        istIntern(ctx, ort) && File(ort).exists() || (ort.startsWith("content:") && vollzugriff())

    fun umziehen(ctx: Context, ort: String, pflanze: String): String {
        if (istIntern(ctx, ort)) {
            val quelle = File(ort)
            if (!quelle.exists()) return ort
            val neu = speichereDatei(ctx, pflanze, quelle.name, quelle) ?: return ort
            quelle.delete()
            return neu
        }
        if (!ort.startsWith("content:") || !vollzugriff()) return ort
        val uri = Uri.parse(ort)
        val name = runCatching {
            ctx.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "Bild_${System.currentTimeMillis()}.jpg"
        var ziel = File(ordner(pflanze), name)
        if (ziel.exists()) ziel = File(ordner(pflanze), name.removeSuffix(".jpg") + "_" + System.currentTimeMillis() % 10000 + ".jpg")
        val ok = runCatching {
            ctx.contentResolver.openInputStream(uri)!!.use { ein -> ziel.outputStream().use { ein.copyTo(it) } }
        }.isSuccess
        if (!ok) return ort
        bekanntMachen(ctx, ziel.absolutePath)
        runCatching { ctx.contentResolver.delete(uri, null, null) }
        return ziel.absolutePath
    }

    fun lade(ctx: Context, ort: String, maxKante: Int = 2400): Bitmap? = runCatching {
        fun oeffne() = if (ort.startsWith("content:")) ctx.contentResolver.openInputStream(Uri.parse(ort)) else File(ort).inputStream()
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        oeffne()!!.use { BitmapFactory.decodeStream(it, null, o) }
        var stufe = 1
        while (maxOf(o.outWidth, o.outHeight) / (stufe * 2) >= maxKante) stufe *= 2
        val b = oeffne()!!.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = stufe }) }
        // Drehung aus den Kameradaten (EXIF) berücksichtigen – sonst liegen Hochkant-Fotos quer
        val grad = runCatching {
            oeffne()!!.use { e ->
                when (android.media.ExifInterface(e).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            }
        }.getOrDefault(0)
        if (grad == 0 || b == null) b else {
            val m = android.graphics.Matrix().apply { postRotate(grad.toFloat()) }
            Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it != b) b.recycle() }
        }
    }.getOrNull()

    fun vorschau(ctx: Context, ort: String): Bitmap? = runCatching {
        if (ort.startsWith("content:") && Build.VERSION.SDK_INT >= 29)
            ctx.contentResolver.loadThumbnail(Uri.parse(ort), Size(160, 160), null)
        else lade(ctx, ort, 200)
    }.getOrNull()
}
