package de.bernhard.trichom

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ArrayAdapter
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread
import kotlin.math.max

/** Wertet ein Einzelbild aus (Messung oder geladenes Foto) und speichert auf Wunsch. */
class ErgebnisActivity : AppCompatActivity() {

    companion object {
        const val PFAD = "pfad"
        const val NUR_ANSEHEN = "nurAnsehen"
        /** Nachbearbeiten: Messungs-ID und Bildindex */
        const val MESSUNG = "messung"
        const val INDEX = "index"
    }

    private lateinit var bildAnsicht: ZoomBild
    private var kalibrieren = false
    private val massPunkte = ArrayList<android.graphics.PointF>()
    private lateinit var werte: TextView
    private lateinit var laden: ProgressBar
    private lateinit var notiz: EditText
    private lateinit var pflanzeWahl: Spinner
    private var quellPfad = ""
    private var bearbeitenId = -1L
    private var bearbeitenIndex = 0
    private val bearbeiten get() = bearbeitenId >= 0
    private var quelle: Bitmap? = null
    private var markiert: Bitmap? = null
    private var ergebnis: Ergebnis? = null
    private var parameterStand: Parameter? = null
    /** vom Nutzer korrigierte Köpfe (Index) – werden beim Speichern als Lernbeispiele gemerkt */
    private val korrigiert = HashSet<Int>()
    private val nachgetragen = HashSet<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OpenCVLoader.initLocal()
        val pfad = intent.getStringExtra(PFAD) ?: run { finish(); return }
        val nurAnsehen = intent.getBooleanExtra(NUR_ANSEHEN, false)
        val d = resources.displayMetrics.density

        val wurzel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding((12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt())
        }
        bildAnsicht = ZoomBild(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        laden = ProgressBar(this)
        werte = TextView(this).apply {
            textSize = 16f
            setTextColor(ContextCompat.getColor(this@ErgebnisActivity, R.color.text))
            setPadding(0, (10 * d).toInt(), 0, (10 * d).toInt())
        }
        wurzel.addView(bildAnsicht, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        wurzel.addView(laden, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER })
        wurzel.addView(werte)

        if (nurAnsehen) {
            werte.text = intent.getStringExtra("text") ?: ""
            laden.visibility = android.view.View.GONE
            setContentView(wurzel)
            thread { Bildablage.lade(this, pfad)?.let { b -> runOnUiThread { bildAnsicht.setzeBild(b) } } }
            return
        }

        quellPfad = pfad
        bearbeitenId = intent.getLongExtra(MESSUNG, -1L)
        bearbeitenIndex = intent.getIntExtra(INDEX, 0)
        val pflanzen = Pflanzen.alle(this)
        pflanzeWahl = Spinner(this).apply {
            adapter = ArrayAdapter(this@ErgebnisActivity, android.R.layout.simple_spinner_dropdown_item,
                pflanzen.map { "🌿 $it" })
            setSelection(pflanzen.indexOf(Pflanzen.aktiv(this@ErgebnisActivity)).coerceAtLeast(0))
        }
        notiz = EditText(this).apply { hint = "Notiz (optional), z. B. Blütewoche 7, Stelle oben"; textSize = 14f }
        if (!bearbeiten) { wurzel.addView(pflanzeWahl); wurzel.addView(notiz) }
        val knoepfe = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun knopf(t: String, gewicht: Float, f: () -> Unit) = Button(this).apply {
            text = t; setOnClickListener { f() }
            knoepfe.addView(this, LinearLayout.LayoutParams(0, WRAP_CONTENT, gewicht))
        }
        knopf(if (bearbeiten) "Abbrechen" else "Verwerfen", 1f) { finish() }
        knopf("⚙", 0.5f) { startActivity(Intent(this, EinstellungenActivity::class.java)) }
        if (!bearbeiten) knopf("📏", 0.5f) { starteKalibrierung() }
        knopf("Speichern", 1.4f) { if (bearbeiten) speichereBearbeitung() else speichern() }.apply {
            backgroundTintList = ContextCompat.getColorStateList(this@ErgebnisActivity, R.color.akzent)
            setTextColor(0xFF0F1410.toInt())
        }
        wurzel.addView(knoepfe)
        setContentView(wurzel)

        quelle = if (pfad.startsWith("content:")) Bildablage.lade(this, pfad, 2400) else ladeVerkleinert(pfad, 2400)
        if (quelle == null) { Toast.makeText(this, "Bild nicht lesbar", Toast.LENGTH_SHORT).show(); finish() }
    }

