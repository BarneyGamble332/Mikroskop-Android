package de.bernhard.trichom

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Am PC bearbeitete Erkennungen (Kreise umgestuft, nachgetragen, entfernt, Größe geändert) übernehmen.
 * Vorher wird die alte Fassung gesichert; die letzte Übernahme lässt sich rückgängig machen.
 */
object PcUebernahme {
    private const val PREFS = "pcabgleich"

    data class Aenderung(
        val messung: Long, val index: Int, val basis: String, val json: JSONObject, val text: String,
        var konflikt: Boolean = false, var gueltig: Boolean = true, var beschreibung: String = "",
    )

    private fun sicherungsOrdner(ctx: Context) = File(File(ctx.filesDir, "pc"), "sicherung").apply { mkdirs() }

    fun hashVon(pfad: String?): String {
        val f = pfad?.takeIf { it.isNotBlank() }?.let { File(it) } ?: return ""
        return if (f.exists()) PcAbgleich.hex(PcAbgleich.sha256(f.readBytes())) else ""
    }

    fun lies(j: JSONObject): List<Aenderung> {
        val a = j.optJSONArray("aenderungen") ?: return emptyList()
        return (0 until minOf(a.length(), 500)).mapNotNull { i ->
            runCatching {
                val o = a.getJSONObject(i)
                Aenderung(o.getLong("messung"), o.getInt("index"), o.optString("basis"), o.getJSONObject("ergebnis"), o.optString("zusammenfassung"))
            }.getOrNull()
        }
    }

    /** prüft Gültigkeit und ob die Messung inzwischen am Handy geändert wurde */
    fun pruefe(ctx: Context, l: List<Aenderung>) {
        val alle = Messungen.alle(ctx).associateBy { it.id }
        val fmt = SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY)
        val kz = Pflanzen.kuerzel(Pflanzen.infos(ctx))
        for (a in l) {
            val m = alle[a.messung]
            val pfad = m?.ergebnisse?.getOrNull(a.index)
            a.gueltig = m != null && a.index in m.bildPaare().indices && !pfad.isNullOrBlank() &&
                runCatching { a.json.getJSONArray("koepfe"); a.json.getInt("b"); a.json.getInt("h") }.isSuccess
            a.konflikt = a.gueltig && hashVon(pfad) != a.basis
            a.beschreibung = if (m == null) "unbekannte Messung" else
                "${fmt.format(Date(m.zeit))} ${kz[m.pflanze] ?: m.pflanze}, Bild ${a.index + 1}: ${a.text.ifBlank { "geändert" }}" +
                    (if (a.konflikt) " ⚠ am Handy inzwischen geändert" else "") + (if (!a.gueltig) " (ungültig)" else "")
        }
    }

    /** eine Änderung übernehmen; true = erfolgreich */
    fun anwenden(ctx: Context, a: Aenderung, stapel: JSONArray): Boolean {
        val m = Messungen.alle(ctx).firstOrNull { it.id == a.messung } ?: return false
        val altPfad = m.ergebnisse.getOrNull(a.index)?.takeIf { it.isNotBlank() && File(it).exists() } ?: return false
        val bmp = Bildablage.lade(ctx, MessungBearbeiten.quelle(m, a.index)) ?: return false
        try {
            // alte Fassung sichern
            val sich = File(sicherungsOrdner(ctx), "${m.id}_${a.index}_${System.currentTimeMillis()}.json")
            File(altPfad).copyTo(sich, overwrite = true)
            // PC-Fassung laden (Koordinaten auf die Bildgröße umrechnen)
            val tmp = File(ctx.cacheDir, "pc_ergebnis_${a.messung}_${a.index}.json")
            tmp.writeText(a.json.toString())
            var e = ErgebnisDatei.lade(tmp.absolutePath, bmp.width, bmp.height) ?: return false
            tmp.delete()
            val koepfe = a.json.getJSONArray("koepfe")
            val messen = (0 until koepfe.length()).filter { koepfe.getJSONObject(it).optBoolean("messen") }
            if (messen.isNotEmpty()) {
                val rgba = Mat(); Utils.bitmapToMat(bmp, rgba)
                val rgb = Mat(); Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB); rgba.release()
                val p = MessungBearbeiten.parameter(ctx, m)
                val l = e.koepfe.toMutableList()
                for (i in messen) if (i < l.size) {
                    val k = l[i]
                    Detector.kopfAn(rgb, k.x, k.y, k.r, p)?.let { l[i] = it.copy(klasse = k.klasse, ignoriert = k.ignoriert) }
                }
                rgb.release()
                e = e.copy(koepfe = l)
            }
            // am PC umgestufte Köpfe als Lernbeispiele
            val lern = (0 until koepfe.length()).filter { koepfe.getJSONObject(it).optBoolean("kor") }
                .mapNotNull { e.koepfe.getOrNull(it)?.takeIf { k -> !k.ignoriert }?.let { k -> k to k.klasse } }
            Lernen.merke(ctx, lern)
            MessungBearbeiten.speichere(ctx, m.id, a.index, e, bmp) ?: return false
            stapel.put(JSONObject().put("messung", m.id).put("index", a.index).put("sicherung", sich.absolutePath))
            return true
        } finally {
            bmp.recycle()
        }
    }

    fun merkeStapel(ctx: Context, stapel: JSONArray) {
        if (stapel.length() > 0) ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("letzteUebernahme", stapel.toString()).putLong("letzteUebernahmeZeit", System.currentTimeMillis()).apply()
    }

    fun letzteUebernahme(ctx: Context): Pair<Int, Long>? {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val s = sp.getString("letzteUebernahme", null) ?: return null
        val n = runCatching { JSONArray(s).length() }.getOrDefault(0)
        return if (n == 0) null else n to sp.getLong("letzteUebernahmeZeit", 0L)
    }

    /** letzte Übernahme vom PC zurücknehmen (gesicherte Fassungen wieder einsetzen); liefert Anzahl */
    fun rueckgaengig(ctx: Context): Int {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val a = runCatching { JSONArray(sp.getString("letzteUebernahme", "[]")) }.getOrDefault(JSONArray())
        var n = 0
        for (i in a.length() - 1 downTo 0) {
            val o = a.getJSONObject(i)
            val m = Messungen.alle(ctx).firstOrNull { it.id == o.getLong("messung") } ?: continue
            val idx = o.getInt("index")
            val bmp = Bildablage.lade(ctx, MessungBearbeiten.quelle(m, idx)) ?: continue
            val e = ErgebnisDatei.lade(o.getString("sicherung"), bmp.width, bmp.height)
            if (e != null && MessungBearbeiten.speichere(ctx, m.id, idx, e, bmp) != null) n++
            bmp.recycle()
        }
        sp.edit().remove("letzteUebernahme").apply()
        return n
    }
}
