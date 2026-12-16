package de.bernhard.trichom

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Temperaturverlauf (letzte Tage) mit Tagesachse */
class TempDiagramm(ctx: Context) : View(ctx) {
    private var werte: List<Growroom.Messwert> = emptyList()
    private var tage = 7
    private val d = resources.displayMetrics.density
    private val linie = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * d; color = Color.rgb(255, 152, 0) }
    private val feuchteLinie = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; color = Color.rgb(79, 195, 247) }
    private val feuchteText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(79, 195, 247); textSize = 10f * d; textAlign = Paint.Align.RIGHT }
    private val raster = Paint().apply { color = Color.argb(45, 255, 255, 255); strokeWidth = 1f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 255, 255, 255); textSize = 10f * d }
    private val tagFmt = SimpleDateFormat("EE dd.", Locale.GERMANY)

    /** Trocknungsmodus: Zielbereiche als Bänder zeichnen */
    var trocknung = false
    private val band = Paint().apply { color = Color.argb(38, 255, 152, 0) }
    private val feuchteBand = Paint().apply { color = Color.argb(38, 79, 195, 247) }

    fun zeige(w: List<Growroom.Messwert>, t: Int) { werte = w; tage = t; invalidate() }

    override fun onDraw(c: Canvas) {
        val ende = System.currentTimeMillis(); val start = ende - tage * 86_400_000L
        // gibt es Raumwerte (Govee), wird nur deren Temperatur gezeigt – plus Luftfeuchte
        val raum = werte.filter { it.zeit >= start && it.quelle == "govee" }
        val sicht = raum.ifEmpty { werte.filter { it.zeit >= start } }
        val mitFeuchte = raum.any { it.feuchte != null }
        val l = 30 * d; val r = width - (if (mitFeuchte) 30 else 6) * d; val o = 8 * d; val u = height - 18 * d
        if (sicht.isEmpty()) { c.drawText("Noch keine Temperaturen", l + 8 * d, (o + u) / 2, text); return }
        var min = sicht.minOf { it.temp }.toInt() - 1f; var max = sicht.maxOf { it.temp }.toInt() + 2f
        if (max - min < 6) { val m = (max + min) / 2; min = m - 3; max = m + 3 }
        if (trocknung) { min = minOf(min, 14f); max = maxOf(max, 22f) }
        fun x(t: Long) = l + (r - l) * (t - start).toFloat() / (ende - start)
        fun y(v: Float) = u - (u - o) * (v - min) / (max - min)
        if (trocknung) {
            c.drawRect(l, y(Growroom.TROCKEN_TEMP_ZIEL.endInclusive), r, y(Growroom.TROCKEN_TEMP_ZIEL.start), band)
            if (mitFeuchte) {
                fun yf0(v: Float) = u - (u - o) * v / 100f
                c.drawRect(l, yf0(Growroom.TROCKEN_FEUCHTE_ZIEL.endInclusive), r, yf0(Growroom.TROCKEN_FEUCHTE_ZIEL.start), feuchteBand)
            }
        }
        // Rasterlinien
        val schritt = if (max - min > 12) 4 else 2
        var g = (min.toInt() / schritt) * schritt.toFloat()
        while (g <= max) { if (g >= min) { c.drawLine(l, y(g), r, y(g), raster); c.drawText("${g.toInt()}°", 2 * d, y(g) + 4 * d, text) }; g += schritt }
        // Tage
        val k = Calendar.getInstance().apply { timeInMillis = start; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); add(Calendar.DAY_OF_MONTH, 1) }
        while (k.timeInMillis < ende) {
            val xx = x(k.timeInMillis); c.drawLine(xx, o, xx, u, raster)
            if (tage <= 14) c.drawText(tagFmt.format(k.time), xx + 2 * d, height - 4 * d, text)
            k.add(Calendar.DAY_OF_MONTH, 1)
        }
        // Linie (Lücken > 2 h nicht verbinden)
        val p = Path(); var vor: Growroom.Messwert? = null
        for (m in sicht) {
            if (vor == null || m.zeit - vor.zeit > 2 * 3_600_000L) p.moveTo(x(m.zeit), y(m.temp)) else p.lineTo(x(m.zeit), y(m.temp))
            vor = m
        }
        c.drawPath(p, linie)
        // einzelne Werte (ohne Nachbarn) als Punkt zeigen, sonst wären sie unsichtbar
        val punkt = Paint(linie).apply { style = Paint.Style.FILL }
        for ((i, m) in sicht.withIndex()) {
            val links = i > 0 && m.zeit - sicht[i - 1].zeit <= 2 * 3_600_000L
            val rechts = i < sicht.size - 1 && sicht[i + 1].zeit - m.zeit <= 2 * 3_600_000L
            if (!links && !rechts) c.drawCircle(x(m.zeit), y(m.temp), 3 * d, punkt)
        }
        if (mitFeuchte) {
            // Luftfeuchte 0–100 % auf der rechten Achse
            fun yf(v: Float) = u - (u - o) * v / 100f
            for (g2 in listOf(20, 40, 60, 80)) c.drawText("$g2%", width - 2 * d, yf(g2.toFloat()) + 4 * d, feuchteText)
            val pf = Path(); var vf: Growroom.Messwert? = null
            for (m in raum) {
                val f = m.feuchte ?: continue
                if (vf == null || m.zeit - vf.zeit > 2 * 3_600_000L) pf.moveTo(x(m.zeit), yf(f)) else pf.lineTo(x(m.zeit), yf(f))
                vf = m
            }
            c.drawPath(pf, feuchteLinie)
        }
    }
}