    override fun onResume() {
        super.onResume()
        if (intent.getBooleanExtra(NUR_ANSEHEN, false)) return
        // (erneut) auswerten, wenn Einstellungen geändert wurden
        if (bearbeiten) {
            val m = Messungen.alle(this).firstOrNull { it.id == bearbeitenId } ?: run { finish(); return }
            val p = MessungBearbeiten.parameter(this, m).copy(maxKante = 1600)
            if (parameterStand == null) {
                // gespeicherte Erkennung laden (mit allen früheren Korrekturen), sonst neu erkennen
                parameterStand = p
                val q = quelle ?: return
                val gesp = ErgebnisDatei.lade(m.ergebnisse.getOrNull(bearbeitenIndex), q.width, q.height)
                if (gesp != null) zeigeErgebnis(gesp) else auswerten(p)
            } else if (p != parameterStand) { parameterStand = p; auswerten(p) }
            return
        }
        val p = Einstellungen.lade(this).copy(maxKante = 1600)
        if (p != parameterStand) { parameterStand = p; auswerten(p) }
    }

    private fun zeigeErgebnis(e: Ergebnis) {
        val q = quelle ?: return
        laden.visibility = android.view.View.GONE
        ergebnis = e
        korrigiert.clear(); nachgetragen.clear()
        markiert = Zeichnen.markiert(q, e)
        if (!kalibrieren) { bildAnsicht.setzeBild(markiert); bildAnsicht.beiTipp = { x, y -> korrigiere(x, y) } }
        werte.text = beschreibe(e)
    }

