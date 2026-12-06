package de.bernhard.trichom

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File

/** Erkennung eines Bildes (alle Köpfe) als JSON-Datei – Grundlage fürs spätere Nachbearbeiten. */
object ErgebnisDatei {
    private fun ordner(ctx: Context) = File(ctx.filesDir, "ergebnisse").apply { mkdirs() }

    fun pfad(ctx: Context, messungId: Long, index: Int) = File(ordner(ctx), "${messungId}_$index.json").absolutePath

    fun speichere(pfad: String, e: Ergebnis) {
        val a = JSONArray()
        for (k in e.koepfe) a.put(JSONObject().apply {
            put("x", k.x.toDouble()); put("y", k.y.toDouble()); put("r", k.r.toDouble())
            put("k", k.klasse.name); put("ign", k.ignoriert)
            put("f", JSONArray(k.merkmale().map { it.toDouble() }))
        })
        File(pfad).writeText(JSONObject().put("b", e.bildBreite).put("h", e.bildHoehe)
            .put("scharf", e.scharfAnteil.toDouble()).put("koepfe", a).toString())
    }

    /** lädt die Erkennung; skaliert die Koordinaten, falls das Bild in anderer Größe geladen wurde */
    fun lade(pfad: String?, breite: Int = 0, hoehe: Int = 0): Ergebnis? {
        if (pfad.isNullOrBlank()) return null
        val f = File(pfad); if (!f.exists()) return null
        return runCatching {
            val o = JSONObject(f.readText())
            val b = o.getInt("b"); val h = o.getInt("h")
            val s = if (breite > 0 && b > 0) breite.toFloat() / b else 1f
            val a = o.getJSONArray("koepfe")
            val koepfe = (0 until a.length()).map { i ->
                val k = a.getJSONObject(i); val m = k.getJSONArray("f")
                val fm = FloatArray(m.length()) { m.getDouble(it).toFloat() }
                Kopf(k.getDouble("x").toFloat() * s, k.getDouble("y").toFloat() * s, k.getDouble("r").toFloat() * s,
                    Klasse.valueOf(k.getString("k")), fm[0], fm[1], fm[2], fm[3], fm[4], fm[5], fm[6], k.optBoolean("ign"))
            }
            Ergebnis(koepfe, if (breite > 0) breite else b, if (hoehe > 0) hoehe else h,
                o.optDouble("scharf", 1.0).toFloat(), null, 0, 0)
        }.getOrNull()
    }

    fun loesche(pfad: String) { runCatching { File(pfad).delete() } }
}

/** Nachbearbeiten einer gespeicherten Messung (Einzelbild, Auto-Serie, Papier-Messung). */
object MessungBearbeiten {

    fun istPapier(m: Messung) = m.notiz.startsWith("Papier")

    fun parameter(ctx: Context, m: Messung) =
        Einstellungen.lade(ctx).let { if (istPapier(m)) it.copy(schaerfeFilter = false) else it }

    /** Bild zum Bearbeiten: Original, sonst (ältere Einträge) das markierte */
    fun quelle(m: Messung, i: Int): String = m.bildPaare().getOrNull(i)?.let { (mk, orig) -> orig.ifBlank { mk } } ?: ""

