package de.bernhard.trichom

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Einstellungen der Erkennung + zuletzt gewählte Pflanze. */
object Einstellungen {
    private const val NAME = "einstellungen"

    fun lade(ctx: Context): Parameter {
        val sp = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        val d = Parameter()
        return d.copy(
            kopfGroesse = sp.getFloat("kopfGroesse", d.kopfGroesse),
            schwelle = sp.getFloat("empf", d.schwelle),
            schaerfe = sp.getFloat("schaerfe", d.schaerfe),
            minRund = sp.getFloat("minRund", d.minRund),
            milchL = sp.getFloat("milchL", d.milchL),
            milchKontrast = sp.getFloat("milchKontrast", d.milchKontrast),
            amberB = sp.getFloat("amberB2", d.amberB),
            schaerfeFilter = sp.getBoolean("schaerfeFilter", d.schaerfeFilter),
        )
    }

    fun speichere(ctx: Context, p: Parameter) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putFloat("kopfGroesse", p.kopfGroesse)
            .putFloat("empf", p.schwelle)
            .putFloat("schaerfe", p.schaerfe)
            .putFloat("minRund", p.minRund)
            .putFloat("milchL", p.milchL)
            .putFloat("milchKontrast", p.milchKontrast)
            .putFloat("amberB2", p.amberB)
            .putBoolean("schaerfeFilter", p.schaerfeFilter)
            .apply()
    }

    /** setzt nur die Erkennungsregler zurück (Maßstab, Pflanze usw. bleiben) */
    fun zuruecksetzen(ctx: Context) {
        val e = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
        listOf("kopfGroesse", "schwelle", "empf", "schaerfe", "minRund", "milchL", "milchKontrast", "amberB", "amberB2",
            "schaerfeFilter", "serieZiel", "autoSchaerfe").forEach { e.remove(it) }
        e.apply()
    }

    fun serieZiel(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getInt("serieZiel", 8)
    fun setzeSerieZiel(ctx: Context, n: Int) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putInt("serieZiel", n).apply()
    /** Mindestschärfe relativ zum schärfsten Bild der Sitzung (0..1) für die Auto-Serie */
    fun autoSchaerfe(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getFloat("autoSchaerfe", 0.7f)
    fun setzeAutoSchaerfe(ctx: Context, v: Float) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putFloat("autoSchaerfe", v).apply()

    fun pflanze(ctx: Context): String =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("pflanze", "Pflanze 1") ?: "Pflanze 1"

    fun setzePflanze(ctx: Context, name: String) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("pflanze", name).apply()
}

data class Messung(
    val id: Long, val zeit: Long, val pflanze: String,
    val n: Int, val klar: Int, val milchig: Int, val bernstein: Int,
    /** markiertes Bild (Messung) bzw. Foto; content://-Uri oder Dateipfad (ältere Versionen) */
    val bild: String, val notiz: String = "",
    /** "messung" oder "foto" (Handykamera) */
    val typ: String = "messung",
    /** unbearbeitetes Mikroskopbild */
    val original: String = "",
    /** Köpfe pro mm² (−1 = ohne Maßstab) */
    val dichte: Float = -1f,
    /** ausgewertete Fläche in mm² (−1 = ohne Maßstab) */
    val flaecheMm2: Float = -1f,
    /** Median-Kopfdurchmesser in µm (−1 = ohne Maßstab) */
    val kopfUm: Float = -1f,
    /** weitere Bilder (Auto-Serie): markierte und Originale */
    val weitere: List<String> = emptyList(),
    /** gespeicherte Erkennung je Bild (JSON-Pfade), gleiche Reihenfolge wie bildPaare() */
    val ergebnisse: List<String> = emptyList(),
) {
    /** (markiert, original) je Bild: erstes = Hauptbild, dann die weiteren der Serie */
    fun bildPaare(): List<Pair<String, String>> =
        listOf(bild to original) + weitere.chunked(2).map { it[0] to it.getOrElse(1) { "" } }
    /** alle Bilder dieses Eintrags */
    val alleBilder get() = (listOf(bild, original) + weitere).filter { it.isNotBlank() }
    val istFoto get() = typ == "foto"
    fun prozent(x: Int) = if (n == 0) 0f else 100f * x / n

    fun json() = JSONObject().apply {
        put("id", id); put("zeit", zeit); put("pflanze", pflanze)
        put("n", n); put("klar", klar); put("milchig", milchig); put("bernstein", bernstein)
        put("bild", bild); put("notiz", notiz); put("typ", typ); put("original", original)
        put("weitere", org.json.JSONArray(weitere))
        put("ergebnisse", org.json.JSONArray(ergebnisse))
        put("dichte", dichte.toDouble()); put("flaeche", flaecheMm2.toDouble()); put("kopfUm", kopfUm.toDouble())
    }

    companion object {
        fun aus(o: JSONObject) = Messung(
            o.getLong("id"), o.getLong("zeit"), o.getString("pflanze"),
            o.getInt("n"), o.getInt("klar"), o.getInt("milchig"), o.getInt("bernstein"),
            o.optString("bild"), o.optString("notiz"),
            o.optString("typ", "messung"), o.optString("original"),
            o.optDouble("dichte", -1.0).toFloat(), o.optDouble("flaeche", -1.0).toFloat(),
            o.optDouble("kopfUm", -1.0).toFloat(),
            o.optJSONArray("weitere")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optJSONArray("ergebnisse")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
        )
    }
}

/** Messungen als JSON-Zeilen in den App-Dateien, Bilder im Ordner bilder/. */
object Messungen {
    private fun datei(ctx: Context) = File(ctx.filesDir, "messungen.jsonl")
    fun bilderOrdner(ctx: Context) = File(ctx.filesDir, "bilder").apply { mkdirs() }

    fun alle(ctx: Context): List<Messung> {
        val f = datei(ctx)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { z ->
            runCatching { Messung.aus(JSONObject(z)) }.getOrNull()
        }.sortedBy { it.zeit }
    }

    fun pflanzen(ctx: Context): List<String> = alle(ctx).map { it.pflanze }.distinct()

    fun neu(ctx: Context, m: Messung) = datei(ctx).appendText(m.json().toString() + "\n")

    fun loesche(ctx: Context, id: Long) {
        val rest = alle(ctx).filter { m ->
            if (m.id == id) {
                m.alleBilder.forEach { Bildablage.loesche(ctx, it) }
                m.ergebnisse.forEach { ErgebnisDatei.loesche(it) }
                false
            } else true
        }
        schreibe(ctx, rest)
    }

    private fun schreibe(ctx: Context, l: List<Messung>) =
        datei(ctx).writeText(l.joinToString("") { it.json().toString() + "\n" })

    /** alle Bilder einer Messung in den Ordner einer Pflanze verschieben (Orte werden angepasst) */
    fun verschiebeBilder(ctx: Context, m: Messung, pflanze: String): Messung {
        fun v(o: String) = if (o.isBlank()) o else Bildablage.verschiebe(ctx, o, pflanze)
        return m.copy(bild = v(m.bild), original = v(m.original), weitere = m.weitere.map { v(it) })
    }

    /** Galerie-Bilder (content://) in den eigenen Ordner umziehen; liefert Anzahl umgezogener Bilder */
    fun umziehen(ctx: Context): Int {
        var n = 0
        val neu = alle(ctx).map { m ->
            fun u(o: String): String { val r = Bildablage.umziehen(ctx, o, m.pflanze); if (r != o) n++; return r }
            m.copy(bild = u(m.bild), original = u(m.original), weitere = m.weitere.map { u(it) })
        }
        schreibe(ctx, neu)
        return n
    }

    fun aendere(ctx: Context, m: Messung) = schreibe(ctx, alle(ctx).map { if (it.id == m.id) m else it })

    fun pflanzeUmbenennen(ctx: Context, alt: String, neu: String) {
        schreibe(ctx, alle(ctx).map { m ->
            if (m.pflanze != alt) m else verschiebeBilder(ctx, m, neu).copy(pflanze = neu)
        })
    }

    fun alsCsv(ctx: Context): File {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.GERMANY)
        val f = File(ctx.cacheDir, "trichom_messungen.csv")
        f.writeText("zeit;pflanze;typ;koepfe;klar;milchig;bernstein;klar_proz;milchig_proz;bernstein_proz;koepfe_pro_mm2;flaeche_mm2;kopf_um;notiz\n")
        for (m in alle(ctx)) {
            f.appendText(listOf(
                fmt.format(Date(m.zeit)), m.pflanze, m.typ, m.n, m.klar, m.milchig, m.bernstein,
                "%.1f".format(Locale.GERMANY, m.prozent(m.klar)),
                "%.1f".format(Locale.GERMANY, m.prozent(m.milchig)),
                "%.1f".format(Locale.GERMANY, m.prozent(m.bernstein)),
                if (m.dichte >= 0) "%.1f".format(Locale.GERMANY, m.dichte) else "",
                if (m.flaecheMm2 >= 0) "%.3f".format(Locale.GERMANY, m.flaecheMm2) else "",
                if (m.kopfUm >= 0) "%.0f".format(Locale.GERMANY, m.kopfUm) else "",
                m.notiz.replace(";", ","),
            ).joinToString(";") + "\n")
        }
        return f
    }
}

