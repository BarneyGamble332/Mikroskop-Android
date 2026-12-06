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
import android.graphics.Bitmap
import android.util.LruCache
import android.widget.Button
import android.widget.ImageView
import kotlin.concurrent.thread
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
    private lateinit var diagrammScroll: android.widget.HorizontalScrollView
    private lateinit var liste: ListView
    private var gezeigt: List<Messung> = emptyList()
    private val fmt = SimpleDateFormat("dd.MM.yyyy  HH:mm", Locale.GERMANY)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val wurzel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad)
        }
        wurzel.addView(TextView(this).apply {
            text = "Auswertung"; textSize = 20f
            setTextColor(ContextCompat.getColor(this@VerlaufActivity, R.color.akzent))
        })
        auswahl = Spinner(this)
        wurzel.addView(auswahl)
        diagramm = VerlaufDiagramm(this)
        diagramm.phase = { m ->
            Pflanzen.info(this, m.pflanze)?.phaseAm(
                java.time.Instant.ofEpochMilli(m.zeit).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            )?.let { (p, t) -> phasenWoche(p, t) }
        }
        diagrammScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(diagramm, android.widget.FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        }
        wurzel.addView(diagrammScroll, LinearLayout.LayoutParams(MATCH_PARENT, (220 * d).toInt()))
        wurzel.addView(TextView(this).apply {
            val sp = android.text.SpannableStringBuilder()
            for (k in listOf(Klasse.KLAR, Klasse.MILCHIG, Klasse.BERNSTEIN)) {
                val st = sp.length; sp.append("■ ${k.anzeige}   ")
                sp.setSpan(android.text.style.ForegroundColorSpan(Zeichnen.farbe(k)), st, st + 1, 0)
            }
            sp.append("(Prozent je Messung)")
            text = sp; textSize = 12f; setTextColor(ContextCompat.getColor(this@VerlaufActivity, R.color.text2))
        })
        wurzel.addView(TextView(this).apply {
            text = "Antippen: alle Bilder ansehen und nachbearbeiten · Lange drücken: Pflanze ändern oder löschen"; textSize = 12f
            setTextColor(ContextCompat.getColor(this@VerlaufActivity, R.color.text2))
            setPadding(0, pad / 2, 0, pad / 2)
        })
        liste = ListView(this)
        wurzel.addView(liste, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        wurzel.addView(Button(this).apply { text = "Als CSV teilen"; setOnClickListener { teileCsv() } },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setContentView(Navigation.seite(this, wurzel, Bereich.AUSWERTUNG))
        Navigation.zurueckZumMikroskop(this)

        auswahl.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = aktualisiere()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        liste.setOnItemClickListener { _, _, pos, _ ->
            val m = gezeigt[pos]
            if (m.istFoto) startActivity(Intent(this, ErgebnisActivity::class.java)
                .putExtra(ErgebnisActivity.PFAD, m.bild)
                .putExtra(ErgebnisActivity.NUR_ANSEHEN, true)
                .putExtra("text", zeile(m)))
            else startActivity(Intent(this, MessungActivity::class.java).putExtra(MessungActivity.ID, m.id))
        }
        liste.setOnItemLongClickListener { _, _, pos, _ ->
            val m = gezeigt[pos]
            val art = if (m.istFoto) "Foto" else "Messung"
            AlertDialog.Builder(this).setTitle("$art · ${m.pflanze}")
                .setItems(arrayOf("Andere Pflanze zuordnen", "Löschen")) { _, i ->
                    if (i == 0) {
                        val andere = Pflanzen.alle(this).filter { it != m.pflanze }
                        if (andere.isEmpty()) {
                            android.widget.Toast.makeText(this, "Keine andere Pflanze angelegt", android.widget.Toast.LENGTH_SHORT).show()
                        } else AlertDialog.Builder(this).setTitle("Zuordnen zu …")
                            .setItems(andere.map { "🌿 $it" }.toTypedArray()) { _, j ->
                                val ziel = andere[j]
                                m.alleBilder.forEach { Bildablage.verschiebe(this, it, ziel) }
                                Messungen.aendere(this, m.copy(pflanze = ziel))
                                fuelleAuswahl()
                            }.show()
                    } else {
                        AlertDialog.Builder(this).setTitle("$art löschen?")
                            .setMessage("${m.pflanze}, ${fmt.format(Date(m.zeit))}\nDie Bilder werden ebenfalls gelöscht.")
                            .setPositiveButton("Löschen") { _, _ -> Messungen.loesche(this, m.id); fuelleAuswahl() }
                            .setNegativeButton("Abbrechen", null).show()
                    }
                }.show()
            true
        }
        fuelleAuswahl()
    }

    override fun onResume() {
        super.onResume()
        // beim Zurückkehren über die Leiste neue Messungen/Pflanzen zeigen
        if (::auswahl.isInitialized) fuelleAuswahl(Pflanzen.aktiv(this))
    }

    private fun fuelleAuswahl(bevorzugt: String? = null) {
        val pflanzen = (Pflanzen.alle(this) + Messungen.pflanzen(this)).distinct()
        val eintraege = listOf("Alle Pflanzen") + pflanzen
        val vorher = auswahl.selectedItem as? String
        auswahl.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, eintraege)
        val ziel = bevorzugt ?: vorher ?: Pflanzen.aktiv(this)
        val i = eintraege.indexOf(ziel)
        if (i >= 0) auswahl.setSelection(i)
        aktualisiere()
    }

    private fun aktualisiere() {
        val p = auswahl.selectedItem as? String
        val alle = Messungen.alle(this)
        gezeigt = (if (p == null || p == "Alle Pflanzen") alle else alle.filter { it.pflanze == p }).reversed()
        diagramm.zeige(gezeigt.filter { !it.istFoto })
        // neueste Messungen sichtbar
        diagrammScroll.post { diagrammScroll.fullScroll(android.view.View.FOCUS_RIGHT) }
        val d = resources.displayMetrics.density
        liste.adapter = object : BaseAdapter() {
            override fun getCount() = gezeigt.size
            override fun getItem(i: Int) = gezeigt[i]
            override fun getItemId(i: Int) = gezeigt[i].id
            override fun getView(i: Int, alt: View?, eltern: ViewGroup?): View {
                val zeileV = (alt as? LinearLayout) ?: LinearLayout(this@VerlaufActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
                    addView(ImageView(this@VerlaufActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP },
                        LinearLayout.LayoutParams((64 * d).toInt(), (64 * d).toInt()).apply { marginEnd = (10 * d).toInt() })
                    addView(TextView(this@VerlaufActivity).apply {
                        textSize = 14f; setTextColor(ContextCompat.getColor(this@VerlaufActivity, R.color.text))
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                }
                val m = gezeigt[i]
                val bildV = zeileV.getChildAt(0) as ImageView
                (zeileV.getChildAt(1) as TextView).text = zeile(m)
                bildV.tag = m.bild
                val cached = vorschauen.get(m.bild)
                bildV.setImageBitmap(cached)
                if (cached == null) thread {
                    val b = Bildablage.vorschau(this@VerlaufActivity, m.bild) ?: return@thread
                    vorschauen.put(m.bild, b)
                    runOnUiThread { if (bildV.tag == m.bild) bildV.setImageBitmap(b) }
                }
                return zeileV
            }
        }
    }

    private val vorschauen = LruCache<String, Bitmap>(80)

    private fun zeile(m: Messung) = buildString {
        if (m.istFoto) {
            append("${fmt.format(Date(m.zeit))} · ${m.pflanze}\n📷 Foto")
            if (m.notiz.isNotEmpty()) append("\n${m.notiz}")
            return@buildString
        }
        val bilder = m.bildPaare().size
        append("${fmt.format(Date(m.zeit))} · ${m.pflanze} · ${m.n} Köpfe" + (if (bilder > 1) " · $bilder Bilder" else "") + "\n")
        append("klar %.0f %%  ·  milchig %.0f %%  ·  bernstein %.0f %%".format(
            m.prozent(m.klar), m.prozent(m.milchig), m.prozent(m.bernstein)))
        if (m.dichte >= 0) append("\n%.0f Köpfe/mm²".format(m.dichte) + (if (m.kopfUm > 0) " · Ø %.0f µm".format(m.kopfUm) else ""))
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
