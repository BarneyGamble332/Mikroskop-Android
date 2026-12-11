package de.bernhard.trichom

import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/** Regler für die Erkennung. Änderungen gelten sofort (Live-Bild und Ergebnisansicht). */
class EinstellungenActivity : AppCompatActivity() {

    private var p = Parameter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Einstellungen.lade(this)
        aufbauen()
    }

    override fun onResume() { super.onResume(); aufbauen() }   // nach Rückkehr aus den Berechtigungen

    private fun aufbauen() {
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val inhalt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        val text = ContextCompat.getColor(this, R.color.text)
        val text2 = ContextCompat.getColor(this, R.color.text2)

        inhalt.addView(TextView(this).apply {
            this.text = "Einstellungen"; textSize = 20f
            setTextColor(ContextCompat.getColor(this@EinstellungenActivity, R.color.akzent))
        })

        fun regler(titel: String, erklaerung: String, min: Float, max: Float, wert: Float,
                   anzeige: (Float) -> String, setzen: (Float) -> Unit) {
            val kopf = TextView(this).apply { textSize = 16f; setTextColor(text); setPadding(0, pad, 0, 0) }
            val sb = SeekBar(this).apply { this.max = 100; progress = (((wert - min) / (max - min)) * 100).roundToInt() }
            fun zeigen(v: Float) { kopf.text = "$titel: ${anzeige(v)}" }
            zeigen(wert)
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, pr: Int, vomNutzer: Boolean) {
                    val v = min + (max - min) * pr / 100f
                    zeigen(v); setzen(v); Einstellungen.speichere(this@EinstellungenActivity, p)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
            inhalt.addView(kopf)
            inhalt.addView(TextView(this).apply { this.text = erklaerung; textSize = 13f; setTextColor(text2) })
            inhalt.addView(sb)
        }

        regler("Empfindlichkeit", "Die Kopfgröße erkennt die App selbst. Niedriger = auch schwächere Köpfe zählen, höher = nur deutliche.",
            0.1f, 0.7f, p.schwelle, { "%.2f".format(it) }) { p = p.copy(schwelle = it) }
        regler("Schärfeschwelle", "Nur Bildbereiche mit genug Schärfe werden gezählt.",
            0.02f, 0.5f, p.schaerfe, { "%.2f".format(it) }) { p = p.copy(schaerfe = it) }
        regler("Milchig ab Helligkeit", "Helligkeit (L*, 0–100), ab der ein Kopf als milchig gilt.",
            50f, 95f, p.milchL, { "%.0f".format(it) }) { p = p.copy(milchL = it) }
        regler("Milchig: Abstand zur Umgebung", "Wie viel heller als der Hintergrund ein milchiger Kopf ist.",
            0f, 30f, p.milchKontrast, { "%.0f".format(it) }) { p = p.copy(milchKontrast = it) }
        regler("Bernstein ab Gelbwert", "Gelb-/Orange-Anteil (b*), ab dem ein Kopf als bernstein gilt.",
            8f, 50f, p.amberB, { "%.0f".format(it) }) { p = p.copy(amberB = it) }

        // Auto-Serie
        var ziel = Einstellungen.serieZiel(this).toFloat()
        regler("Bilder pro Auto-Serie", "Mehr Bilder = geringere Streuung, dauert länger.",
            3f, 20f, ziel, { "%.0f".format(it) }) { ziel = it; Einstellungen.setzeSerieZiel(this@EinstellungenActivity, it.roundToInt()) }
        regler("Auto-Serie: Mindestschärfe", "Im Vergleich zum schärfsten Bild seit dem Verbinden. Höher = nur sehr scharfe Bilder.",
            0.4f, 0.95f, Einstellungen.autoSchaerfe(this), { "%.0f %%".format(it * 100) }) {
            Einstellungen.setzeAutoSchaerfe(this@EinstellungenActivity, it)
        }

        inhalt.addView(SwitchCompat(this).apply {
            this.text = "Unscharfe Bereiche ignorieren"; isChecked = p.schaerfeFilter; setTextColor(text)
            setPadding(0, pad, 0, 0)
            setOnCheckedChangeListener { _, an -> p = p.copy(schaerfeFilter = an); Einstellungen.speichere(this@EinstellungenActivity, p) }
        })

        // PC-Abgleich (Linux)
        inhalt.addView(Button(this).apply {
            this.text = "💻 PC-Abgleich (Linux)"
            setOnClickListener { startActivity(android.content.Intent(this@EinstellungenActivity, PcAbgleichActivity::class.java)) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad })

        // Speicherort
        inhalt.addView(TextView(this).apply {
            this.text = "📁 Speicherort der Bilder"; textSize = 16f; setTextColor(text); setPadding(0, pad * 2, 0, 0)
        })
        val voll = Bildablage.vollzugriff()
        inhalt.addView(TextView(this).apply {
            this.text = if (voll) "Eigene Dateien → Interner Speicher → TrichomScope → <Pflanze>"
                else "Bilder/TrichomScope/<Pflanze> (für einen eigenen Ordner in Eigene Dateien fehlt die Berechtigung „Zugriff auf alle Dateien“)"
            textSize = 13f; setTextColor(text2)
        })
        if (!voll && android.os.Build.VERSION.SDK_INT >= 30) inhalt.addView(Button(this).apply {
            this.text = "Berechtigung erteilen"
            setOnClickListener { Speicherort.berechtigungOeffnen(this@EinstellungenActivity) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        inhalt.addView(Button(this).apply {
            this.text = "🔍 Bilder-Ablage prüfen"
            setOnClickListener {
                val t = BilderCheck.bericht(this@EinstellungenActivity)
                androidx.appcompat.app.AlertDialog.Builder(this@EinstellungenActivity).setTitle("Bilder-Ablage")
                    .setMessage(t)
                    .setPositiveButton("Text kopieren") { _, _ ->
                        val cm = getSystemService(android.content.ClipboardManager::class.java)
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("Bilder-Ablage", t))
                        android.widget.Toast.makeText(this@EinstellungenActivity, "Kopiert", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    .setNeutralButton("Neu einlesen") { _, _ ->
                        val n = BilderCheck.neuMelden(this@EinstellungenActivity)
                        android.widget.Toast.makeText(this@EinstellungenActivity, "$n Dateien neu gemeldet", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Schließen", null).show()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val alt = Speicherort.anzahlAlt(this)
        if (alt > 0) inhalt.addView(TextView(this).apply {
            this.text = "⚠ $alt Bilder liegen noch an einem alten Ort" + (Speicherort.anzahlIntern(this@EinstellungenActivity).let { i ->
                if (i > 0) " ($i davon nur im App-Speicher, im Dateimanager unsichtbar)" else "" }) + "."
            textSize = 13f; setTextColor(text); setPadding(0, pad / 2, 0, 0)
        })
        if (alt > 0) inhalt.addView(Button(this).apply {
            this.text = "Alle Bilder in den Ordner der Pflanzen verschieben"
            setOnClickListener {
                isEnabled = false; this.text = "Ziehe um …"
                Thread {
                    val n = runCatching { Speicherort.umziehen(this@EinstellungenActivity) }.getOrDefault(0)
                    runOnUiThread {
                        android.widget.Toast.makeText(this@EinstellungenActivity, "$n Bilder verschoben", android.widget.Toast.LENGTH_LONG).show()
                        aufbauen()
                    }
                }.start()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Lernen
        val gelernt = Lernen.anzahl(this)
        inhalt.addView(TextView(this).apply {
            this.text = "🧠 Aus Korrekturen lernen"; textSize = 16f; setTextColor(text); setPadding(0, pad * 2, 0, 0)
        })
        inhalt.addView(TextView(this).apply {
            val mod = Lernen.modell
            this.text = "Gelernt: ${gelernt[Klasse.KLAR] ?: 0} klar · ${gelernt[Klasse.MILCHIG] ?: 0} milchig · ${gelernt[Klasse.BERNSTEIN] ?: 0} bernstein.\n" +
                (if (mod != null) "Die Einstufung nutzt deine Beispiele." + (if (!mod.kennt(Klasse.BERNSTEIN)) " Bernstein noch nach Regel (zu wenige Beispiele)." else "")
                 else "Noch aus: je mindestens ${Lernen.MIN_JE_KLASSE} korrigierte klare und milchige Köpfe. Bis dahin gelten die Regler unten.") +
                "\nIm Ergebnisbild Kreise antippen, um die Einstufung zu korrigieren – beim Speichern wird gelernt."
            textSize = 13f; setTextColor(text2)
        })
        inhalt.addView(SwitchCompat(this).apply {
            this.text = "Gelernte Einstufung verwenden"; isChecked = Lernen.aktiv(this@EinstellungenActivity); setTextColor(text)
            setPadding(0, pad / 2, 0, 0)
            setOnCheckedChangeListener { _, an -> Lernen.setzeAktiv(this@EinstellungenActivity, an); aufbauen() }
        })
        if (gelernt.isNotEmpty()) inhalt.addView(Button(this).apply {
            this.text = "Gelerntes löschen"
            setOnClickListener {
                androidx.appcompat.app.AlertDialog.Builder(this@EinstellungenActivity).setTitle("Alle Lernbeispiele löschen?")
                    .setPositiveButton("Löschen") { _, _ -> Lernen.loeschen(this@EinstellungenActivity); aufbauen() }
                    .setNegativeButton("Abbrechen", null).show()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Maßstab
        val mmB = Massstab.mmBreite(this)
        inhalt.addView(TextView(this).apply {
            this.text = "📏 Maßstab"; textSize = 16f; setTextColor(text); setPadding(0, pad * 2, 0, 0)
        })
        inhalt.addView(TextView(this).apply {
            this.text = if (mmB > 0) "Bildbreite = %.2f mm (festgelegt am %s). Gilt nur bei gleichem Abstand/Zoom.".format(
                mmB, java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.GERMANY).format(java.util.Date(Massstab.zeit(this@EinstellungenActivity))))
            else "Noch nicht festgelegt. Lineal oder Millimeterpapier mit dem Mikroskop messen (MESSEN), " +
                "dann in der Ergebnisansicht 📏 tippen und zwei Striche mit bekanntem Abstand antippen."
            textSize = 13f; setTextColor(text2)
        })
        if (mmB > 0) {
            val ref = Massstab.kopfRef(this)
            inhalt.addView(TextView(this).apply {
                this.text = "Zoomerkennung: " + (if (ref > 0f)
                    "Referenz-Kopfgröße gesetzt (%.0f µm). Weicht die Kopfgröße um mehr als 25 %% ab, warnt die App.".format(ref * mmB * 1000f)
                    else "Die nächste gespeicherte Messung (mind. ${Massstab.MIN_KOEPFE} Köpfe) wird zur Referenz.")
                textSize = 13f; setTextColor(text2); setPadding(0, pad / 2, 0, 0)
            })
            inhalt.addView(SwitchCompat(this).apply {
                this.text = "Maßstab bei erkanntem Zoom automatisch anpassen (Schätzung über die Kopfgröße)"
                isChecked = Massstab.nachfuehren(this@EinstellungenActivity); setTextColor(text)
                setPadding(0, pad / 2, 0, 0)
                setOnCheckedChangeListener { _, an -> Massstab.setzeNachfuehren(this@EinstellungenActivity, an) }
            })
            if (ref > 0f) inhalt.addView(Button(this).apply {
                this.text = "Referenz-Kopfgröße neu festlegen"
                setOnClickListener { Massstab.loescheKopfRef(this@EinstellungenActivity); aufbauen() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        if (mmB > 0) inhalt.addView(Button(this).apply {
            this.text = "Maßstab löschen"
            setOnClickListener { Massstab.loesche(this@EinstellungenActivity); aufbauen() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        inhalt.addView(Button(this).apply {
            this.text = "Auf Standardwerte zurücksetzen"
            setOnClickListener {
                Einstellungen.zuruecksetzen(this@EinstellungenActivity)
                p = Einstellungen.lade(this@EinstellungenActivity)
                aufbauen()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad })

        inhalt.addView(TextView(this).apply {
            this.text = "Tipp zum Kalibrieren: Ein Bild mit eindeutig klaren und eindeutig milchigen Köpfen laden, " +
                "dann die Regler so einstellen, dass die Farben der Kreise stimmen. Für vergleichbare Messreihen " +
                "danach nichts mehr verändern und immer gleich beleuchten."
            textSize = 13f; setTextColor(text2); setPadding(0, pad, 0, 0)
        })

        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(inhalt) })
    }
}