object Zeichnen {
    fun farbe(k: Klasse) = when (k) {
        Klasse.KLAR -> Color.rgb(0, 200, 255)
        Klasse.MILCHIG -> Color.WHITE
        Klasse.BERNSTEIN -> Color.rgb(255, 140, 0)
    }

    /** Bild mit eingezeichneten Köpfen und Legende. */
    fun markiert(quelle: Bitmap, e: Ergebnis): Bitmap {
        val bmp = quelle.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(bmp)
        val dicke = (bmp.width / 600f).coerceAtLeast(2f)
        // unscharfe Bereiche abdunkeln
        e.maske?.let { m ->
            val p = Paint().apply { color = Color.argb(140, 0, 0, 0) }
            val fx = bmp.width.toFloat() / e.maskeBreite; val fy = bmp.height.toFloat() / e.maskeHoehe
            for (y in 0 until e.maskeHoehe) for (x in 0 until e.maskeBreite)
                if (m[y * e.maskeBreite + x].toInt() == 0) c.drawRect(x * fx, y * fy, (x + 1) * fx, (y + 1) * fy, p)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dicke }
        for (k in e.koepfe) {
            p.color = if (k.ignoriert) Color.argb(160, 150, 150, 150) else farbe(k.klasse)
            p.strokeWidth = if (k.ignoriert) dicke * 0.6f else dicke
            c.drawCircle(k.x, k.y, k.r.coerceAtLeast(3f), p)
            if (k.ignoriert) c.drawLine(k.x - k.r * 0.7f, k.y - k.r * 0.7f, k.x + k.r * 0.7f, k.y + k.r * 0.7f, p)
        }
        // Legende
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = bmp.width / 32f; isFakeBoldText = true }
        val zeilen = listOf(
            "Köpfe: ${e.n}" to Color.WHITE,
            "klar: ${e.anzahl(Klasse.KLAR)} (%.0f %%)".format(e.prozent(Klasse.KLAR)) to farbe(Klasse.KLAR),
            "milchig: ${e.anzahl(Klasse.MILCHIG)} (%.0f %%)".format(e.prozent(Klasse.MILCHIG)) to farbe(Klasse.MILCHIG),
            "bernstein: ${e.anzahl(Klasse.BERNSTEIN)} (%.0f %%)".format(e.prozent(Klasse.BERNSTEIN)) to farbe(Klasse.BERNSTEIN),
        ) + (if (e.n in 1..39) listOf("⚠ wenige Köpfe – zu nah?" to Color.rgb(255, 200, 0)) else emptyList())
        val zh = t.textSize * 1.25f
        c.drawRect(0f, 0f, t.textSize * 11f, zh * zeilen.size + t.textSize * 0.6f,
            Paint().apply { color = Color.argb(170, 0, 0, 0) })
        zeilen.forEachIndexed { i, (s, f) -> t.color = f; c.drawText(s, t.textSize * 0.5f, zh * (i + 1), t) }
        return bmp
    }
}

