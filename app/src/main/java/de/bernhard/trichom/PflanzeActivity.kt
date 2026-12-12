package de.bernhard.trichom

import android.app.Activity
import android.app.DatePickerDialog
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Notiz-Dialog: Art wählen, Datum, optionaler Text. Wird auch vom Kalender benutzt. */
object NotizDialog {
    val fmt: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    fun zeige(a: Activity, pflanze: String, tagVorgabe: LocalDate, artVorgabe: NotizArt? = null, nachher: () -> Unit) {
        var tag = tagVorgabe
        var art = artVorgabe ?: NotizArt.GEGOSSEN
        val d = a.resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val artZeile = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val artKnoepfe = NotizArt.values().map { na ->
            Button(a).apply {
                text = na.symbol; textSize = 20f
                artZeile.addView(this, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            } to na
        }
        val artText = TextView(a).apply { textSize = 15f }
        fun zeigeArt() {
            artText.text = art.anzeige
            artKnoepfe.forEach { (b, na) -> b.alpha = if (na == art) 1f else 0.4f }
        }
        artKnoepfe.forEach { (b, na) -> b.setOnClickListener { art = na; zeigeArt() } }
        zeigeArt()
        val datumKnopf = Button(a)
        fun zeigeDatum() { datumKnopf.text = "📅 " + tag.format(fmt) }
        zeigeDatum()
        datumKnopf.setOnClickListener {
            DatePickerDialog(a, { _, j, m, t -> tag = LocalDate.of(j, m + 1, t); zeigeDatum() },
                tag.year, tag.monthValue - 1, tag.dayOfMonth).show()
        }
        val feld = EditText(a).apply { hint = "Text (optional), z. B. 1 l, Dünger 2 ml/l" }
        box.addView(artZeile); box.addView(artText); box.addView(datumKnopf); box.addView(feld)
        AlertDialog.Builder(a).setTitle("Notiz · 🌿 $pflanze").setView(box)
            .setPositiveButton("Speichern") { _, _ ->
                Pflanzen.neueNotiz(a, pflanze, tag, art, feld.text.toString().trim())
                nachher()
            }
            .setNegativeButton("Abbrechen", null).show()
    }
}

/** Neue Pflanze anlegen: Name + Wachstum Tag 1, danach Pflanzenmenü öffnen. */
object NeuePflanze {
    fun zeige(a: Activity, nachher: () -> Unit = {}) {
        var start = LocalDate.now()
        val d = a.resources.displayMetrics.density
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0) }
        val feld = EditText(a).apply { hint = "Name, z. B. Sorte oder Nummer"; setSingleLine() }
        val datum = Button(a)
        fun zeigeDatum() { datum.text = "Wachstum Tag 1: " + start.format(NotizDialog.fmt) }
        zeigeDatum()
        datum.setOnClickListener {
            DatePickerDialog(a, { _, j, m, t -> start = LocalDate.of(j, m + 1, t); zeigeDatum() },
                start.year, start.monthValue - 1, start.dayOfMonth).show()
        }
        val beschreibung = EditText(a).apply {
            hint = "Allgemeine Notiz (optional): Züchter, Samen oder Steckling, Herkunft …"
            minLines = 2; maxLines = 5; gravity = android.view.Gravity.TOP
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        box.addView(feld); box.addView(datum); box.addView(beschreibung)
        AlertDialog.Builder(a).setTitle("🌿 Neue Pflanze").setView(box)
            .setPositiveButton("Anlegen") { _, _ ->
                val n = feld.text.toString().trim()
                if (!Pflanzen.neu(a, n, start, beschreibung.text.toString().trim())) {
                    Toast.makeText(a, "Name leer oder schon vorhanden", Toast.LENGTH_SHORT).show()
                } else {
                    a.startActivity(Intent(a, PflanzeActivity::class.java).putExtra(PflanzeActivity.PFLANZE, n))
                }
                nachher()
            }
            .setNegativeButton("Abbrechen", null).show()
    }
}

/** Untermenü einer Pflanze: Phasen (Tag 1 je Phase) und Notizen. */
class PflanzeActivity : AppCompatActivity() {