    /** Erkennung eines Bildes: gespeichert oder neu erkannt */
    fun ergebnis(ctx: Context, m: Messung, i: Int, bmp: Bitmap): Ergebnis? {
        ErgebnisDatei.lade(m.ergebnisse.getOrNull(i), bmp.width, bmp.height)?.let { return it }
        val rgba = Mat(); Utils.bitmapToMat(bmp, rgba)
        val rgb = Mat(); Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB); rgba.release()
        val e = runCatching { Detector.analysiere(rgb, parameter(ctx, m), mitMaske = false) }.getOrNull()
        rgb.release()
        return e
    }

    /**
     * Entfernt Bild i aus einer Messung (Bilddateien und Erkennung werden gelöscht) und rechnet die Gesamtwerte
     * aus den übrigen Bildern neu. Ist es das letzte Bild, wird die ganze Messung gelöscht (Rückgabe null).
     */
    fun entferneBild(ctx: Context, id: Long, i: Int): Messung? {
        val m = Messungen.alle(ctx).firstOrNull { it.id == id } ?: return null
        val paare = m.bildPaare()
        if (paare.size <= 1) { Messungen.loesche(ctx, id); return null }
        val (mk, orig) = paare[i]
        Bildablage.loesche(ctx, mk); Bildablage.loesche(ctx, orig)
        m.ergebnisse.getOrNull(i)?.let { ErgebnisDatei.loesche(it) }
        val restPaare = paare.filterIndexed { j, _ -> j != i }
        val restErg = paare.indices.filter { it != i }.map { j -> m.ergebnisse.getOrNull(j) ?: "" }
        // fehlende Erkennungen nachholen, damit die Summen stimmen
        val pfade = restErg.mapIndexed { j, p ->
            p.ifBlank { ErgebnisDatei.pfad(ctx, id, 100 + j) }.also { pf ->
                if (ErgebnisDatei.lade(pf) == null) {
                    val q = restPaare[j].second.ifBlank { restPaare[j].first }
                    Bildablage.lade(ctx, q)?.let { b -> ergebnis(ctx, m, -1, b)?.let { ErgebnisDatei.speichere(pf, it) } }
                }
            }
        }
        val alle = pfade.mapNotNull { ErgebnisDatei.lade(it) }
        val n = alle.sumOf { it.n }
        var flaeche = 0f; var ohne = alle.isEmpty()
        for (x in alle) { val f = Massstab.flaeche(x, Massstab.wirksam(ctx, x).mmBreite); if (f == null) ohne = true else flaeche += f }
        val neu = m.copy(
            bild = restPaare[0].first, original = restPaare[0].second,
            weitere = restPaare.drop(1).flatMap { listOf(it.first, it.second) },
            ergebnisse = pfade,
            n = n, klar = alle.sumOf { it.anzahl(Klasse.KLAR) }, milchig = alle.sumOf { it.anzahl(Klasse.MILCHIG) },
            bernstein = alle.sumOf { it.anzahl(Klasse.BERNSTEIN) },
            dichte = if (!ohne && flaeche > 0f) n / flaeche else -1f, flaecheMm2 = if (!ohne) flaeche else -1f,
        )
        Messungen.aendere(ctx, neu)
        return neu
    }

    /**
     * Speichert die bearbeitete Erkennung von Bild i, erneuert das markierte Bild und
     * rechnet die Gesamtwerte der Messung aus allen Bildern neu. Läuft im Hintergrund.
     */
    fun speichere(ctx: Context, id: Long, i: Int, e: Ergebnis, quelleBmp: Bitmap): Messung? {
        val m = Messungen.alle(ctx).firstOrNull { it.id == id } ?: return null
        val paare = m.bildPaare()
        val pfade = MutableList(paare.size) { j -> m.ergebnisse.getOrNull(j)?.takeIf { it.isNotBlank() } ?: ErgebnisDatei.pfad(ctx, id, j) }
        ErgebnisDatei.speichere(pfade[i], e)
        // markiertes Bild im Pflanzenordner ersetzen
        val markiert = Zeichnen.markiert(quelleBmp, e)
        Bildablage.ueberschreibe(ctx, paare[i].first, markiert)
        markiert.recycle()

        // alle Bilder zusammenrechnen (fehlende Erkennungen einmalig nachholen)
        val alle = paare.indices.map { j ->
            if (j == i) e else ErgebnisDatei.lade(pfade[j]) ?: run {
                val b = Bildablage.lade(ctx, quelle(m, j)) ?: return@run null
                ergebnis(ctx, m, j, b)?.also { ErgebnisDatei.speichere(pfade[j], it) }
            }
        }.filterNotNull()
        val n = alle.sumOf { it.n }
        var flaeche = 0f; var ohne = false
        for (x in alle) { val f = Massstab.flaeche(x, Massstab.wirksam(ctx, x).mmBreite); if (f == null) ohne = true else flaeche += f }
        val neu = m.copy(
            n = n, klar = alle.sumOf { it.anzahl(Klasse.KLAR) }, milchig = alle.sumOf { it.anzahl(Klasse.MILCHIG) },
            bernstein = alle.sumOf { it.anzahl(Klasse.BERNSTEIN) },
            dichte = if (!ohne && flaeche > 0f) n / flaeche else -1f, flaecheMm2 = if (!ohne) flaeche else -1f,
            ergebnisse = pfade,
        )
        Messungen.aendere(ctx, neu)
        return neu
    }
}