/**
 * Maßstab: wie viele Millimeter die volle Bildbreite zeigt (bei gleicher Vergrößerung/Abstand).
 * Einmal mit Lineal oder Millimeterpapier kalibrieren.
 */
object Massstab {
    private const val NAME = "einstellungen"

    fun mmBreite(ctx: Context): Float =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getFloat("mmBildbreite", 0f)

    fun setze(ctx: Context, mmBildbreite: Float) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putFloat("mmBildbreite", mmBildbreite)
            .putLong("mmZeit", System.currentTimeMillis()).remove("kopfRef").apply()

    fun loesche(ctx: Context) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().remove("mmBildbreite").remove("mmZeit").remove("kopfRef").apply()

    // ---- Zoomerkennung über die Kopfgröße
    /** Mindestzahl Köpfe, damit die Kopfgröße als Vergleich taugt */
    const val MIN_KOEPFE = 15
    /** ab dieser Abweichung gilt der Zoom als verändert */
    const val TOLERANZ = 0.25f

    /** Median-Kopfdurchmesser als Anteil der Bildbreite */
    fun kopfAnteil(e: Ergebnis): Float? {
        val kk = e.gezaehlt
        if (kk.size < MIN_KOEPFE || e.bildBreite == 0) return null
        return kk.map { 2f * it.r }.sorted()[kk.size / 2] / e.bildBreite
    }