    companion object { const val PFLANZE = "pflanze" }

    private lateinit var name: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        name = savedInstanceState?.getString("pflanzeName") ?: intent.getStringExtra(PFLANZE) ?: run { finish(); return }
        coverOrt = savedInstanceState?.getString("coverOrt")
    }

    override fun onResume() { super.onResume(); aufbauen() }

    private fun aufbauen() {
        val p = Pflanzen.info(this, name) ?: run { finish(); return }
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val text = ContextCompat.getColor(this, R.color.text)
        val text2 = ContextCompat.getColor(this, R.color.text2)
        val inhalt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        inhalt.addView(TextView(this).apply {
            this.text = "🌿 ${p.name}"; textSize = 22f
            setTextColor(ContextCompat.getColor(this@PflanzeActivity, R.color.akzent))
        })
        val heute = p.phaseAm(LocalDate.now())
        inhalt.addView(TextView(this).apply {
            this.text = heute?.let { (ph, t) -> "Heute: ${phasenWoche(ph, t)} – ${ph.anzeige}, Woche ${(t - 1) / 7 + 1} (Tag $t)" } ?: "Noch nicht gestartet"
            textSize = 16f; setTextColor(heute?.first?.farbe ?: text2); setPadding(0, pad / 4, 0, pad / 2)
        })

        // ---- Sortenkarten: Grundkarte + eine Karte je eigenem Foto (wischen)
        val karten = Kartenstapel.karten(this, p)
        val zaehler = TextView(this).apply { textSize = 12f; setTextColor(text2); gravity = android.view.Gravity.CENTER }
        val stapel = KartenStapelView(this).apply {
            beimWechsel = { i, n ->
                zaehler.text = if (n <= 1) "Noch keine eigenen Fotos – jedes Foto der Pflanze wird eine neue Karte"
                    else "Karte ${i + 1} von $n · wischen zum Blättern · lange drücken = Bild/Sorte"
            }
            beimLangDruck = { k -> karteMenue(p, k) }
            setze(karten, kartenIndex.coerceAtMost(karten.size - 1))
        }
        kartenStapel = stapel
        inhalt.addView(stapel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad / 2 })
        inhalt.addView(zaehler, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = pad / 2 })


        // ---- Notizen
        inhalt.addView(TextView(this).apply { this.text = "Notizen"; textSize = 16f; setTextColor(text); setPadding(0, pad * 3 / 2, 0, pad / 4) })
        val schnell = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (na in NotizArt.values()) schnell.addView(Button(this).apply {
            this.text = na.symbol + if (na == NotizArt.SONSTIGES) "" else ""; textSize = 18f
            setOnClickListener { NotizDialog.zeige(this@PflanzeActivity, p.name, LocalDate.now(), na) { aufbauen() } }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        inhalt.addView(schnell)
        inhalt.addView(TextView(this).apply {
            this.text = "💧 gegossen · 🧪 gedüngt · ✂️ beschnitten · 📝 sonstiges — Eintrag lange drücken zum Löschen"
            textSize = 12f; setTextColor(text2)
        })
        if (p.notizen.isEmpty()) inhalt.addView(TextView(this).apply {
            this.text = "Noch keine Notizen"; setTextColor(text2); setPadding(0, pad / 2, 0, 0)
        })
        for (n in p.notizen.sortedByDescending { it.tag }) {
            val ph = p.phaseAm(n.tag)?.let { (x, t) -> " (${phasenWoche(x, t)})" } ?: ""
            inhalt.addView(TextView(this).apply {
                this.text = "${n.tag.format(NotizDialog.fmt)}$ph   ${n.art.symbol} ${n.art.anzeige}" + (if (n.text.isNotBlank()) " – ${n.text}" else "")
                textSize = 15f; setTextColor(text); setPadding(0, pad / 2, 0, pad / 2)
                setOnLongClickListener {
                    AlertDialog.Builder(this@PflanzeActivity).setTitle("Notiz löschen?")
                        .setPositiveButton("Löschen") { _, _ -> Pflanzen.loescheNotiz(this@PflanzeActivity, p.name, n.id); aufbauen() }
                        .setNegativeButton("Abbrechen", null).show()
                    true
                }
            })
        }

        // ---- allgemeine Notiz (Züchter, Samen/Steckling …)
        inhalt.addView(TextView(this).apply {
            this.text = if (p.beschreibung.isNotBlank()) "📋 ${p.beschreibung}   ✎" else "📋 Allgemeine Notiz hinzufügen (Züchter, Samen oder Steckling …)  ✎"
            textSize = 15f; setTextColor(if (p.beschreibung.isNotBlank()) text else text2)
            setPadding(0, pad / 4, 0, pad / 2)
            setOnClickListener {
                val feld = EditText(this@PflanzeActivity).apply {
                    setText(p.beschreibung); minLines = 3; maxLines = 8; gravity = android.view.Gravity.TOP
                    hint = "Züchter, Samen oder Steckling, Herkunft …"
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                }
                AlertDialog.Builder(this@PflanzeActivity).setTitle("Allgemeine Notiz · ${p.name}").setView(feld)
                    .setPositiveButton("Speichern") { _, _ ->
                        Pflanzen.aendere(this@PflanzeActivity, p.copy(beschreibung = feld.text.toString().trim())); aufbauen()
                    }
                    .setNegativeButton("Abbrechen", null).show()
            }
        })

        // ---- Kürzel für den Kalender
        val kuerzel = Pflanzen.kuerzel(Pflanzen.infos(this))[p.name] ?: ""
        inhalt.addView(Button(this).apply {
            this.text = "Kürzel im Kalender: $kuerzel  ✎"
            setOnClickListener {
                val feld = EditText(this@PflanzeActivity).apply {
                    setText(p.kuerzel.ifBlank { kuerzel }); setSingleLine(); selectAll()
                    filters = arrayOf(android.text.InputFilter.LengthFilter(5), android.text.InputFilter.AllCaps())
                }
                AlertDialog.Builder(this@PflanzeActivity).setTitle("Kürzel (bis 5 Zeichen)").setView(feld)
                    .setPositiveButton("OK") { _, _ ->
                        Pflanzen.aendere(this@PflanzeActivity, p.copy(kuerzel = feld.text.toString().trim().uppercase()))
                        aufbauen()
                    }
                    .setNeutralButton("Automatisch") { _, _ -> Pflanzen.aendere(this@PflanzeActivity, p.copy(kuerzel = "")); aufbauen() }
                    .setNegativeButton("Abbrechen", null).show()
            }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

        val kleineKnoepfe = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        kleineKnoepfe.addView(Button(this).apply {
            this.text = if (p.cover.isBlank()) "🖼 Coverbild" else "🖼 Coverbild ändern"
            textSize = 12f; minHeight = 0; minimumHeight = 0
            setOnClickListener { coverWaehlen(p) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        kleineKnoepfe.addView(Button(this).apply {
            this.text = "🌱 Sorte: " + (Sortenkatalog.fuer(this@PflanzeActivity, p)?.name ?: "–")
            textSize = 12f; minHeight = 0; minimumHeight = 0
            setOnClickListener { sortenMenue(p) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        inhalt.addView(kleineKnoepfe)

        // ---- Phasen
        inhalt.addView(TextView(this).apply { this.text = "Phasen (jeweils Tag 1)"; textSize = 16f; setTextColor(text); setPadding(0, pad, 0, 0) })
        inhalt.addView(TextView(this).apply {
            this.text = "Antippen zum Festlegen, lange drücken zum Entfernen. Ab Lagerung wird die Pflanze nicht mehr im Kalender gezeigt."
            textSize = 12f; setTextColor(text2)
        })
        trocknungsText(p)?.let { t ->
            inhalt.addView(TextView(this).apply {
                this.text = t; textSize = 14f; setTextColor(text); setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 10 * resources.displayMetrics.density; setColor(android.graphics.Color.argb(40, 255, 167, 38))
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad / 2; bottomMargin = pad / 2 })
        }
        for (ph in Phase.values()) {
            val datum = p.beginn(ph)
            val zeile = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            zeile.addView(TextView(this).apply {
                this.text = "● ${ph.anzeige}"; textSize = 15f; setTextColor(ph.farbe)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            zeile.addView(Button(this).apply {
                this.text = datum?.format(NotizDialog.fmt) ?: "festlegen"
                setOnClickListener {
                    val v = datum ?: LocalDate.now()
                    DatePickerDialog(this@PflanzeActivity, { _, j, m, t ->
                        setzePhase(ph, LocalDate.of(j, m + 1, t))
                    }, v.year, v.monthValue - 1, v.dayOfMonth).show()
                }
                setOnLongClickListener {
                    if (ph == Phase.WACHSTUM) {
                        Toast.makeText(this@PflanzeActivity, "Der Wachstumsbeginn wird gebraucht", Toast.LENGTH_SHORT).show()
                    } else if (datum != null) {
                        AlertDialog.Builder(this@PflanzeActivity).setTitle("${ph.anzeige}-Datum entfernen?")
                            .setPositiveButton("Entfernen") { _, _ -> setzePhase(ph, null) }
                            .setNegativeButton("Abbrechen", null).show()
                    }
                    true
                }
            }, LinearLayout.LayoutParams((150 * d).toInt(), WRAP_CONTENT))
            inhalt.addView(zeile)
        }

        // ---- Umbenennen / Löschen
        val verwalten = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        verwalten.addView(Button(this).apply {
            this.text = "Umbenennen"
            setOnClickListener {
                val feld = EditText(this@PflanzeActivity).apply { setText(p.name); setSingleLine(); selectAll() }
                AlertDialog.Builder(this@PflanzeActivity).setTitle("Umbenennen").setView(feld)
                    .setPositiveButton("OK") { _, _ ->
                        val neu = feld.text.toString().trim()
                        if (Pflanzen.umbenennen(this@PflanzeActivity, p.name, neu)) { name = neu; aufbauen() }
                        else Toast.makeText(this@PflanzeActivity, "Name leer oder schon vorhanden", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Abbrechen", null).show()
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        verwalten.addView(Button(this).apply {
            this.text = "Löschen"
            setOnClickListener {
                val anzahl = Messungen.alle(this@PflanzeActivity).count { it.pflanze == p.name }
                AlertDialog.Builder(this@PflanzeActivity).setTitle("„${p.name}“ löschen?")
                    .setMessage(if (anzahl == 0) "Die Pflanze hat noch keine Messungen oder Fotos. Notizen und Phasen werden gelöscht."
                        else "$anzahl Einträge (Messungen und Fotos) samt Bildern sowie alle Notizen werden endgültig gelöscht.")
                    .setPositiveButton("Löschen") { _, _ -> Pflanzen.loesche(this@PflanzeActivity, p.name); finish() }
                    .setNegativeButton("Abbrechen", null).show()
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        inhalt.addView(verwalten, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad })

        // ---- Messungen
        val anzahl = Messungen.alle(this).count { it.pflanze == p.name }
        inhalt.addView(Button(this).apply {
            this.text = "📊 Auswertung ($anzahl Einträge)"
            setOnClickListener {
                Pflanzen.waehle(this@PflanzeActivity, p.name)
                Navigation.gehe(this@PflanzeActivity, Bereich.AUSWERTUNG)
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad })

        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(inhalt) })
    }

    // ---- Coverbild: Foto aufnehmen oder aus der Galerie, abgelegt im Ordner der Pflanze
    private var coverOrt: String? = null

    private val coverKamera = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.TakePicture()) { ok ->
        val ort = coverOrt ?: return@registerForActivityResult
        coverOrt = null
        if (ok) { Bildablage.bekanntMachen(this, ort); setzeCover(ort) } else Bildablage.loesche(this, ort)
    }

    private val coverGalerie = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        val tmp = java.io.File(cacheDir, "cover_import.jpg")
        val ort = runCatching {
            contentResolver.openInputStream(uri)!!.use { e -> tmp.outputStream().use { e.copyTo(it) } }
            Bildablage.speichereDatei(this, name, Bildablage.dateiname(this, name, "Cover"), tmp)
        }.getOrNull()
        tmp.delete()
        if (ort == null) Toast.makeText(this, "Bild konnte nicht übernommen werden", Toast.LENGTH_SHORT).show()
        else setzeCover(ort)
    }

    private fun setzeCover(ort: String) {
        val p = Pflanzen.info(this, name) ?: return
        Pflanzen.aendere(this, p.copy(cover = ort))
        kartenIndex = 0
        Toast.makeText(this, "Coverbild gespeichert in ${Bildablage.ortText(name)}", Toast.LENGTH_SHORT).show()
        aufbauen()
    }

    private fun coverWaehlen(p: PflanzeInfo) {
        val wahl = mutableListOf("📷 Foto aufnehmen", "🖼 Aus Galerie wählen")
        if (p.cover.isNotBlank()) wahl += "Coverbild entfernen"
        AlertDialog.Builder(this).setTitle("Coverbild · ${p.name}")
            .setItems(wahl.toTypedArray()) { _, i ->
                when (i) {
                    0 -> {
                        val z = Bildablage.neuesZiel(this, name, Bildablage.dateiname(this, name, "Cover"))
                            ?: run { Toast.makeText(this, "Speicherplatz nicht verfügbar", Toast.LENGTH_SHORT).show(); return@setItems }
                        coverOrt = z.ort
                        runCatching { coverKamera.launch(z.uri) }.onFailure {
                            Bildablage.loesche(this, z.ort); coverOrt = null
                            Toast.makeText(this, "Keine Kamera-App gefunden", Toast.LENGTH_SHORT).show()
                        }
                    }
                    1 -> runCatching { coverGalerie.launch("image/*") }
                    2 -> { Pflanzen.aendere(this, p.copy(cover = "")); kartenIndex = 0; aufbauen() }
                }
            }.show()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        coverOrt?.let { out.putString("coverOrt", it) }
        out.putString("pflanzeName", name)
    }

    private var kartenStapel: KartenStapelView? = null
    private var kartenIndex = 0

    override fun onPause() { kartenIndex = kartenStapel?.index ?: 0; super.onPause() }

    /** langes Drücken auf eine Karte */
    private fun karteMenue(p: PflanzeInfo, k: Karte) {
        val ort = when (k) { is Karte.Grund -> k.bild; is Karte.Foto -> k.ort }
        val punkte = ArrayList<Pair<String, () -> Unit>>()
        if (ort != null) punkte += "✂ Ausschnitt wählen / drehen" to { KartenBild.bearbeiten(this, ort) { kartenStapel?.neuZeichnen() } }
        if (k is Karte.Grund) {
            punkte += "🖼 Coverbild ändern" to { coverWaehlen(p) }
            punkte += "🌱 Sorte …" to { sortenMenue(p) }
        }
        if (punkte.isEmpty()) return
        AlertDialog.Builder(this).setItems(punkte.map { it.first }.toTypedArray()) { _, i -> punkte[i].second() }.show()
    }

    private fun sortenMenue(p: PflanzeInfo) {
        val aktuell = Sortenkatalog.fuer(this, p)
        val punkte = ArrayList<Pair<String, () -> Unit>>()
        punkte += "Sorte wählen …" to { sorteWaehlen(p) }
        punkte += "➕ Neue Sorte anlegen …" to {
            SortenEditor.zeige(this, null) { s -> Pflanzen.aendere(this, p.copy(sorte = s.id)); kartenIndex = 0; aufbauen() }
        }
        if (aktuell != null) {
            punkte += "✎ „${aktuell.name}“ bearbeiten …" to { SortenEditor.zeige(this, aktuell) { aufbauen() } }
            if (!Sortenkatalog.istEingebaut(aktuell.id)) punkte += "🗑 „${aktuell.name}“ löschen" to {
                AlertDialog.Builder(this).setMessage("Sorte „${aktuell.name}“ löschen? Pflanzen mit dieser Sorte haben danach keine Sorte mehr.")
                    .setPositiveButton("Löschen") { _, _ -> Sortenkatalog.loesche(this, aktuell.id); aufbauen() }
                    .setNegativeButton("Abbrechen", null).show()
            } else if (Sortenkatalog.eigene(this).any { it.id == aktuell.id }) punkte += "↺ „${aktuell.name}“ auf Original zurücksetzen" to {
                Sortenkatalog.loesche(this, aktuell.id); aufbauen()
            }
        }
        AlertDialog.Builder(this).setTitle("Sorte · ${p.name}")
            .setItems(punkte.map { it.first }.toTypedArray()) { _, i -> punkte[i].second() }.show()
    }

    private fun sorteWaehlen(p: PflanzeInfo) {
        val alle = Sortenkatalog.alle(this)
        val namen = alle.map { "${it.name}" + (if (it.zuechter.isNotBlank()) " (${it.zuechter})" else "") } + listOf("Am Namen erkennen", "Keine Sorte")
        AlertDialog.Builder(this).setTitle("Sorte für „${p.name}“")
            .setItems(namen.toTypedArray()) { _, i ->
                val s = when {
                    i < alle.size -> alle[i].id
                    i == alle.size -> ""
                    else -> "-"
                }
                Pflanzen.aendere(this, p.copy(sorte = s)); kartenIndex = 0; aufbauen()
            }.show()
    }

    private fun setzePhase(ph: Phase, datum: LocalDate?) {
        val p = Pflanzen.info(this, name) ?: return
        val neu = when (ph) {
            Phase.WACHSTUM -> p.copy(wachstum = datum)
            Phase.BLUETE -> p.copy(bluete = datum)
            Phase.TROCKNUNG -> p.copy(trocknung = datum)
            Phase.LAGERUNG -> p.copy(lagerung = datum)
        }
        // Reihenfolge prüfen
        val folge = Phase.values().mapNotNull { neu.beginn(it) }
        if (folge.zipWithNext().any { (a, b) -> b.isBefore(a) })
            Toast.makeText(this, "Hinweis: Die Daten liegen nicht in der Reihenfolge Wachstum → Blüte → Trocknung → Lagerung", Toast.LENGTH_LONG).show()
        // beim Start der Lagerung den Trocknungsbericht festhalten (bleibt auch, wenn Raumdaten später fehlen)
        val mitBericht = if (ph == Phase.LAGERUNG && datum != null && neu.trocknung != null)
            Growroom.trocknungsBericht(this, neu)?.let { neu.copy(trocknungsBericht = it.json()) } ?: neu
        else neu
        Pflanzen.aendere(this, mitBericht)
        aufbauen()
    }

    private fun trocknungsText(p: PflanzeInfo): String? {
        if (p.trocknung == null) return null
        val b = (if (p.lagerung != null) Growroom.TrocknungsBericht.aus(p.trocknungsBericht) else null)
            ?: Growroom.trocknungsBericht(this, p)
        val tage = p.lagerung?.let { java.time.temporal.ChronoUnit.DAYS.between(p.trocknung, it) }
            ?: (java.time.temporal.ChronoUnit.DAYS.between(p.trocknung, LocalDate.now()) + 1)
        return buildString {
            append(if (p.lagerung == null) "🌾 Trocknung läuft – Tag $tage" else "🌾 Trocknung: $tage Tage")
            append(" (${p.trocknung.format(NotizDialog.fmt)} – ${p.lagerung?.format(NotizDialog.fmt) ?: "heute"})")
            if (b == null) append("\nKeine Raumwerte (Pflanze unter Überwachung „im Raum“ zuordnen).")
            else {
                append("\nØ %.1f °C (%.1f–%.1f)".format(b.temp, b.tMin, b.tMax))
                if (b.feuchte != null) append("  ·  Ø %.0f %% (%.0f–%.0f)".format(b.feuchte, b.fMin, b.fMax))
                append("\n${b.n} Messwerte")
            }
        }
    }
}
