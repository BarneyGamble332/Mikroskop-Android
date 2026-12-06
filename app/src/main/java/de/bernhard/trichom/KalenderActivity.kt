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

/** Monatskalender mit Pflanzenbalken (Farbe = Phase), Kürzeln und Tagessymbolen. */
class KalenderActivity : AppCompatActivity() {

    private var monat: java.time.YearMonth = java.time.YearMonth.now()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("monat")?.let { monat = java.time.YearMonth.parse(it) }
        Navigation.zurueckZumMikroskop(this)
    }

    override fun onResume() { super.onResume(); aufbauen() }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("monat", monat.toString()) }

    private fun tagVon(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

    private fun aufbauen() {
        val d = resources.displayMetrics.density
        val pad = (10 * d).toInt()
        val text2 = ContextCompat.getColor(this, R.color.text2)
        val akzent = ContextCompat.getColor(this, R.color.akzent)
        val pflanzen = Pflanzen.infos(this)
        val messungen = Messungen.alle(this).groupBy { tagVon(it.zeit) to it.pflanze }

        val inhalt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        // Kopf: ◀ Dezember 2026 ▶
        val kopf = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        kopf.addView(Button(this).apply { this.text = "◀"; setOnClickListener { monat = monat.minusMonths(1); aufbauen() } })
        kopf.addView(TextView(this).apply {
            this.text = monat.month.getDisplayName(TextStyle.FULL, Locale.GERMANY) + " " + monat.year
            textSize = 19f; gravity = Gravity.CENTER; setTextColor(akzent)
            setOnClickListener { monat = java.time.YearMonth.now(); aufbauen() }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        kopf.addView(Button(this).apply { this.text = "▶"; setOnClickListener { monat = monat.plusMonths(1); aufbauen() } })
        inhalt.addView(kopf)

        // Pflanzen: antippen = Pflanzenmenü, ＋ = neue Pflanze (auch Pflanzen in Lagerung)
        val kz0 = Pflanzen.kuerzel(pflanzen)
        val reihe = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, pad / 2, 0, pad / 4) }
        fun chip(t: String, an: Boolean, klick: () -> Unit) = reihe.addView(TextView(this).apply {
            this.text = t; textSize = 14f
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            setBackgroundResource(if (an) R.drawable.chip_an else R.drawable.chip_aus)
            setTextColor(if (an) 0xFF0F1410.toInt() else ContextCompat.getColor(this@KalenderActivity, R.color.text))
            setOnClickListener { klick() }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = (6 * d).toInt() })
        for (p in pflanzen) {
            val ph = p.phaseAm(LocalDate.now())?.let { (x, t) -> if (x == Phase.LAGERUNG) " · Lager" else " · " + phasenWoche(x, t) } ?: ""
            chip("${kz0[p.name]}$ph", false) { oeffnePflanze(p.name) }
        }
        chip("＋ Neue Pflanze", true) { NeuePflanze.zeige(this) { aufbauen() } }
        inhalt.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(reihe)
        })

        // Wochentage
        val wt = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, pad / 2, 0, pad / 3) }
        for (n in listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")) wt.addView(TextView(this).apply {
            this.text = n; gravity = Gravity.CENTER; setTextColor(text2); textSize = 12f
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        inhalt.addView(wt)

        // Balkenkalender
        val kal = KalenderBalken(this).apply {
            symbole = { name, t ->
                val p = pflanzen.firstOrNull { it.name == name }
                val n = p?.notizen?.filter { it.tag == t }?.map { it.art.symbol }?.distinct()?.joinToString("") ?: ""
                val m = messungen[t to name].orEmpty()
                n + (if (m.any { !it.istFoto }) "🔬" else "") + (if (m.any { it.istFoto }) "📷" else "")
            }
            beiTag = { t -> zeigeTag(t) }
            beiPflanze = { name, _ -> oeffnePflanze(name) }
            beiPflanzeLang = { name, t -> NotizDialog.zeige(this@KalenderActivity, name, t) { aufbauen() } }
            setze(monat, pflanzen)
        }
        inhalt.addView(kal, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Legende: Kürzel und Phasen
        val kz = Pflanzen.kuerzel(pflanzen)
        val leg = SpannableStringBuilder()
        leg.append(kz.entries.joinToString("   ") { "${it.value} = ${it.key}" } + "\n")
        for (ph in listOf(Phase.WACHSTUM, Phase.BLUETE, Phase.TROCKNUNG)) {
            val st = leg.length; leg.append("■ ${ph.kurz}W = ${ph.anzeige}woche   ")
            leg.setSpan(ForegroundColorSpan(ph.farbe), st, st + 1, 0)
        }
        leg.append("\n💧 gegossen · 🧪 gedüngt · ✂️ beschnitten · 📝 Notiz · 🔬 Messung · 📷 Foto\n" +
            "Balken antippen = Pflanzenmenü · lange drücken = Notiz für den Tag · Datum antippen = Tagesübersicht")
        inhalt.addView(TextView(this).apply { this.text = leg; textSize = 12f; setTextColor(text2); setPadding(0, pad, 0, 0) })

        setContentView(Navigation.seite(this, ScrollView(this).apply { addView(inhalt) }, Bereich.KALENDER))
    }

    private fun zeigeTag(t: LocalDate) {
        val pflanzen = Pflanzen.infos(this)
        val mess = Messungen.alle(this).filter { tagVon(it.zeit) == t }
        val sb = StringBuilder()
        for (p in pflanzen) {
            val ph = p.phaseAm(t)
            if (ph == null || ph.first == Phase.LAGERUNG) continue
            sb.append("🌿 ${p.name}: ${phasenWoche(ph.first, ph.second)} – ${ph.first.anzeige}, Woche ${(ph.second - 1) / 7 + 1}, Tag ${ph.second}\n")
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
