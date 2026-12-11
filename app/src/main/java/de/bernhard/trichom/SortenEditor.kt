package de.bernhard.trichom

import android.app.Activity
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** liest Sortendaten aus einer Hersteller- oder Shopseite (so gut es geht – Werte bitte prüfen) */
object SortenLader {
    data class Fund(
        val name: String? = null, val zuechter: String? = null, val genetik: String? = null, val typ: String? = null,
        val indica: Int? = null, val thc: Int? = null, val blueteTage: String? = null, val blueteWochen: Int? = null,
        val hoehe: String? = null, val ertrag: String? = null, val aroma: String? = null,
    ) {
        fun anzahl() = listOf(name, zuechter, genetik, typ, indica, thc, blueteTage, hoehe, ertrag, aroma).count { it != null }
    }

    fun lade(adresse: String): Fund {
        val c = URL(adresse).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000; c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) TrichomScope")
        c.setRequestProperty("Accept-Language", "de,en;q=0.8")
        val html = c.inputStream.use { it.readBytes().take(3_000_000).toByteArray() }.toString(Charsets.UTF_8)
        val titel = Regex("<meta[^>]+property=[\"']og:title[\"'][^>]+content=[\"']([^\"']+)", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
            ?: Regex("<title>([^<]+)</title>", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
        val text = html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"")
            .replace(Regex("\\s+"), " ")
        fun such(r: String) = Regex(r, RegexOption.IGNORE_CASE).find(text)
        val thc = such("THC[^0-9%]{0,30}(\\d{1,2})(?:[.,]\\d+)?\\s*%")?.groupValues?.get(1)?.toIntOrNull()
        val indica = such("(\\d{1,3})\\s*%\\s*Indica")?.groupValues?.get(1)?.toIntOrNull()
            ?: such("Indica[^0-9]{0,15}(\\d{1,3})\\s*%")?.groupValues?.get(1)?.toIntOrNull()
            ?: such("(\\d{1,3})\\s*%\\s*Sativa")?.groupValues?.get(1)?.toIntOrNull()?.let { 100 - it }
        var tage: String? = null; var wochen: Int? = null
        such("(\\d{2})\\s*[-–]\\s*(\\d{2})\\s*(Tage|days)")?.let { m ->
            tage = "${m.groupValues[1]}–${m.groupValues[2]} Tage"; wochen = Math.round(m.groupValues[2].toInt() / 7f)
        } ?: such("(\\d{1,2})\\s*[-–]\\s*(\\d{1,2})\\s*(Wochen|weeks)")?.let { m ->
            tage = "${m.groupValues[1]}–${m.groupValues[2]} Wochen"; wochen = m.groupValues[2].toInt()
        } ?: such("(Blüte|Bluete|Flowering)[^0-9]{0,25}(\\d{1,2})\\s*(Wochen|weeks)")?.let { m ->
            tage = "${m.groupValues[2]} Wochen"; wochen = m.groupValues[2].toInt()
        }
        val ertrag = such("(\\d{2,4})\\s*[-–]\\s*(\\d{2,4})\\s*(g|gr)\\s*/\\s*m")?.let { "${it.groupValues[1]}–${it.groupValues[2]} g/m²" }
        val hoehe = such("(\\d{2,3})\\s*[-–]\\s*(\\d{2,3})\\s*cm")?.let { "${it.groupValues[1]}–${it.groupValues[2]} cm" }
        val genetik = such("(Genetik|Genetics|Kreuzung|Abstammung)\\s*:?\\s*([A-Za-z0-9 '.#-]{3,40}\\s*[x×]\\s*[A-Za-z0-9 '.#-]{3,40})")
            ?.groupValues?.get(2)?.trim()?.replace(Regex("\\s*[x×]\\s*"), " × ")
        val aroma = such("(Geschmack|Aroma|Flavou?r|Taste)\\s*:?\\s*([A-Za-zÄÖÜäöüß ,/&-]{3,60})")?.groupValues?.get(2)?.trim()?.trimEnd(',')
        val typ = when {
            such("autoflower|automatic|auto-flower") != null -> "Autoflower"
            such("feminisiert|feminized|feminised") != null -> "Feminisiert"
            else -> null
        }
        val host = URL(adresse).host.removePrefix("www.")
        val zuechter = when {
            "barneysfarm" in host -> "Barney's Farm"
            "royalqueenseeds" in host -> "Royal Queen Seeds"
            "fastbuds" in host -> "Fast Buds"
            "sensiseeds" in host -> "Sensi Seeds"
            "dutch-passion" in host || "dutchpassion" in host -> "Dutch Passion"
            else -> host.substringBefore('.').replaceFirstChar { it.uppercase() }
        }
        val name = titel?.substringBefore(" | ")?.substringBefore(" - ")?.replace(Regex("(?i)\\b(feminisierte?|feminized|samen|seeds|cannabis)\\b"), "")
            ?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.length in 2..40 }
        return Fund(name, zuechter, genetik, typ, indica?.coerceIn(0, 100), thc, tage, wochen, hoehe, ertrag, aroma)
    }
}

