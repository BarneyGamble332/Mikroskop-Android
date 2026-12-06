package de.bernhard.trichom

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.sqrt

/**
 * Lernt die Einstufung klar/milchig/bernstein aus Korrekturen des Nutzers.
 * Verfahren: k-nächste Nachbarn auf den Farbmerkmalen eines Kopfes
 * (Helligkeit, Streuung, a*, b*, Sättigung, Kontrast zur Umgebung, b* relativ).
 */
object Lernen {
    /** Mindestzahl Beispiele, ab der eine Klasse gelernt gilt */
    const val MIN_JE_KLASSE = 5

    data class Beispiel(val f: FloatArray, val k: Klasse)

    @Volatile var modell: Modell? = null
        private set

    private fun datei(ctx: Context) = File(ctx.filesDir, "lernbeispiele.jsonl")

    fun aktiv(ctx: Context) = ctx.getSharedPreferences("einstellungen", Context.MODE_PRIVATE).getBoolean("lernenAktiv", true)
    fun setzeAktiv(ctx: Context, an: Boolean) {
        ctx.getSharedPreferences("einstellungen", Context.MODE_PRIVATE).edit().putBoolean("lernenAktiv", an).apply()
        lade(ctx)
    }

    fun alle(ctx: Context): List<Beispiel> {
        val f = datei(ctx)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { z ->
            runCatching {
                val o = JSONObject(z)
                val a = o.getJSONArray("f")
                Beispiel(FloatArray(a.length()) { a.getDouble(it).toFloat() }, Klasse.valueOf(o.getString("k")))
            }.getOrNull()
        }
    }

    fun anzahl(ctx: Context): Map<Klasse, Int> = alle(ctx).groupingBy { it.k }.eachCount()

    fun merke(ctx: Context, beispiele: List<Pair<Kopf, Klasse>>) {
        if (beispiele.isEmpty()) return
        datei(ctx).appendText(beispiele.joinToString("") { (kopf, k) ->
            JSONObject().put("f", JSONArray(kopf.merkmale().map { it.toDouble() })).put("k", k.name).toString() + "\n"
        })
        lade(ctx)
    }

    fun loeschen(ctx: Context) { datei(ctx).delete(); lade(ctx) }

    /** Modell neu aufbauen (beim Start und nach Änderungen). */
    fun lade(ctx: Context) {
        val b = alle(ctx)
        modell = if (aktiv(ctx)) Modell.aus(b) else null
    }

    class Modell private constructor(private val bsp: List<Beispiel>, private val mittel: FloatArray,
                                     private val abw: FloatArray, private val bekannt: Set<Klasse>) {
        fun kennt(k: Klasse) = k in bekannt

        /** Klasse per k-NN, oder null wenn zu wenig gelernt ist */
        fun klasse(m: FloatArray): Klasse? {
            val nah = bsp.map { b ->
                var d = 0f
                for (i in m.indices) { val x = (m[i] - b.f[i]) / abw[i]; d += x * x }
                sqrt(d) to b.k
            }.sortedBy { it.first }.take(7)
            val stimmen = HashMap<Klasse, Float>()
            for ((d, k) in nah) stimmen[k] = (stimmen[k] ?: 0f) + 1f / (d + 0.3f)
            return stimmen.maxByOrNull { it.value }?.key
        }

        companion object {
            fun aus(b: List<Beispiel>): Modell? {
                val je = b.groupingBy { it.k }.eachCount()
                val bekannt = je.filter { it.value >= MIN_JE_KLASSE }.keys
                // mindestens klar und milchig müssen gelernt sein
                if (Klasse.KLAR !in bekannt || Klasse.MILCHIG !in bekannt) return null
                val nutz = b.filter { it.k in bekannt }
                val n = nutz.first().f.size
                val mittel = FloatArray(n) { i -> nutz.map { it.f[i] }.average().toFloat() }
                val abw = FloatArray(n) { i ->
                    val m = mittel[i]
                    sqrt(nutz.map { (it.f[i] - m) * (it.f[i] - m) }.average().toFloat()).coerceAtLeast(0.5f)
                }
                return Modell(nutz, mittel, abw, bekannt)
            }
        }
    }
}

