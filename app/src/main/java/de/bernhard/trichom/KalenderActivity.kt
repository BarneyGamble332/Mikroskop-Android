package de.bernhard.trichom

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Wochenkalender: je Tag alle Pflanzen mit Phase und Tageszähler, Notizen und Messungen. */
class KalenderActivity : AppCompatActivity() {

    /** Montag der angezeigten Woche */
    private var woche: LocalDate = montag(LocalDate.now())

    private fun montag(t: LocalDate) = t.minusDays((t.dayOfWeek.value - 1).toLong())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("woche")?.let { woche = LocalDate.parse(it) }
        Navigation.zurueckZumMikroskop(this)
    }

    override fun onResume() { super.onResume(); aufbauen() }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("woche", woche.toString()) }

    private fun tagVon(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

    private fun aufbauen() {
        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val text = ContextCompat.getColor(this, R.color.text)
        val text2 = ContextCompat.getColor(this, R.color.text2)
        val flaeche = ContextCompat.getColor(this, R.color.flaeche)
        val akzent = ContextCompat.getColor(this, R.color.akzent)
        val pflanzen = Pflanzen.infos(this)
        val messungen = Messungen.alle(this).groupBy { tagVon(it.zeit) to it.pflanze }
        val heute = LocalDate.now()
        val kurz = java.time.format.DateTimeFormatter.ofPattern("dd.MM.")

        val inhalt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        // Kopf: ◀ KW 49 · 30.11.–06.12. ▶
        val kw = woche.get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR)
        val kopf = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        kopf.addView(Button(this).apply { this.text = "◀"; setOnClickListener { woche = woche.minusWeeks(1); aufbauen() } })
        kopf.addView(TextView(this).apply {
            this.text = "KW $kw\n${woche.format(kurz)} – ${woche.plusDays(6).format(NotizDialog.fmt)}"
            textSize = 17f; gravity = Gravity.CENTER; setTextColor(akzent)
            setOnClickListener { woche = montag(LocalDate.now()); aufbauen() }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        kopf.addView(Button(this).apply { this.text = "▶"; setOnClickListener { woche = woche.plusWeeks(1); aufbauen() } })
        inhalt.addView(kopf)
        if (woche != montag(heute)) inhalt.addView(TextView(this).apply {
            this.text = "↩ zur aktuellen Woche"; textSize = 13f; setTextColor(text2); gravity = Gravity.CENTER
            setPadding(0, 0, 0, pad / 2)
            setOnClickListener { woche = montag(LocalDate.now()); aufbauen() }
        })

        for (i in 0..6) {
            val t = woche.plusDays(i.toLong())
            val tagBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(if (t == heute) 0xFF243424.toInt() else flaeche)
                setPadding(pad, pad / 2, pad, pad / 2)
            }
            // Tageskopf -> Details / Notiz für diesen Tag
            tagBox.addView(TextView(this).apply {
                this.text = t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.GERMANY) + " " + t.format(kurz) +
                    (if (t == heute) "  · heute" else "")
                textSize = 15f; setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (t == heute) akzent else text)
                setOnClickListener { zeigeTag(t) }
            })
            var irgendeine = false
            for (p in pflanzen) {
                val (ph, n) = p.phaseAm(t) ?: continue
                if (ph == Phase.LAGERUNG) continue
                irgendeine = true
                val symbole = p.notizen.filter { it.tag == t }.joinToString(" ") { it.art.symbol }
                val mess = messungen[t to p.name].orEmpty()
                val extra = listOf(symbole,
                    if (mess.any { !it.istFoto }) "🔬" else "",
                    if (mess.any { it.istFoto }) "📷" else "").filter { it.isNotBlank() }.joinToString(" ")
                val sb = SpannableStringBuilder()
                sb.append("🌿 ${p.name}   ")
                val s0 = sb.length
                sb.append("${ph.anzeige} Tag $n")
                sb.setSpan(ForegroundColorSpan(ph.farbe), s0, sb.length, 0)
                sb.setSpan(android.text.style.StyleSpan(Typeface.BOLD), s0, sb.length, 0)
                if (extra.isNotEmpty()) sb.append("   $extra")
                // Notiztexte des Tages klein darunter
                val notizText = p.notizen.filter { it.tag == t && it.text.isNotBlank() }
                    .joinToString("\n") { "      ${it.art.symbol} ${it.text}" }
                if (notizText.isNotEmpty()) {
                    val s1 = sb.length
                    sb.append("\n$notizText")
                    sb.setSpan(ForegroundColorSpan(text2), s1, sb.length, 0)
                }
                tagBox.addView(TextView(this).apply {
                    this.text = sb; textSize = 15f; setTextColor(text)
                    setPadding(0, pad / 2, 0, pad / 2)
                    setOnClickListener { oeffnePflanze(p.name) }
                    setOnLongClickListener { NotizDialog.zeige(this@KalenderActivity, p.name, t) { aufbauen() }; true }
                })
            }
            if (!irgendeine) tagBox.addView(TextView(this).apply {
                this.text = "–"; setTextColor(text2); setPadding(0, pad / 4, 0, pad / 4)
            })
            inhalt.addView(tagBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = (4 * d).toInt() })
        }

        inhalt.addView(TextView(this).apply {
            this.text = "Pflanze antippen = Pflanzenmenü · lange drücken = Notiz für diesen Tag\n" +
                "Datum antippen = Tagesübersicht\n💧 gegossen · 🧪 gedüngt · ✂️ beschnitten · 📝 Notiz · 🔬 Messung · 📷 Foto"
            textSize = 12f; setTextColor(text2); setPadding(0, pad, 0, 0)
        })

        setContentView(Navigation.seite(this, ScrollView(this).apply { addView(inhalt) }, Bereich.KALENDER))
    }

    private fun zeigeTag(t: LocalDate) {
        val pflanzen = Pflanzen.infos(this)
        val mess = Messungen.alle(this).filter { tagVon(it.zeit) == t }
        val sb = StringBuilder()
        for (p in pflanzen) {
            val ph = p.phaseAm(t)
            if (ph == null || ph.first == Phase.LAGERUNG) continue
            sb.append("🌿 ${p.name}: ${ph.first.anzeige}, Tag ${ph.second}\n")
            for (n in p.notizen.filter { it.tag == t })
                sb.append("   ${n.art.symbol} ${n.art.anzeige}" + (if (n.text.isNotBlank()) " – ${n.text}" else "") + "\n")
            for (m in mess.filter { it.pflanze == p.name }) {
                if (m.istFoto) sb.append("   📷 Foto\n")
                else sb.append("   🔬 ${m.n} Köpfe · klar %.0f %% · milchig %.0f %% · bernstein %.0f %%\n".format(
                    m.prozent(m.klar), m.prozent(m.milchig), m.prozent(m.bernstein)))
            }
        }
        if (sb.isEmpty()) sb.append("An diesem Tag ist keine Pflanze im Kalender.")
        val aktive = pflanzen.filter { p -> p.phaseAm(t)?.first.let { it != null && it != Phase.LAGERUNG } }
        AlertDialog.Builder(this).setTitle(t.format(NotizDialog.fmt)).setMessage(sb.toString().trimEnd())
            .setPositiveButton("＋ Notiz") { _, _ ->
                val auswahl = aktive.ifEmpty { pflanzen }
                if (auswahl.size == 1) NotizDialog.zeige(this, auswahl[0].name, t) { aufbauen() }
                else AlertDialog.Builder(this).setTitle("Für welche Pflanze?")
                    .setItems(auswahl.map { "🌿 ${it.name}" }.toTypedArray()) { _, i ->
                        NotizDialog.zeige(this, auswahl[i].name, t) { aufbauen() }
                    }.show()
            }
            .setNeutralButton("Pflanze öffnen") { _, _ ->
                val auswahl = aktive.ifEmpty { pflanzen }
                if (auswahl.size == 1) oeffnePflanze(auswahl[0].name)
                else AlertDialog.Builder(this).setTitle("Pflanze öffnen")
                    .setItems(auswahl.map { "🌿 ${it.name}" }.toTypedArray()) { _, i -> oeffnePflanze(auswahl[i].name) }.show()
            }
            .setNegativeButton("Schließen", null).show()
    }

    private fun oeffnePflanze(n: String) =
        startActivity(Intent(this, PflanzeActivity::class.java).putExtra(PflanzeActivity.PFLANZE, n))
}