/** Reiter „Überwachung“: Growroom-Fotos und Temperatur vom Überwachungs-Handy (TrichomScope Mini) */
class UeberwachungActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var raumText: TextView
    private lateinit var tempText: TextView
    private lateinit var trockenText: TextView
    private lateinit var glasText: TextView

    private fun zeigeGlastest() {
        if (!::glasText.isInitialized) return
        val t = Growroom.laufenderGlastest(this)
        if (t == null) { glasText.text = "🫙 Glastest starten (Restfeuchte der Blüten prüfen)"; return }
        val st = Growroom.glasStand(this, t)
        val farben = intArrayOf(Color.rgb(124, 179, 66), Color.rgb(255, 193, 7), Color.rgb(239, 83, 80))
        val sb = android.text.SpannableStringBuilder()
        val h = st.stunden.toInt(); val min = ((st.stunden - h) * 60).toInt()
        sb.append("🫙 Glastest · ${t.pflanze} · seit ${h} h ${min} min\n")
        val l = st.letzte
        val f = l?.feuchte
        if (l == null || f == null || l.zeit < t.von + 20 * 60_000L) {
            sb.append("Noch keine Werte aus dem Glas – Abgleich mit dem Mini-Handy abwarten.")
        } else {
            sb.append("💧 %.0f %% (aw %.2f) · %.1f °C\n".format(f, f / 100f, l.temp))
            sb.append(when {
                st.eingependelt -> "Eingependelt ✓ (Schwankung %.1f %% in 2 h)\n".format(st.spanne2h ?: 0f)
                st.stunden < 6f -> "Pendelt sich noch ein – mindestens 6 h warten, besser 12–24 h.\n"
                else -> "Pendelt sich noch ein (Schwankung %.1f %% in 2 h).\n".format(st.spanne2h ?: 0f)
            })
            val (text, stufe) = Growroom.glasBewertung(f)
            val s0 = sb.length
            sb.append((if (st.eingependelt) "" else "vorläufig: ") + text)
            sb.setSpan(android.text.style.ForegroundColorSpan(farben[stufe]), s0, sb.length, 0)
            sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), s0, sb.length, 0)
        }
        sb.append("\nAntippen zum Beenden")
        glasText.text = sb
    }

    private fun glastestMenue() {
        val t = Growroom.laufenderGlastest(this)
        if (t == null) {
            val alle = Pflanzen.alle(this)
            if (alle.isEmpty()) return
            val trocknend = Growroom.trocknend(this)
            val sortiert = trocknend + alle.filter { it !in trocknend }
            AlertDialog.Builder(this).setTitle("Glastest – welche Pflanze?")
                .setItems(sortiert.toTypedArray()) { _, i ->
                    AlertDialog.Builder(this).setTitle("Glastest starten")
                        .setMessage("1. Einige Blüten von „${sortiert[i]}“ locker in ein Einmachglas (1–1,5 l, etwa ⅔–¾ voll).\n" +
                            "2. Das Govee-Thermometer dazulegen und das Glas fest verschließen.\n" +
                            "3. Glas an einen Ort mit gleichmäßiger Temperatur stellen (keine Sonne, keine Heizung).\n\n" +
                            "Nach 12–24 h ist der Wert aussagekräftig. Ziel: 55–62 % (Wasseraktivität 0,55–0,62).\n" +
                            "Während des Tests zählen die Govee-Werte nicht als Raumwerte.")
                        .setPositiveButton("Test starten") { _, _ -> Growroom.starteGlastest(this, sortiert[i]); zeige() }
                        .setNegativeButton("Abbrechen", null).show()
                }.show()
            return
        }
        AlertDialog.Builder(this).setTitle("Glastest · ${t.pflanze}")
            .setItems(arrayOf("✓ Beenden und Ergebnis speichern", "✗ Verwerfen", "Weiterlaufen lassen")) { _, i ->
                when (i) {
                    0 -> {
                        val g = Growroom.beendeGlastest(this, true)
                        val f = g?.feuchte
                        if (g != null && f != null) {
                            val stunden = (g.bis - g.von) / 3_600_000f
                            Pflanzen.neueNotiz(this, g.pflanze, java.time.LocalDate.now(), NotizArt.SONSTIGES,
                                "🫙 Glastest: %.0f %% (aw %.2f) nach %.0f h – %s".format(f, f / 100f, stunden, Growroom.glasBewertung(f).first))
                            Toast.makeText(this, "Ergebnis als Notiz bei „${g.pflanze}“ gespeichert", Toast.LENGTH_LONG).show()
                        } else Toast.makeText(this, "Keine Glaswerte vorhanden – nichts gespeichert", Toast.LENGTH_LONG).show()
                        zeige()
                    }
                    1 -> { Growroom.beendeGlastest(this, false); zeige() }
                }
            }.show()
    }

    /** Trocknungsmodus: Werte farbig bewerten und einen Hinweis zum Lüfter geben */
    private fun trockenBewertung(pflanzen: List<String>, w: Growroom.Messwert): CharSequence {
        val farben = intArrayOf(Color.rgb(124, 179, 66), Color.rgb(255, 193, 7), Color.rgb(239, 83, 80))
        val zeichen = arrayOf("✓", "~", "✗")
        val sb = android.text.SpannableStringBuilder("🌾 Trocknungsmodus · ${pflanzen.joinToString(", ")}\n")
        fun teil(t: String, stufe: Int) {
            val s = sb.length; sb.append(t)
            sb.setSpan(android.text.style.ForegroundColorSpan(farben[stufe]), s, sb.length, 0)
            sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), s, sb.length, 0)
        }
        val bt = Growroom.bewertung(w.temp, Growroom.TROCKEN_TEMP_ZIEL, Growroom.TROCKEN_TEMP_OK)
        teil("${zeichen[bt]} %.1f °C".format(w.temp), bt); sb.append("  (Ziel 16–20 °C)\n")
        val f = w.feuchte
        if (f != null) {
            val bf = Growroom.bewertung(f, Growroom.TROCKEN_FEUCHTE_ZIEL, Growroom.TROCKEN_FEUCHTE_OK)
            teil("${zeichen[bf]} %.0f %%".format(f), bf); sb.append("  (Ziel 55–62 %)\n")
            sb.append(when {
                f > 65f -> "Zu feucht – Schimmelgefahr: Lüfter höher stellen."
                f > 62f -> "Etwas feucht – Lüfter eine Stufe höher."
                f < 50f -> "Zu trocken – Lüfter runter, evtl. Schale Wasser in den Raum."
                f < 55f -> "Etwas trocken – Lüfter eine Stufe runter."
                w.temp > 22f -> "Zu warm – Terpene verfliegen. Raum kühler, wenn möglich."
                w.temp < 15f -> "Kühl – trocknet langsam, aber unbedenklich."
                else -> "Alles im Zielbereich."
            })
        }
        return sb
    }
    private lateinit var diagramm: TempDiagramm
    private lateinit var grossesBild: ZoomBild
    private lateinit var bildText: TextView
    private lateinit var leiste: LinearLayout
    private var tage = 7
    private val fmt = SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY)
    @Volatile private var arbeitet = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Navigation.zurueckZumMikroskop(this)
        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val text = ContextCompat.getColor(this, R.color.text)
        val text2 = ContextCompat.getColor(this, R.color.text2)
        val inhalt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        inhalt.addView(TextView(this).apply {
            this.text = "Überwachung · Growroom"; textSize = 20f
            setTextColor(ContextCompat.getColor(this@UeberwachungActivity, R.color.akzent))
        })
        status = TextView(this).apply { textSize = 13f; setTextColor(text2); setPadding(0, pad / 3, 0, pad / 2) }
        inhalt.addView(status)

        val knoepfe = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun knopf(t: String, gew: Float, f: () -> Unit) = knoepfe.addView(Button(this).apply { this.text = t; setOnClickListener { f() } },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, gew))
        knopf("↻ Abgleichen", 1.3f) { abgleichen() }
        knopf("📷 Foto jetzt", 1.2f) { fotoJetzt() }
        knopf("⚙", 0.5f) { einstellungen() }
        inhalt.addView(knoepfe)

        raumText = TextView(this).apply {
            textSize = 15f; setTextColor(text); setPadding(0, pad, 0, 0)
            setOnClickListener { raumWaehlen() }
        }
        inhalt.addView(raumText)

        glasText = TextView(this).apply {
            textSize = 14f; setTextColor(text); setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 10 * resources.displayMetrics.density; setColor(Color.argb(40, 79, 195, 247)) }
            setOnClickListener { glastestMenue() }
        }
        inhalt.addView(glasText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = pad / 2 })

        tempText = TextView(this).apply { textSize = 16f; setTextColor(text); setPadding(0, pad, 0, pad / 3) }
        inhalt.addView(tempText)
        trockenText = TextView(this).apply {
            textSize = 14f; setTextColor(text); setPadding(pad / 2, pad / 2, pad / 2, pad / 2); visibility = android.view.View.GONE
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 10 * resources.displayMetrics.density; setColor(Color.argb(40, 255, 167, 38)) }
        }
        inhalt.addView(trockenText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = pad / 2 })
        val tageZeile = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (t in listOf(1, 7, 30)) tageZeile.addView(TextView(this).apply {
            this.text = if (t == 1) "24 h" else "$t Tage"; textSize = 13f; setTextColor(text2)
            setPadding(0, 0, (16 * d).toInt(), (4 * d).toInt())
            setOnClickListener { tage = t; zeige() }
        })
        inhalt.addView(tageZeile)
        diagramm = TempDiagramm(this)
        inhalt.addView(diagramm, LinearLayout.LayoutParams(MATCH_PARENT, (170 * d).toInt()))
        inhalt.addView(TextView(this).apply {
            this.text = "Orange = Temperatur, blau = Luftfeuchte (Govee-Thermometer, auf dem Mini-Handy unter „Govee-Thermometer suchen“ wählen). " +
                "Ohne Thermometer wird die Akkutemperatur des Mini-Handys gezeigt – sie liegt meist einige Grad über der Raumtemperatur."
            textSize = 11f; setTextColor(text2); setPadding(0, pad / 3, 0, pad)
        })

        grossesBild = ZoomBild(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        inhalt.addView(grossesBild, LinearLayout.LayoutParams(MATCH_PARENT, (260 * d).toInt()))
        bildText = TextView(this).apply { textSize = 13f; setTextColor(text2); setPadding(0, pad / 3, 0, pad / 3) }
        inhalt.addView(bildText)
        leiste = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        inhalt.addView(HorizontalScrollView(this).apply { addView(leiste); isHorizontalScrollBarEnabled = false })
        inhalt.addView(TextView(this).apply {
            this.text = "Foto in der Leiste lange drücken = löschen"; textSize = 11f; setTextColor(text2); setPadding(0, pad / 3, 0, 0)
        })

        setContentView(Navigation.seite(this, ScrollView(this).apply { addView(inhalt) }, Bereich.UEBERWACHUNG))
    }

    override fun onResume() {
        super.onResume()
        zeige()
        // beim Öffnen automatisch abgleichen, wenn das letzte Mal > 10 min her ist
        if (System.currentTimeMillis() - Growroom.letzterAbgleich(this) > 10 * 60_000L) abgleichen(still = true)
    }

    private fun zeige() {
        val temps = Growroom.raumTemperaturen(this)
        zeigeGlastest()
        val raum = temps.filter { it.quelle == "govee" }
        val basis = raum.ifEmpty { temps }
        val letzte = basis.lastOrNull()
        val heute = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0) }.timeInMillis
        val tagesWerte = basis.filter { it.zeit >= heute }
        val trocknend = if (raum.isNotEmpty()) Growroom.trocknend(this) else emptyList()
        diagramm.trocknung = trocknend.isNotEmpty()
        trockenText.visibility = if (trocknend.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        if (trocknend.isNotEmpty() && letzte != null) trockenText.text = trockenBewertung(trocknend, letzte)
        tempText.text = buildString {
            append("🌡 " + (letzte?.let { "%.1f °C".format(it.temp) } ?: "–"))
            letzte?.feuchte?.let { f ->
                append("   💧 %.0f %%".format(f))
                if (trocknend.isEmpty()) append("   VPD %.2f kPa".format(Growroom.vpd(letzte.temp, f)))
            }
            if (raum.isEmpty() && letzte != null) append("  (Akku)")
            letzte?.let { append("\n${fmt.format(Date(it.zeit))}") }
            if (tagesWerte.isNotEmpty()) {
                append("\nHeute: %.1f–%.1f °C".format(tagesWerte.minOf { it.temp }, tagesWerte.maxOf { it.temp }))
                val fw = tagesWerte.mapNotNull { it.feuchte }
                if (fw.isNotEmpty()) append(" · %.0f–%.0f %%".format(fw.min(), fw.max()))
            }
        }
        diagramm.zeige(temps, tage)

        val fotos = Growroom.fotos(this)
        leiste.removeAllViews()
        val d = resources.displayMetrics.density
        for (f in fotos.reversed()) {
            val v = File(Growroom.vorschauOrdner(this), f.name)
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, 0, (6 * d).toInt(), 0)
                setOnClickListener { zeigeFoto(f) }
                setOnLongClickListener {
                    AlertDialog.Builder(this@UeberwachungActivity).setTitle("Foto löschen?")
                        .setMessage(SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(f.zeit)) +
                            "\nDas Foto wird hier und auf dem Überwachungs-Handy gelöscht.")
                        .setPositiveButton("Löschen") { _, _ ->
                            Growroom.loesche(this@UeberwachungActivity, f)
                            if (bildText.tag == f.name) bildText.tag = null
                            zeige()
                        }
                        .setNegativeButton("Abbrechen", null).show()
                    true
                }
            }
            box.addView(ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                BitmapFactory.decodeFile(v.absolutePath, BitmapFactory.Options().apply { inSampleSize = 4 })?.let { setImageBitmap(it) }
            }, LinearLayout.LayoutParams((96 * d).toInt(), (72 * d).toInt()))
            box.addView(TextView(this).apply {
                text = SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY).format(Date(f.zeit)); textSize = 10f
                setTextColor(ContextCompat.getColor(this@UeberwachungActivity, R.color.text2)); gravity = Gravity.CENTER
            })
            leiste.addView(box)
        }
        if (bildText.tag == null) fotos.lastOrNull()?.let { zeigeFoto(it) }
        if (fotos.isEmpty()) bildText.text = "Noch keine Fotos. TrichomScope Mini auf dem Überwachungs-Handy starten, dann ↻ Abgleichen."
        zeigeStatus()
    }

    private fun zeigeFoto(f: Growroom.Foto) {
        bildText.tag = f.name
        thread {
            // Original (falls gespeichert), sonst Vorschau
            val b = (if (f.gespeichert.isNotBlank()) Bildablage.lade(this, f.gespeichert, 2400) else null)
                ?: BitmapFactory.decodeFile(File(Growroom.vorschauOrdner(this), f.name).absolutePath)
            runOnUiThread {
                b?.let { grossesBild.setzeBild(it) }
                bildText.text = "📷 " + SimpleDateFormat("EEEE, dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(f.zeit))
            }
        }
    }

    private fun zeigeRaum() {
        val l = Growroom.imRaum(this)
        val f = SimpleDateFormat("dd.MM.", Locale.GERMANY)
        raumText.text = if (l.isEmpty()) "🌿 Im Raum: noch keine Pflanze zugeordnet  ✎"
            else "🌿 Im Raum: " + l.joinToString(", ") { "${it.pflanze} (seit ${f.format(Date(it.von))})" } + "  ✎"
    }

    /** Pflanzen im Raum wählen; neu hinzugekommene ab einem wählbaren Datum */
    private fun raumWaehlen() {
        val alle = Pflanzen.alle(this)
        if (alle.isEmpty()) return
        val drin = Growroom.imRaum(this).map { it.pflanze }.toSet()
        val wahl = BooleanArray(alle.size) { alle[it] in drin }
        AlertDialog.Builder(this).setTitle("Welche Pflanzen stehen im Raum?")
            .setMultiChoiceItems(alle.toTypedArray(), wahl) { _, i, an -> wahl[i] = an }
            .setPositiveButton("OK") { _, _ ->
                val neu = alle.filterIndexed { i, _ -> wahl[i] }.toSet()
                val hinzu = neu - drin
                if (hinzu.isEmpty()) { Growroom.setzeImRaum(this, neu, System.currentTimeMillis()); zeigeRaum(); return@setPositiveButton }
                val h = java.time.LocalDate.now()
                android.app.DatePickerDialog(this, { _, j, m, t ->
                    val seit = java.time.LocalDate.of(j, m + 1, t).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                    Growroom.setzeImRaum(this, neu, minOf(seit, System.currentTimeMillis()))
                    zeigeRaum()
                }, h.year, h.monthValue - 1, h.dayOfMonth).apply {
                    setTitle("Seit wann im Raum: ${hinzu.joinToString(", ")}?")
                    datePicker.maxDate = System.currentTimeMillis()
                }.show()
            }
            .setNegativeButton("Abbrechen", null).show()
    }

    private fun zeigeStatus(text: String? = null) {
        if (::raumText.isInitialized) zeigeRaum()
        val a = Growroom.adresse(this)
        val ab = Growroom.letzterAbgleich(this)
        status.text = text ?: buildString {
            append(if (a.isBlank()) "Überwachungs-Handy noch nicht gefunden" else "Überwachungs-Handy: $a")
            if (ab > 0) append(" · abgeglichen ${fmt.format(Date(ab))}")
            val p = Growroom.pflanze(this@UeberwachungActivity)
            append("\nFotos werden abgelegt unter: ${Bildablage.ortText(p.ifBlank { "Growroom" })}")
        }
    }

    /** Adresse prüfen bzw. im WLAN suchen, dann aktion(adresse) im Hintergrund */
    private fun mitVerbindung(still: Boolean, aktion: (String) -> Unit) {
        if (arbeitet) return
        arbeitet = true
        zeigeStatus("Verbinde …")
        thread {
            val gespeichert = Growroom.adresse(this)
            val ok = gespeichert.isNotBlank() && runCatching { Growroom.info(gespeichert) }.isSuccess
            if (ok) { runCatching { aktion(gespeichert) }.onFailure { fehler(it, still) }; arbeitet = false; return@thread }
            runOnUiThread {
                zeigeStatus("Suche Überwachungs-Handy im WLAN …")
                Growroom.suche(this) { gefunden ->
                    if (gefunden == null) {
                        arbeitet = false
                        zeigeStatus()
                        if (!still) AlertDialog.Builder(this).setTitle("Nicht gefunden")
                            .setMessage("Das Überwachungs-Handy wurde im WLAN nicht gefunden.\n\nLäuft TrichomScope Mini dort (\"Überwachung läuft\") und sind beide Handys im selben WLAN? " +
                                "Du kannst die Adresse auch von Hand eintragen (⚙) – sie steht in der Mini-App unter \"WLAN-Adresse\".")
                            .setPositiveButton("Adresse eingeben") { _, _ -> einstellungen() }
                            .setNegativeButton("OK", null).show()
                    } else {
                        Growroom.setzeAdresse(this, gefunden)
                        thread { runCatching { aktion(gefunden) }.onFailure { fehler(it, still) }; arbeitet = false }
                    }
                }
            }
        }
    }

    private fun fehler(e: Throwable, still: Boolean) = runOnUiThread {
        zeigeStatus()
        if (!still) Toast.makeText(this, "Verbindung fehlgeschlagen: ${e.message}", Toast.LENGTH_LONG).show()
    }

    private fun abgleichen(still: Boolean = false) = mitVerbindung(still) { a ->
        val (fotos, temps) = Growroom.abgleichen(this, a) { t -> runOnUiThread { zeigeStatus(t) } }
        runOnUiThread {
            zeige()
            if (!still || fotos > 0) Toast.makeText(this, "Abgeglichen: $fotos neue Fotos, $temps Messwerte", Toast.LENGTH_SHORT).show()
        }
    }

    private fun fotoJetzt() = mitVerbindung(false) { a ->
        Growroom.jetztFoto(a)
        runOnUiThread { zeigeStatus("Foto wird aufgenommen … in ca. 10 s abgleichen") }
        Thread.sleep(9000)
        Growroom.abgleichen(this, a) { t -> runOnUiThread { zeigeStatus(t) } }
        runOnUiThread { bildText.tag = null; zeige() }
    }

    private fun einstellungen() {
        val pflanzen = listOf("— eigener Ordner „Growroom“ —") + Pflanzen.alle(this)
        AlertDialog.Builder(this).setTitle("Überwachung")
            .setItems(arrayOf("WLAN-Adresse eingeben", "Im WLAN neu suchen", "Fotos zuordnen zu …")) { _, i ->
                when (i) {
                    0 -> {
                        val feld = EditText(this).apply { setText(Growroom.adresse(this@UeberwachungActivity)); hint = "z. B. 192.168.178.42:8765" }
                        AlertDialog.Builder(this).setTitle("Adresse des Überwachungs-Handys").setView(feld)
                            .setPositiveButton("OK") { _, _ ->
                                var t = feld.text.toString().trim()
                                if (t.isNotEmpty() && !t.contains(':')) t += ":8765"
                                Growroom.setzeAdresse(this, t); zeigeStatus(); abgleichen()
                            }.setNegativeButton("Abbrechen", null).show()
                    }
                    1 -> { Growroom.setzeAdresse(this, ""); abgleichen() }
                    else -> AlertDialog.Builder(this).setTitle("Neue Growroom-Fotos ablegen bei …")
                        .setItems(pflanzen.toTypedArray()) { _, j ->
                            Growroom.setzePflanze(this, if (j == 0) "" else pflanzen[j]); zeigeStatus()
                        }.show()
                }
            }.show()
    }
}