/** Antippen eines Kreises: Einstufung weiterschalten klar → milchig → bernstein → kein Kopf → klar */
object Korrektur {
    fun naechster(e: Ergebnis, x: Float, y: Float): Int? {
        var best = -1; var bestD = Float.MAX_VALUE
        e.koepfe.forEachIndexed { i, k ->
            val d = (k.x - x) * (k.x - x) + (k.y - y) * (k.y - y)
            val grenze = (k.r * 1.6f).coerceAtLeast(12f)
            if (d < grenze * grenze && d < bestD) { bestD = d; best = i }
        }
        return best.takeIf { it >= 0 }
    }

    fun weiter(k: Kopf): Kopf = when {
        k.ignoriert -> k.copy(klasse = Klasse.KLAR, ignoriert = false)
        k.klasse == Klasse.KLAR -> k.copy(klasse = Klasse.MILCHIG)
        k.klasse == Klasse.MILCHIG -> k.copy(klasse = Klasse.BERNSTEIN)
        else -> k.copy(ignoriert = true)
    }

    fun ersetze(e: Ergebnis, i: Int, k: Kopf) = e.copy(koepfe = e.koepfe.toMutableList().also { it[i] = k })

    /** typischer Kopfradius im Bild (für nachgetragene Köpfe) */
    fun typRadius(e: Ergebnis): Float {
        val r = e.gezaehlt.map { it.r }.sorted()
        return if (r.isEmpty()) e.bildBreite / 64f else r[r.size / 2]
    }

    /**
     * Antippen: auf einen Kreis = Einstufung weiterschalten; daneben = neuen Kopf nachtragen.
     * Liefert das neue Ergebnis und den Index des geänderten Kopfes.
     */
    fun tippe(e: Ergebnis, x: Float, y: Float, bild: android.graphics.Bitmap, p: Parameter): Pair<Ergebnis, Int>? {
        naechster(e, x, y)?.let { i -> return ersetze(e, i, weiter(e.koepfe[i])) to i }
        val rgba = org.opencv.core.Mat(); org.opencv.android.Utils.bitmapToMat(bild, rgba)
        val rgb = org.opencv.core.Mat(); org.opencv.imgproc.Imgproc.cvtColor(rgba, rgb, org.opencv.imgproc.Imgproc.COLOR_RGBA2RGB)
        rgba.release()
        val k = Detector.kopfAn(rgb, x, y, typRadius(e), p)
        rgb.release()
        k ?: return null
        return e.copy(koepfe = e.koepfe + k) to e.koepfe.size
    }
}

/**
 * Bedienung im Ergebnisbild (Ergebnisansicht, Nachbearbeiten, Papier-Proben):
 * Normalmodus:     Kreis antippen = klar → milchig → bernstein → kein Kopf; daneben tippen = Kopf nachtragen
 * Bearbeiten-Modus (Knopf "✥ Kreise bearbeiten"): Kreis antippen = auswählen; im Kreis ziehen = verschieben,
 *                  am gelben Punkt ziehen = Größe; freie Stelle antippen = Auswahl aufheben bzw. ohne Auswahl
 *                  neuen Kopf setzen (gleich ausgewählt). "✓ Fertig" beendet den Modus.
 */