    private fun speichereBearbeitung() {
        val e = ergebnis ?: return
        val q = quelle ?: return
        Lernen.merke(this, korrigiert.mapNotNull { i -> e.koepfe.getOrNull(i)?.takeIf { !it.ignoriert }?.let { it to it.klasse } })
        laden.visibility = android.view.View.VISIBLE
        werte.text = "Speichere und rechne die Messung neu …"
        thread {
            val neu = runCatching { MessungBearbeiten.speichere(this, bearbeitenId, bearbeitenIndex, e, q) }.getOrNull()
            runOnUiThread {
                laden.visibility = android.view.View.GONE
                if (neu == null) { werte.text = "Speichern fehlgeschlagen"; return@runOnUiThread }
                Toast.makeText(this, "Gespeichert – Messung: ${neu.n} Köpfe, milchig %.0f %%".format(neu.prozent(neu.milchig)),
                    Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun auswerten(p: Parameter) {
        val q = quelle ?: return
        laden.visibility = android.view.View.VISIBLE
        werte.text = "Werte aus …"
        thread {
            val rgba = Mat(); Utils.bitmapToMat(q, rgba)
            val rgb = Mat(); Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            rgba.release()
            val e = runCatching { Detector.analysiere(rgb, p, mitMaske = true) }
            rgb.release()
            runOnUiThread {
                laden.visibility = android.view.View.GONE
                e.onSuccess { zeigeErgebnis(it) }.onFailure { werte.text = "Fehler bei der Auswertung: ${it.message}" }
            }
        }
    }

    private fun korrigiere(x: Float, y: Float) {
        val e = ergebnis ?: return; val q = quelle ?: return
        val war = Korrektur.naechster(e, x, y)
        val (neu, i) = Korrektur.tippe(e, x, y, q, parameterStand ?: Einstellungen.lade(this)) ?: return
        ergebnis = neu
        // nachgetragene Köpfe gelten als Beispiel, sobald sie einmal umgeschaltet wurden
        if (war != null) korrigiert.add(i) else nachgetragen.add(i)
        markiert = Zeichnen.markiert(q, neu)
        bildAnsicht.ersetzeBild(markiert!!)
        werte.text = beschreibe(neu)
    }

    private fun beschreibe(e: Ergebnis) = buildString {
        val w = Massstab.wirksam(this@ErgebnisActivity, e)
        val mmB = w.mmBreite
        append("${e.n} Köpfe im scharfen Bereich (%.0f %% des Bildes)\n".format(e.scharfAnteil * 100))
        val dichte = Massstab.dichte(e, mmB)
        if (dichte != null) {
            append((if (w.geschaetzt) "≈ " else "") + "%.0f Köpfe/mm² · Fläche %.2f mm²".format(dichte, Massstab.flaeche(e, mmB)))
            if (!w.geschaetzt) Massstab.kopfUm(e, mmB)?.let { append(" · Kopf Ø ≈ %.0f µm".format(it)) }
            append("\n")
            Massstab.zoomWarnung(w)?.let { append(it + "\n") }
        } else append("📏 Für Köpfe/mm² einmal den Maßstab festlegen (Lineal/mm-Papier)\n")
        append("klar %.0f %%   ·   milchig %.0f %%   ·   bernstein %.0f %%".format(
            e.prozent(Klasse.KLAR), e.prozent(Klasse.MILCHIG), e.prozent(Klasse.BERNSTEIN)))
        if (e.n < 30) append("\n⚠ Wenige Köpfe – für eine verlässliche Aussage mehrere Stellen messen.")
        append("\n👆 Kreis antippen = Einstufung korrigieren (klar → milchig → bernstein → kein Kopf) · neben einen Kreis tippen = Kopf nachtragen")
        if (korrigiert.isNotEmpty() || nachgetragen.isNotEmpty()) append(" · ${korrigiert.size} korrigiert, ${nachgetragen.size} nachgetragen")
    }

    private fun speichern() {
        val e = ergebnis ?: return
        val m = markiert ?: return
        val id = System.currentTimeMillis()
        Lernen.merke(this, korrigiert.mapNotNull { i -> e.koepfe.getOrNull(i)?.takeIf { !it.ignoriert }?.let { it to it.klasse } })
        val wirk = Massstab.wirksam(this, e)
        val mmB = wirk.mmBreite
        // erste Messung nach dem Kalibrieren legt die Referenz-Kopfgröße für die Zoomerkennung fest
        if (mmB > 0f && Massstab.kopfRef(this) == 0f) Massstab.kopfAnteil(e)?.let { Massstab.setzeKopfRef(this, it) }
        val pflanze = Pflanzen.alle(this).getOrNull(pflanzeWahl.selectedItemPosition) ?: Pflanzen.aktiv(this)
        Pflanzen.waehle(this, pflanze)
        val name = Bildablage.dateiname(this, pflanze, "Messung", id)
        val markiertUri = Bildablage.speichere(this, pflanze, name, m, 90)
        val originalUri = Bildablage.speichereDatei(this, pflanze, name.replace(".jpg", "_original.jpg"), File(quellPfad))
        if (markiertUri == null) {
            Toast.makeText(this, "Bild konnte nicht gespeichert werden", Toast.LENGTH_LONG).show(); return
        }
        Messungen.neu(this, Messung(
            id = id, zeit = id, pflanze = pflanze,
            n = e.n, klar = e.anzahl(Klasse.KLAR), milchig = e.anzahl(Klasse.MILCHIG),
            bernstein = e.anzahl(Klasse.BERNSTEIN), bild = markiertUri.toString(),
            notiz = notiz.text.toString().trim(), typ = "messung", original = originalUri?.toString() ?: "",
            dichte = Massstab.dichte(e, mmB) ?: -1f, flaecheMm2 = Massstab.flaeche(e, mmB) ?: -1f,
            kopfUm = if (wirk.geschaetzt) -1f else Massstab.kopfUm(e, mmB) ?: -1f,
            ergebnisse = listOf(ErgebnisDatei.pfad(this, id, 0).also { ErgebnisDatei.speichere(it, e) }),
        ))
        Toast.makeText(this, "Gespeichert in Bilder/${Bildablage.HAUPTORDNER}/${Bildablage.ordnerName(pflanze)}", Toast.LENGTH_LONG).show()
        finish()
    }

    // ---------------------------------------------------------------- Maßstab festlegen
    private fun starteKalibrierung() {
        val q = quelle ?: return
        AlertDialog.Builder(this).setTitle("📏 Maßstab festlegen")
            .setMessage("Dieses Bild sollte ein Lineal oder Millimeterpapier zeigen – mit derselben Vergrößerung " +
                "und demselben Abstand, mit dem du die Blüten misst.\n\n" +
                "Zoome hinein und tippe auf zwei Markierungen mit bekanntem Abstand (z. B. zwei mm-Striche).")
            .setPositiveButton("Los") { _, _ ->
                kalibrieren = true
                massPunkte.clear(); bildAnsicht.punkte = emptyList()
                bildAnsicht.setzeBild(q)
                werte.text = "📏 Ersten Punkt antippen …"
                bildAnsicht.beiTipp = { x, y -> massPunkt(x, y) }
            }
            .setNegativeButton("Abbrechen", null).show()
    }

    private fun massPunkt(x: Float, y: Float) {
        if (massPunkte.size >= 2) massPunkte.clear()
        massPunkte.add(android.graphics.PointF(x, y))
        bildAnsicht.punkte = massPunkte.toList()
        if (massPunkte.size == 1) { werte.text = "📏 Zweiten Punkt antippen …"; return }
        val a = massPunkte[0]; val b = massPunkte[1]
        val px = kotlin.math.hypot(b.x - a.x, b.y - a.y)
        if (px < 5f) { werte.text = "Punkte zu nah beieinander – nochmal"; massPunkte.clear(); return }
        val feld = EditText(this).apply {
            setText("1"); inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            selectAll()
        }
        AlertDialog.Builder(this).setTitle("Abstand zwischen den Punkten (mm)").setView(feld)
            .setPositiveButton("Übernehmen") { _, _ ->
                val mm = feld.text.toString().replace(',', '.').toFloatOrNull()
                val q = quelle
                if (mm == null || mm <= 0f || q == null) { werte.text = "Ungültige Eingabe – nochmal"; massPunkte.clear(); return@setPositiveButton }
                // Punkte liegen in Koordinaten der angezeigten Bitmap (= quelle)
                val mmBreite = mm / px * q.width
                Massstab.setze(this, mmBreite)
                Toast.makeText(this, "Maßstab: Bildbreite = %.2f mm".format(mmBreite), Toast.LENGTH_LONG).show()
                beendeKalibrierung()
            }
            .setNegativeButton("Nochmal") { _, _ -> massPunkte.clear(); bildAnsicht.punkte = emptyList(); werte.text = "📏 Ersten Punkt antippen …" }
            .setOnCancelListener { beendeKalibrierung() }
            .show()
    }

    private fun beendeKalibrierung() {
        kalibrieren = false
        bildAnsicht.beiTipp = { x, y -> korrigiere(x, y) }; bildAnsicht.punkte = emptyList()
        markiert?.let { bildAnsicht.setzeBild(it) }
        ergebnis?.let { werte.text = beschreibe(it) }
    }

    private fun ladeVerkleinert(pfad: String, maxKante: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(pfad, o)
        if (o.outWidth <= 0) return null
        var stufe = 1
        while (max(o.outWidth, o.outHeight) / (stufe * 2) >= maxKante) stufe *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = stufe; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return BitmapFactory.decodeFile(pfad, o2)
    }
}
