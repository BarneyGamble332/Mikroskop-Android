package de.bernhard.trichom

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class VerlaufActivity : AppCompatActivity() {

    private lateinit var auswahl: Spinner
    private lateinit var diagramm: VerlaufDiagramm
    private lateinit var liste: ListView
    private var gezeigt: List<Messung> = emptyList()
    private val fmt = SimpleDateFormat("dd.MM.yyyy  HH:mm", Locale.GERMANY)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val wurzel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setPadding(pad, pad, pad, pad)
        }
        wurzel.addView(TextView(this).apply {
            text = "Verlauf"; textSize = 20f
            setTextColor(ContextCompat.getColor(this@VerlaufActivity, R.color.akzent))
        })
        auswahl = Spinner(this)
        wurzel.addView(auswahl)
        diagramm = VerlaufDiagramm(this)
        wurzel.addView(diagramm, LinearLayout.LayoutParams(MATCH_PARENT, (200 * d).toInt()))
        wurzel.addView(TextView(this).apply {
            text = "Antippen: Bild ansehen · Lange drücken: löschen"; textSize = 12f
            setTextColor(ContextCompat.getColor(this@VerlaufActivity, R.color.text2))
            setPadding(0, pad / 2, 0, pad / 2)
        })
        liste = ListView(this)
        wurzel.addView(liste, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        wurzel.addView(Button(this).apply { text = "Als CSV teilen"; setOnClickListener { teileCsv() } },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setContentView(wurzel)

        auswahl.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = aktualisiere()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        liste.setOnItemClickListener { _, _, pos, _ ->
            val m = gezeigt[pos]
            startActivity(Intent(this, ErgebnisActivity::class.java)
                .putExtra(ErgebnisActivity.PFAD, m.bild)
                .putExtra(ErgebnisActivity.NUR_ANSEHEN, true)
                .putExtra("text", zeile(m)))
        }
        liste.setOnItemLongClickListener { _, _, pos, _ ->
            val m = gezeigt[pos]
            AlertDialog.Builder(this).setTitle("Messung löschen?")
                .setMessage("${m.pflanze}, ${fmt.format(Date(m.zeit))}\nDas Bild wird ebenfalls gelöscht.")
                .setPositiveButton("Löschen") { _, _ -> Messungen.loesche(this, m.id); fuelleAuswahl() }
                .setNegativeButton("Abbrechen", null).show()
            true
        }
        fuelleAuswahl()
    }

    private fun fuelleAuswahl() {
        val pflanzen = Messungen.pflanzen(this)
        val eintraege = listOf("Alle Pflanzen") + pflanzen
        val vorher = auswahl.selectedItem as? String
        auswahl.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, eintraege)
        val ziel = vorher ?: Einstellungen.pflanze(this)
        val i = eintraege.indexOf(ziel)
        if (i >= 0) auswahl.setSelection(i)
        aktualisiere()
    }

    private fun aktualisiere() {
        val p = auswahl.selectedItem as? String
        val alle = Messungen.alle(this)
        gezeigt = (if (p == null || p == "Alle Pflanzen") alle else alle.filter { it.pflanze == p }).reversed()
        diagramm.zeige(if (p == null || p == "Alle Pflanzen") emptyList() else gezeigt)
        if (p == "Alle Pflanzen" && alle.isNotEmpty()) diagramm.zeige(alle)
        liste.adapter = object : BaseAdapter() {
            override fun getCount() = gezeigt.size
            override fun getItem(i: Int) = gezeigt[i]
            override fun getItemId(i: Int) = gezeigt[i].id
            override fun getView(i: Int, alt: View?, eltern: ViewGroup?): View {
                val t = (alt as? TextView) ?: TextView(this@VerlaufActivity).apply {
                    textSize = 14f; setPadding(8, 18, 8, 18)
                    setTextColor(ContextCompat.getColor(this@VerlaufActivity, R.color.text))
                }
                t.text = zeile(gezeigt[i])
                return t
            }
        }
    }

    private fun zeile(m: Messung) = buildString {
        append("${fmt.format(Date(m.zeit))} · ${m.pflanze} · ${m.n} Köpfe\n")
        append("klar %.0f %%  ·  milchig %.0f %%  ·  bernstein %.0f %%".format(
            m.prozent(m.klar), m.prozent(m.milchig), m.prozent(m.bernstein)))
        if (m.notiz.isNotEmpty()) append("\n${m.notiz}")
    }

    private fun teileCsv() {
        val f = Messungen.alsCsv(this)
        val uri = FileProvider.getUriForFile(this, "$packageName.dateien", f)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"; putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Messungen teilen"))
    }
}