class KorrekturSteuerung(
    private val bild: ZoomBild,
    private val quelle: android.graphics.Bitmap,
    private val p: Parameter,
    var e: Ergebnis,
    private val geaendert: (Ergebnis) -> Unit,
) {
    val korrigiert = HashSet<Int>()
    val nachgetragen = HashSet<Int>()
    val verschoben = HashSet<Int>()
    private var gewaehlt: Int? = null
    var bearbeiten = false
        private set
    private var knopf: android.widget.Button? = null
    private var hinweis: android.widget.TextView? = null

    init { binde() }

    /** (wieder) mit dem Bild verbinden, z. B. nach dem Maßstab-Festlegen */
    fun binde() {
        bild.beiTipp = { x, y -> tipp(x, y) }
        bild.beiLangTipp = null
        bild.beiAuswahlGeaendert = { x, y, r -> verschiebe(x, y, r) }
    }

    fun loese() {
        bild.beiTipp = null; bild.beiLangTipp = null; bild.beiAuswahlGeaendert = null; bild.auswahl = null
        gewaehlt = null
    }

    /** Leiste unter dem Bild: Modus-Knopf + kurzer Hinweis */
    fun leiste(ctx: android.content.Context): android.view.View {
        val d = ctx.resources.displayMetrics.density
        val zeile = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, (4 * d).toInt(), 0, 0)
        }
        knopf = android.widget.Button(ctx).apply { setOnClickListener { setzeModus(!bearbeiten) } }
        hinweis = android.widget.TextView(ctx).apply {
            textSize = 12f; setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.text2))
            setPadding((8 * d).toInt(), 0, 0, 0); maxLines = 3
        }
        zeile.addView(knopf, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        zeile.addView(hinweis, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        zeigeModus()
        return zeile
    }

    fun setzeModus(an: Boolean) {
        bearbeiten = an
        if (!an) waehle(null)
        zeigeModus()
    }

    private fun zeigeModus() {
        knopf?.text = if (bearbeiten) "✓ Fertig" else "✥ Kreise bearbeiten"
        knopf?.backgroundTintList = if (bearbeiten) android.content.res.ColorStateList.valueOf(0xFFFFEB3B.toInt()) else null
        knopf?.setTextColor(if (bearbeiten) 0xFF0F1410.toInt() else 0xFFE8F0E4.toInt())
        hinweis?.text = if (bearbeiten)
            (if (gewaehlt != null) "Im Kreis ziehen = verschieben · gelber Punkt = Größe · freie Stelle = abwählen"
             else "Kreis antippen = auswählen · freie Stelle = neuen Kopf setzen")
        else "Kreis antippen = klar → milchig → bernstein → kein Kopf · daneben = Kopf nachtragen"
    }

    private fun tipp(x: Float, y: Float) {
        val i = Korrektur.naechster(e, x, y)
        if (bearbeiten) {
            when {
                gewaehlt != null && i == gewaehlt -> {}            // auf den gewählten Kreis: nichts
                gewaehlt != null && i == null -> waehle(null)       // freie Stelle: abwählen
                i != null -> waehle(i)                              // anderen Kreis wählen
                else -> {                                           // freie Stelle ohne Auswahl: neuer Kopf
                    val (neu, idx) = Korrektur.tippe(e, x, y, quelle, p) ?: return
                    e = neu; nachgetragen.add(idx); waehle(idx); zeichne()
                }
            }
            return
        }
        val (neu, idx) = Korrektur.tippe(e, x, y, quelle, p) ?: return
        e = neu
        if (i != null) korrigiert.add(idx) else nachgetragen.add(idx)
        zeichne()
    }

    private fun waehle(i: Int?) {
        gewaehlt = i
        bild.auswahl = i?.let { val k = e.koepfe[it]; floatArrayOf(k.x, k.y, k.r) }
        zeigeModus()
    }

    private fun verschiebe(x: Float, y: Float, r: Float) {
        val i = gewaehlt ?: return
        val alt = e.koepfe[i]
        // Farbe an der neuen Stelle neu messen, Einstufung beibehalten
        val rgba = org.opencv.core.Mat(); org.opencv.android.Utils.bitmapToMat(quelle, rgba)
        val rgb = org.opencv.core.Mat(); org.opencv.imgproc.Imgproc.cvtColor(rgba, rgb, org.opencv.imgproc.Imgproc.COLOR_RGBA2RGB)
        rgba.release()
        val k = Detector.kopfAn(rgb, x, y, r, p)?.copy(klasse = alt.klasse, ignoriert = alt.ignoriert) ?: alt.copy(x = x, y = y, r = r)
        rgb.release()
        e = Korrektur.ersetze(e, i, k)
        verschoben.add(i)
        zeichne()
    }

    private fun zeichne() {
        bild.ersetzeBild(Zeichnen.markiert(quelle, e))
        geaendert(e)
    }

    /** korrigierte Köpfe als Lernbeispiele */
    fun lernbeispiele() = korrigiert.mapNotNull { i -> e.koepfe.getOrNull(i)?.takeIf { !it.ignoriert }?.let { it to it.klasse } }

    fun zusammenfassung(): String {
        val teile = listOfNotNull(
            korrigiert.size.takeIf { it > 0 }?.let { "$it korrigiert" },
            nachgetragen.size.takeIf { it > 0 }?.let { "$it nachgetragen" },
            verschoben.size.takeIf { it > 0 }?.let { "$it angepasst" },
        )
        return if (teile.isEmpty()) "" else " · " + teile.joinToString(", ")
    }
}
