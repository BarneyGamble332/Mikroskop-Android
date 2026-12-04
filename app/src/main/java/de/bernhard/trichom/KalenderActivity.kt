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
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Monatskalender: je Tag alle Pflanzen mit Phase und Tageszähler, Notizen und Messungen. */
class KalenderActivity : AppCompatActivity() {

    private var monat: YearMonth = YearMonth.now()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("monat")?.let { monat = YearMonth.parse(it) }
    }

    override fun onResume() { super.onResume(); aufbauen() }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("monat", monat.toString()) }

    private fun tagVon(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

    private fun aufbauen() {
        val d = resources.displayMetrics.density
        val pad = (10 * d).toInt()
        val text = ContextCompat.getColor(this, R.color.text)
        val text2 = ContextCompat.getColor(this, R.color.text2)
        val flaeche = ContextCompat.getColor(this, R.color.flaeche)
        val akzent = ContextCompat.getColor(this, R.color.akzent)
        val pflanzen = Pflanzen.infos(this)
        val messungen = Messungen.alle(this).groupBy { tagVon(it.zeit) to it.pflanze }
        val heute = LocalDate.now()

        val inhalt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        // Kopf: ◀ Monat Jahr ▶
        val kopf = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        kopf.addView(Button(this).apply { this.text = "◀"; setOnClickListener { monat = monat.minusMonths(1); aufbauen() } })
        kopf.addView(TextView(this).apply {
            this.text = monat.month.getDisplayName(TextStyle.FULL, Locale.GERMANY) + " " + monat.year
            textSize = 20f; gravity = Gravity.CENTER; setTextColor(akzent)
            setOnClickListener { monat = YearMonth.now(); aufbauen() }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        kopf.addView(Button(this).apply { this.text = "▶"; setOnClickListener { monat = monat.plusMonths(1); aufbauen() } })
        inhalt.addView(kopf)

        // Wochentage
        val wt = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (n in listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")) wt.addView(TextView(this).apply {
            this.text = n; gravity = Gravity.CENTER; setTextColor(text2); textSize = 12f
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        inhalt.addView(wt)

        // Raster
        val erster = monat.atDay(1)
        val versatz = erster.dayOfWeek.value - 1   // Montag = 0
        var tag = erster.minusDays(versatz.toLong())
        val wochen = (versatz + monat.lengthOfMonth() + 6) / 7
        repeat(wochen) {
            val reihe = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            repeat(7) {
                val t = tag
                val imMonat = t.month == monat.month
                val zelle = TextView(this).apply {
                    textSize = 10f; setPadding((3 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (3 * d).toInt())
                    minHeight = (78 * d).toInt()
                    setBackgroundColor(if (t == heute) 0xFF2A3A2A.toInt() else flaeche)
                    alpha = if (imMonat) 1f else 0.35f
                    val sb = SpannableStringBuilder()
                    val nr = "${t.dayOfMonth}\n"
                    sb.append(nr)
                    sb.setSpan(ForegroundColorSpan(if (t == heute) akzent else text), 0, nr.length, 0)
                    sb.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, nr.length, 0)
                    for (p in pflanzen) {
                        val (ph, n) = p.phaseAm(t) ?: continue
                        if (ph == Phase.LAGERUNG) continue
                        val kuerzel = p.name.take(4)
                        val zeile = "$kuerzel ${ph.kurz}$n"
                        val s = sb.length
                        sb.append(zeile)
                        sb.setSpan(ForegroundColorSpan(ph.farbe), s, sb.length, 0)
                        val symbole = p.notizen.filter { it.tag == t }.map { it.art.symbol }.distinct().joinToString("")
                        val mess = messungen[t to p.name].orEmpty()
                        val extra = symbole + (if (mess.any { !it.istFoto }) "🔬" else "") + (if (mess.any { it.istFoto }) "📷" else "")
                        if (extra.isNotEmpty()) sb.append(" $extra")
                        sb.append("\n")
                    }
                    this.text = sb
                    setOnClickListener { zeigeTag(t) }
                }
                reihe.addView(zelle, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                    setMargins((1 * d).toInt(), (1 * d).toInt(), (1 * d).toInt(), (1 * d).toInt())
                })
                tag = tag.plusDays(1)
            }
            inhalt.addView(reihe)
        }

        // Legende
        val leg = SpannableStringBuilder()
        for (ph in listOf(Phase.WACHSTUM, Phase.BLUETE, Phase.TROCKNUNG)) {
            val s = leg.length; leg.append("● ${ph.kurz} = ${ph.anzeige}   ")
            leg.setSpan(ForegroundColorSpan(ph.farbe), s, s + 1, 0)
        }
        leg.append("\n💧 gegossen · 🧪 gedüngt · ✂️ beschnitten · 📝 Notiz · 🔬 Messung · 📷 Foto\nTag antippen für Details und Notizen.")
        inhalt.addView(TextView(this).apply { this.text = leg; textSize = 12f; setTextColor(text2); setPadding(0, pad, 0, 0) })

        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(inhalt) })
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