    fun kopfRef(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getFloat("kopfRef", 0f)
    fun setzeKopfRef(ctx: Context, v: Float) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putFloat("kopfRef", v).apply()
    fun loescheKopfRef(ctx: Context) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().remove("kopfRef").apply()

    fun nachfuehren(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getBoolean("mmAuto", false)
    fun setzeNachfuehren(ctx: Context, an: Boolean) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putBoolean("mmAuto", an).apply()

    /** Wie viel größer die Köpfe erscheinen als bei der Referenz (1 = gleicher Zoom), oder null. */
    fun zoomFaktor(ctx: Context, e: Ergebnis): Float? {
        val ref = kopfRef(ctx); val k = kopfAnteil(e) ?: return null
        return if (ref > 0f) k / ref else null
    }

    data class Wirksam(val mmBreite: Float, val geschaetzt: Boolean, val zoomFaktor: Float?)

    /** Maßstab für dieses Bild – bei aktivem Nachführen um den erkannten Zoom korrigiert. */
    fun wirksam(ctx: Context, e: Ergebnis): Wirksam {
        val mmB = mmBreite(ctx)
        val z = zoomFaktor(ctx, e)
        if (mmB <= 0f) return Wirksam(0f, false, null)
        return if (nachfuehren(ctx) && z != null && kotlin.math.abs(z - 1f) > 0.05f) Wirksam(mmB / z, true, z)
               else Wirksam(mmB, false, z)
    }

    fun zoomWarnung(w: Wirksam): String? {
        val z = w.zoomFaktor ?: return null
        if (kotlin.math.abs(z - 1f) <= TOLERANZ) return null
        val text = "⚠ Köpfe erscheinen %.1f× so groß wie bei der Referenz – Zoom oder Abstand verändert?".format(z)
        return if (w.geschaetzt) "$text Maßstab wurde automatisch angepasst (Schätzung)." else "$text Köpfe/mm² stimmen dann nicht – neu kalibrieren oder Nachführen einschalten."
    }

    fun zeit(ctx: Context): Long = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getLong("mmZeit", 0L)

    /** ausgewertete (scharfe) Fläche in mm², oder null ohne Maßstab */
    fun flaeche(e: Ergebnis, mmB: Float): Float? {
        if (mmB <= 0f || e.bildBreite == 0) return null
        val mmH = mmB * e.bildHoehe / e.bildBreite
        return mmB * mmH * e.scharfAnteil
    }

    fun dichte(e: Ergebnis, mmB: Float): Float? {
        val f = flaeche(e, mmB) ?: return null
        return if (f > 0.0001f) e.n / f else null
    }

    /** mittlerer Kopfdurchmesser (Median) in µm */
    fun kopfUm(e: Ergebnis, mmB: Float): Float? {
        val kk = e.gezaehlt
        if (mmB <= 0f || kk.isEmpty()) return null
        val d = kk.map { 2f * it.r }.sorted()[kk.size / 2]
        return d * mmB / e.bildBreite * 1000f
    }
}

/** Speicherort: eigener Ordner "TrichomScope" in Eigene Dateien (Berechtigung) und Umzug alter Bilder */
object Speicherort {
    private const val NAME = "einstellungen"

    fun gefragt(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getBoolean("ortGefragt", false)
    fun setzeGefragt(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putBoolean("ortGefragt", true).apply()

    fun hatAlteBilder(ctx: Context) = anzahlAlt(ctx) > 0

    /** Anzahl Bilder, die noch nicht im sichtbaren Ordner liegen */
    fun anzahlAlt(ctx: Context) =
        Messungen.alle(ctx).sumOf { m -> m.alleBilder.count { Bildablage.istAlt(ctx, it) } } +
            Growroom.fotos(ctx).count { Bildablage.istAlt(ctx, it.gespeichert) }

    /** Anzahl nur im App-Speicher liegender Bilder (im Dateimanager unsichtbar) */
    fun anzahlIntern(ctx: Context) =
        Messungen.alle(ctx).sumOf { m -> m.alleBilder.count { Bildablage.istIntern(ctx, it) && java.io.File(it).exists() } }

    /** Systemseite "Zugriff auf alle Dateien" für diese App öffnen */
    fun berechtigungOeffnen(a: android.app.Activity) {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        runCatching {
            a.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                .setData(android.net.Uri.parse("package:${a.packageName}")))
        }.onFailure { a.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
    }

    /** alle Bilder aus Bilder/TrichomScope nach Eigene Dateien/TrichomScope umziehen */
    fun umziehen(ctx: Context): Int = Messungen.umziehen(ctx) + Growroom.umziehen(ctx)
}

/** Prüft, wo die Bilder wirklich liegen (zur Fehlersuche, Text zum Kopieren) */
object BilderCheck {
    fun bericht(ctx: Context): String {
        val orte = ArrayList<Pair<String, String>>()   // Ort, Quelle
        for (m in Messungen.alle(ctx)) m.alleBilder.filter { it.isNotBlank() }.forEach { orte += it to "Messung ${m.pflanze}" }
        for (f in Growroom.fotos(ctx)) if (f.gespeichert.isNotBlank()) orte += f.gespeichert to "Growroom"
        for (p in Pflanzen.infos(ctx)) if (p.cover.isNotBlank()) orte += p.cover to "Cover ${p.name}"
        val basis = Bildablage.basis()
        var imOrdner = 0; var galerie = 0; var intern = 0; var sonst = 0; var fehlt = 0
        val beispiele = ArrayList<String>()
        for ((o, q) in orte) {
            when {
                o.startsWith("content:") -> galerie++
                !java.io.File(o).exists() -> { fehlt++; if (beispiele.size < 6) beispiele += "FEHLT $q: $o" }
                o.startsWith(basis.absolutePath) -> imOrdner++
                Bildablage.istIntern(ctx, o) -> { intern++; if (beispiele.size < 6) beispiele += "INTERN $q: $o" }
                else -> { sonst++; if (beispiele.size < 6) beispiele += "ANDERS $q: $o" }
            }
        }
        val dateien = runCatching { basis.walkTopDown().filter { it.isFile }.toList() }.getOrDefault(emptyList())
        val ordner = runCatching { basis.listFiles()?.filter { it.isDirectory }?.map { d -> "${d.name} (${d.listFiles()?.size ?: 0})" } }.getOrNull()
        val neueste = orte.map { it.first }.filter { !it.startsWith("content:") }.lastOrNull()
        return buildString {
            append("Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MODEL}\n")
            append("Zugriff auf alle Dateien: ${if (Bildablage.vollzugriff()) "ja" else "nein"}\n")
            append("Basisordner: ${basis.absolutePath} (vorhanden: ${basis.exists()}, lesbar: ${basis.canRead()})\n")
            append("Unterordner: ${ordner?.joinToString(", ") ?: "–"}\n")
            append("Dateien im Basisordner: ${dateien.size}\n\n")
            append("Bilder laut App: ${orte.size}\n")
            append("· im Ordner TrichomScope: $imOrdner\n· Galerie (Bilder/TrichomScope): $galerie\n")
            append("· nur App-Speicher: $intern\n· anderer Ort: $sonst\n· Datei fehlt: $fehlt\n")
            neueste?.let { append("\nNeuestes Bild: $it\n") }
            if (beispiele.isNotEmpty()) append("\n" + beispiele.joinToString("\n"))
        }
    }

    /** alle Bilder im Ordner neu beim System melden (damit Dateimanager/Galerie sie sicher sehen) */
    fun neuMelden(ctx: Context): Int {
        Bildablage.leereOrdnerEntfernen()
        val l = runCatching { Bildablage.basis().walkTopDown().filter { it.isFile }.map { it.absolutePath }.toList() }.getOrDefault(emptyList())
        if (l.isNotEmpty()) android.media.MediaScannerConnection.scanFile(ctx, l.toTypedArray(), null, null)
        return l.size
    }
}