/** Formular: neue Sorte anlegen oder vorhandene bearbeiten */
object SortenEditor {
    fun zeige(a: Activity, vorlage: Sorte?, fertig: (Sorte) -> Unit) {
        val d = a.resources.displayMetrics.density
        val pad = (14 * d).toInt()
        val inhalt = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        fun feld(titel: String, wert: String, zahl: Boolean = false, hinweis: String = ""): EditText {
            inhalt.addView(TextView(a).apply { text = titel; textSize = 12f; setPadding(0, pad / 2, 0, 0) })
            return EditText(a).apply {
                setText(wert); hint = hinweis; textSize = 15f
                if (zahl) inputType = InputType.TYPE_CLASS_NUMBER
                inhalt.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
        val s = vorlage
        val link = feld("Hersteller-/Shop-Link", s?.link ?: "", hinweis = "https://…")
        val laden = Button(a).apply { text = "🌐 Daten von Link laden" }
        inhalt.addView(laden, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val name = feld("Name", s?.name ?: "", hinweis = "z. B. Gorilla Zkittlez")
        val zuechter = feld("Züchter / Samenbank", s?.zuechter ?: "")
        val genetik = feld("Genetik", s?.genetik ?: "", hinweis = "Sorte A × Sorte B")
        val typ = feld("Typ", s?.typ ?: "Feminisiert", hinweis = "Feminisiert / Autoflower / regulär")
        val indica = feld("Indica-Anteil in % (Rest Sativa)", s?.indica?.toString() ?: "50", zahl = true)
        val thc = feld("THC in %", s?.thc?.takeIf { it > 0 }?.toString() ?: "", zahl = true)
        val tage = feld("Blütezeit (Text)", s?.blueteTage ?: "", hinweis = "z. B. 55–65 Tage")
        val wochen = feld("Blütewochen (Zahl für die Karte)", s?.blueteWochen?.takeIf { it > 0 }?.toString() ?: "", zahl = true)
        val hoehe = feld("Höhe indoor", s?.hoehe ?: "", hinweis = "z. B. 100–140 cm")
        val ertrag = feld("Ertrag indoor", s?.ertrag ?: "", hinweis = "z. B. 700–800 g/m²")
        val aroma = feld("Aroma (kursiver Kartentext)", s?.aroma ?: "")
        val faehig = feld("Eigenschaften (mit Komma trennen)", s?.faehigkeiten?.joinToString(", ") { it.trimEnd('.') } ?: "",
            hinweis = "z. B. Schimmelresistent, Kompakt")
        inhalt.addView(TextView(a).apply { text = "Kartenfarbe"; textSize = 12f; setPadding(0, pad / 2, 0, 0) })
        val farben = Sortenkatalog.PALETTEN.entries.toList()
        val farbWahl = Spinner(a).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, farben.map { it.value.first })
            setSelection(farben.indexOfFirst { it.key == (s?.farbe ?: "neutral") }.coerceAtLeast(0))
        }
        inhalt.addView(farbWahl)

        laden.setOnClickListener {
            val u = link.text.toString().trim()
            if (!u.startsWith("http")) { Toast.makeText(a, "Bitte einen Link mit https:// eintragen", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            laden.isEnabled = false; laden.text = "Lade …"
            thread {
                val f = runCatching { SortenLader.lade(u) }
                a.runOnUiThread {
                    laden.isEnabled = true; laden.text = "🌐 Daten von Link laden"
                    val fund = f.getOrNull()
                    if (fund == null) { Toast.makeText(a, "Seite nicht lesbar: ${f.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                    fun setze(e: EditText, w: String?) { if (w != null && e.text.isBlank()) e.setText(w) }
                    setze(name, fund.name); setze(zuechter, fund.zuechter); setze(genetik, fund.genetik)
                    fund.typ?.let { typ.setText(it) }
                    fund.indica?.let { indica.setText(it.toString()) }
                    fund.thc?.let { thc.setText(it.toString()) }
                    setze(tage, fund.blueteTage); fund.blueteWochen?.let { if (wochen.text.isBlank()) wochen.setText(it.toString()) }
                    setze(hoehe, fund.hoehe); setze(ertrag, fund.ertrag); setze(aroma, fund.aroma)
                    Toast.makeText(a, "${fund.anzahl()} Angaben gefunden – bitte prüfen", Toast.LENGTH_LONG).show()
                }
            }
        }

        val dlg = AlertDialog.Builder(a).setTitle(if (s == null) "Neue Sorte" else "Sorte bearbeiten")
            .setView(ScrollView(a).apply { addView(inhalt) })
            .setPositiveButton("Speichern", null)
            .setNegativeButton("Abbrechen", null)
            .show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = name.text.toString().trim()
            if (n.isEmpty()) { name.error = "Name fehlt"; return@setOnClickListener }
            val ind = indica.text.toString().toIntOrNull()?.coerceIn(0, 100) ?: 50
            val id = s?.id ?: ("eigen-" + n.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-') + "-" + System.currentTimeMillis() % 100000)
            val neu = Sorte(
                id, n, zuechter.text.toString().trim(), genetik.text.toString().trim(), typ.text.toString().trim(),
                ind, 100 - ind, thc.text.toString().toIntOrNull() ?: 0, tage.text.toString().trim(),
                wochen.text.toString().toIntOrNull() ?: 0, hoehe.text.toString().trim(), ertrag.text.toString().trim(),
                aroma.text.toString().trim(),
                faehig.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }.map { if (it.endsWith(".")) it else "$it." },
                farben[farbWahl.selectedItemPosition].key, link.text.toString().trim(),
            )
            Sortenkatalog.speichere(a, neu)
            dlg.dismiss()
            fertig(neu)
        }
    }
}
