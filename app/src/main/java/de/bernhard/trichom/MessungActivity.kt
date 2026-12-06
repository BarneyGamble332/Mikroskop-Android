package de.bernhard.trichom

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.LruCache
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Alle Bilder einer Messung (Einzelbild, Auto-Serie, Papier-Messung) – antippen zum Nachbearbeiten. */
class MessungActivity : AppCompatActivity() {

    companion object { const val ID = "id" }

    private var id = -1L
    private val vorschauen = LruCache<String, Bitmap>(40)
    private val fmt = SimpleDateFormat("dd.MM.yyyy  HH:mm", Locale.GERMANY)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getLongExtra(ID, -1L)
    }

    override fun onResume() {
        super.onResume()
        vorschauen.evictAll()   // markierte Bilder können sich geändert haben
        aufbauen()
    }

    private fun aufbauen() {
        val m = Messungen.alle(this).firstOrNull { it.id == id } ?: run { finish(); return }
        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val text = ContextCompat.getColor(this, R.color.text)
        val text2 = ContextCompat.getColor(this, R.color.text2)
        val inhalt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        inhalt.addView(TextView(this).apply {
            this.text = "🌿 ${m.pflanze} · ${fmt.format(Date(m.zeit))}"; textSize = 18f
            setTextColor(ContextCompat.getColor(this@MessungActivity, R.color.akzent))
        })
        inhalt.addView(TextView(this).apply {
            this.text = buildString {
                if (m.notiz.isNotBlank()) append(m.notiz + "\n")
                append("${m.n} Köpfe · klar %.0f %% · milchig %.0f %% · bernstein %.0f %%".format(
                    m.prozent(m.klar), m.prozent(m.milchig), m.prozent(m.bernstein)))
                if (m.dichte >= 0) append("\n%.0f Köpfe/mm²".format(m.dichte))
                append("\n\nBild antippen = nachbearbeiten · lange drücken = Bild löschen. Die Gesamtwerte werden danach neu berechnet.")
            }
            textSize = 14f; setTextColor(text); setPadding(0, pad / 2, 0, pad)
        })

        val paare = m.bildPaare()
        var reihe: LinearLayout? = null
        paare.forEachIndexed { i, (markiert, _) ->
            if (i % 2 == 0) {
                reihe = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                inhalt.addView(reihe)
            }
            val gespeichert = ErgebnisDatei.lade(m.ergebnisse.getOrNull(i))
            val zelle = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding((4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (8 * d).toInt())
                isClickable = true
                setOnClickListener { oeffne(m, i) }
                setOnLongClickListener { bildLoeschen(m, i); true }
            }
            val bild = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF000000.toInt()) }
            zelle.addView(bild, LinearLayout.LayoutParams(MATCH_PARENT, (130 * d).toInt()))
            zelle.addView(TextView(this).apply {
                this.text = "Bild ${i + 1}" + (gespeichert?.let { e ->
                    " · ${e.n} Köpfe\nm %.0f %% · k %.0f %% · b %.0f %%".format(
                        e.prozent(Klasse.MILCHIG), e.prozent(Klasse.KLAR), e.prozent(Klasse.BERNSTEIN))
                } ?: "\n(noch keine gespeicherte Erkennung)")
                textSize = 12f; setTextColor(text2); gravity = Gravity.START
            })
            reihe!!.addView(zelle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            vorschauen.get(markiert)?.let { bild.setImageBitmap(it) } ?: thread {
                val b = Bildablage.lade(this, markiert, 500) ?: return@thread
                vorschauen.put(markiert, b)
                runOnUiThread { bild.setImageBitmap(b) }
            }
        }
        if (paare.size % 2 == 1) reihe?.addView(android.view.View(this), LinearLayout.LayoutParams(0, 1, 1f))

        inhalt.addView(android.widget.Button(this).apply {
            this.text = "🗑 Ganze Messung löschen"
            setOnClickListener {
                androidx.appcompat.app.AlertDialog.Builder(this@MessungActivity).setTitle("Messung löschen?")
                    .setMessage("${paare.size} Bild(er) samt Originalen und Werten werden endgültig gelöscht.")
                    .setPositiveButton("Löschen") { _, _ -> Messungen.loesche(this@MessungActivity, m.id); finish() }
                    .setNegativeButton("Abbrechen", null).show()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad })

        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(inhalt) })
    }

    private fun bildLoeschen(m: Messung, i: Int) {
        val letztes = m.bildPaare().size <= 1
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Bild ${i + 1} löschen?")
            .setMessage(if (letztes) "Es ist das einzige Bild – die ganze Messung wird gelöscht."
                else "Das Bild (mit Original) wird gelöscht, die Gesamtwerte der Messung werden aus den übrigen Bildern neu berechnet.")
            .setPositiveButton("Löschen") { _, _ ->
                thread {
                    val neu = runCatching { MessungBearbeiten.entferneBild(this, m.id, i) }.getOrNull()
                    runOnUiThread { if (neu == null) finish() else { vorschauen.evictAll(); aufbauen() } }
                }
            }
            .setNegativeButton("Abbrechen", null).show()
    }

    private fun oeffne(m: Messung, i: Int) {
        val q = MessungBearbeiten.quelle(m, i)
        if (q.isBlank()) return
        startActivity(Intent(this, ErgebnisActivity::class.java)
            .putExtra(ErgebnisActivity.PFAD, q)
            .putExtra(ErgebnisActivity.MESSUNG, m.id)
            .putExtra(ErgebnisActivity.INDEX, i))
    }
}
