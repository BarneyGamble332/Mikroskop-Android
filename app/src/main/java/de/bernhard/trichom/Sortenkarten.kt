package de.bernhard.trichom

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Sortendaten (Herstellerangaben) für die Grundkarte */
data class Sorte(
    val id: String, val name: String, val zuechter: String, val genetik: String, val typ: String,
    val indica: Int, val sativa: Int, val thc: Int, val blueteTage: String, val blueteWochen: Int,
    val hoehe: String, val ertrag: String, val aroma: String, val faehigkeiten: List<String>,
    /** Rahmenfarbe (Schlüssel aus Sortenkatalog.PALETTEN) */
    val farbe: String = "neutral",
    val link: String = "",
) {
    /** Rahmen, Innenfläche, helle Felder, Schrift */
    val farben: IntArray get() = Sortenkatalog.PALETTEN[farbe]?.second ?: Sortenkatalog.NEUTRAL

    fun json() = org.json.JSONObject().put("id", id).put("name", name).put("zuechter", zuechter).put("genetik", genetik)
        .put("typ", typ).put("indica", indica).put("sativa", sativa).put("thc", thc).put("blueteTage", blueteTage)
        .put("blueteWochen", blueteWochen).put("hoehe", hoehe).put("ertrag", ertrag).put("aroma", aroma)
        .put("faehigkeiten", org.json.JSONArray(faehigkeiten)).put("farbe", farbe).put("link", link)

    companion object {
        fun aus(o: org.json.JSONObject) = Sorte(
            o.getString("id"), o.optString("name"), o.optString("zuechter"), o.optString("genetik"), o.optString("typ"),
            o.optInt("indica", 50), o.optInt("sativa", 50), o.optInt("thc"), o.optString("blueteTage"), o.optInt("blueteWochen"),
            o.optString("hoehe"), o.optString("ertrag"), o.optString("aroma"),
            o.optJSONArray("faehigkeiten")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            o.optString("farbe", "neutral"), o.optString("link"),
        )
    }
}

object Sortenkatalog {
    val NEUTRAL = intArrayOf(0xFF444441.toInt(), 0xFFB4B2A9.toInt(), 0xFFF1EFE8.toInt(), 0xFF2C2C2A.toInt())
    /** Schlüssel → (Anzeige, Farben) */
    val PALETTEN = linkedMapOf(
        "weiss" to ("Weiß / Silber" to intArrayOf(0xFF2C2C2A.toInt(), 0xFFD3D1C7.toInt(), 0xFFF1EFE8.toInt(), 0xFF2C2C2A.toInt())),
        "gruen" to ("Grün / Lila" to intArrayOf(0xFF26215C.toInt(), 0xFF97C459.toInt(), 0xFFEAF3DE.toInt(), 0xFF173404.toInt())),
        "lila" to ("Lila" to intArrayOf(0xFF26215C.toInt(), 0xFFAFA9EC.toInt(), 0xFFEEEDFE.toInt(), 0xFF26215C.toInt())),
        "bernstein" to ("Bernstein" to intArrayOf(0xFF412402.toInt(), 0xFFEF9F27.toInt(), 0xFFFAEEDA.toInt(), 0xFF412402.toInt())),
        "rot" to ("Rot" to intArrayOf(0xFF501313.toInt(), 0xFFF09595.toInt(), 0xFFFCEBEB.toInt(), 0xFF501313.toInt())),
        "blau" to ("Blau" to intArrayOf(0xFF042C53.toInt(), 0xFF85B7EB.toInt(), 0xFFE6F1FB.toInt(), 0xFF042C53.toInt())),
        "neutral" to ("Grau" to NEUTRAL),
    )

    private val eingebaut = listOf(
        Sorte("white-widow-xxl", "White Widow XXL", "Barney's Farm", "Brazilian × South Indian", "Feminisiert",
            75, 25, 26, "60–65 Tage", 9, "100–120 cm", "600–700 g/m²",
            "Würzig, Kiefer und süße Skunk-Zitrus – ein Amsterdamer Klassiker.",
            listOf("Schimmelresistent.", "Kältefest.", "Kompakt und buschig.", "XXL-Ertrag."), "weiss",
            "https://www.barneysfarm.de/white-widow-xxl-593"),
        Sorte("gorilla-zkittlez", "Gorilla Zkittlez", "Barney's Farm", "Gorilla Glue × Original Z", "Feminisiert",
            60, 40, 32, "55–65 Tage", 9, "100–140 cm", "700–800 g/m²",
            "Beere, Frucht und Kiefer – süß, harzig, schwer.",
            listOf("Sehr potent.", "Schnelle Blütenbildung.", "Starker Duft.", "Phänotypen streuen."), "gruen",
            "https://www.barneysfarm.de/gorilla-zkittlez-459"),
    )

    private const val PREFS = "sorten"

    /** eigene und bearbeitete Sorten (gleiche ID überschreibt eine eingebaute) */
    fun eigene(ctx: Context): List<Sorte> = runCatching {
        val a = org.json.JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("eigene", "[]"))
        (0 until a.length()).map { Sorte.aus(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun alle(ctx: Context): List<Sorte> {
        val e = eigene(ctx)
        return eingebaut.map { b -> e.firstOrNull { it.id == b.id } ?: b } + e.filter { x -> eingebaut.none { it.id == x.id } }
    }

    fun speichere(ctx: Context, s: Sorte) {
        val l = eigene(ctx).filter { it.id != s.id } + s
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("eigene", org.json.JSONArray(l.map { it.json() }).toString()).apply()
    }

    fun loesche(ctx: Context, id: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("eigene", org.json.JSONArray(eigene(ctx).filter { it.id != id }.map { it.json() }).toString()).apply()
    }

    fun istEingebaut(id: String) = eingebaut.any { it.id == id }

    fun von(ctx: Context, id: String) = alle(ctx).firstOrNull { it.id == id }

    /** Sorte einer Pflanze: gewählt oder am Namen erkannt */
    fun fuer(ctx: Context, p: PflanzeInfo): Sorte? {
        if (p.sorte == "-") return null
        von(ctx, p.sorte)?.let { return it }
        val n = p.name.lowercase().replace(" ", "")
        return alle(ctx).firstOrNull { s -> s.name.lowercase().replace(" ", "").let { it.length >= 4 && it in n } }
            ?: when {
                "whitewidow" in n || n.startsWith("ww") -> von(ctx, "white-widow-xxl")
                "gorilla" in n || "zkittlez" in n || "zkittles" in n -> von(ctx, "gorilla-zkittlez")
                else -> null
            }
    }
}

/** Eine Karte im Stapel */
sealed class Karte {
    data class Grund(val p: PflanzeInfo, val sorte: Sorte?, val bild: String?) : Karte()
    data class Foto(val p: PflanzeInfo, val sorte: Sorte?, val ort: String, val zeit: Long) : Karte()
}

object Kartenstapel {
    /** Grundkarte + eine Karte je eigenem Foto der Pflanze (keine Mikroskopbilder), älteste zuerst */
    fun karten(ctx: Context, p: PflanzeInfo): List<Karte> {
        val sorte = Sortenkatalog.fuer(ctx, p)
        val fotos = ArrayList<Pair<String, Long>>()
        Messungen.alle(ctx).filter { it.pflanze == p.name && it.istFoto && it.bild.isNotBlank() }.forEach { fotos += it.bild to it.zeit }
        val ordner = "/${Bildablage.HAUPTORDNER}/${Bildablage.ordnerName(p.name)}/"
        Growroom.fotos(ctx).filter { it.gespeichert.contains(ordner) && File(it.gespeichert).exists() }.forEach { fotos += it.gespeichert to it.zeit }
        val sortiert = fotos.distinctBy { it.first }.sortedBy { it.second }
        val cover = p.cover.takeIf { it.isNotBlank() && (it.startsWith("content:") || File(it).exists()) }
        return listOf(Karte.Grund(p, sorte, cover ?: sortiert.lastOrNull()?.first)) +
            sortiert.map { (o, z) -> Karte.Foto(p, sorte, o, z) }
    }
}

/** Stapel zum Durchwischen (Stil Sammelkarte) */
class KartenStapelView(ctx: Context) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private var karten: List<Karte> = emptyList()
    var index = 0; private set
    var beimWechsel: (Int, Int) -> Unit = { _, _ -> }
    var beimLangDruck: (Karte) -> Unit = {}
    private var vorne: View? = null
    private val bilder = object : LruCache<String, Bitmap>(6) {}
    private val haupt = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var startX = 0f; private var startY = 0f; private var ziehen = false
    private val gesten = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onLongPress(e: MotionEvent) { if (!ziehen) karten.getOrNull(index)?.let(beimLangDruck) }
    })

    fun setze(k: List<Karte>, start: Int = 0) {
        karten = k; index = start.coerceIn(0, (k.size - 1).coerceAtLeast(0)); baue()
    }

    private fun kartenBreite() = width - (20 * d).toInt()

    override fun onMeasure(w: Int, h: Int) {
        val breite = MeasureSpec.getSize(w)
        val kb = breite - (20 * d).toInt()
        val hoehe = (kb * 88f / 63f).toInt() + (16 * d).toInt()
        super.onMeasure(w, MeasureSpec.makeMeasureSpec(hoehe, MeasureSpec.EXACTLY))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w != ow) post { baue() }
    }

    private fun baue() {
        removeAllViews()
        if (karten.isEmpty() || width == 0) return
        val kb = kartenBreite(); val kh = (kb * 88f / 63f).toInt()
        // dahinterliegende Karten als Rand andeuten
        for (j in 2 downTo 1) {
            val k = karten.getOrNull(index + j) ?: continue
            val f = farbenVon(k)
            addView(View(context).apply {
                background = rund(f[0], 14 * d)
                rotation = if (j == 1) 2.5f else -2f; translationY = j * 5 * d; alpha = 0.9f
            }, LayoutParams(kb, kh, Gravity.CENTER_HORIZONTAL))
        }
        val v = karteView(karten[index], kb, kh)
        vorne = v
        addView(v, LayoutParams(kb, kh, Gravity.CENTER_HORIZONTAL))
        beimWechsel(index, karten.size)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        gesten.onTouchEvent(e)
        val v = vorne ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX = e.x; startY = e.y; ziehen = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - startX; val dy = e.y - startY
                if (!ziehen && abs(dx) > slop && abs(dx) > abs(dy)) { ziehen = true; parent?.requestDisallowInterceptTouchEvent(true) }
                if (ziehen) { v.translationX = dx; v.rotation = dx / width * 12f }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dx = e.x - startX
                val weiter = ziehen && abs(dx) > width / 4f &&
                    ((dx < 0 && index < karten.size - 1) || (dx > 0 && index > 0))
                if (weiter) {
                    v.animate().translationX(if (dx < 0) -width * 1.3f else width * 1.3f).rotation(if (dx < 0) -20f else 20f)
                        .setDuration(180).withEndAction { index += if (dx < 0) 1 else -1; baue() }.start()
                } else v.animate().translationX(0f).rotation(0f).setDuration(150).start()
                parent?.requestDisallowInterceptTouchEvent(false)
                ziehen = false
            }
        }
        return true
    }

    fun zu(i: Int) { if (i in karten.indices) { index = i; baue() } }

    /** nach Änderungen (Ausschnitt, Sorte …) neu zeichnen */
    fun neuZeichnen(k: List<Karte>? = null) {
        if (k != null) karten = k
        index = index.coerceIn(0, (karten.size - 1).coerceAtLeast(0)); baue()
    }

    // ------------------------------------------------------------------ Kartenaufbau
    private fun farbenVon(k: Karte) = when (k) {
        is Karte.Grund -> k.sorte?.farben ?: Sortenkatalog.NEUTRAL
        is Karte.Foto -> k.sorte?.farben ?: Sortenkatalog.NEUTRAL
    }

    private fun rund(farbe: Int, r: Float, rand: Int? = null) = GradientDrawable().apply {
        setColor(farbe); cornerRadius = r
        rand?.let { setStroke((1 * d).toInt().coerceAtLeast(1), it) }
    }

    private fun text(t: CharSequence, sp: Float, farbe: Int, fett: Boolean = false) = TextView(context).apply {
        text = t; textSize = sp; setTextColor(farbe); if (fett) setTypeface(typeface, Typeface.BOLD)
    }

    private fun pip(t: String, bg: Int, fg: Int, rand: Int) = TextView(context).apply {
        text = t; textSize = 11f; setTextColor(fg); gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg); setStroke((1 * d).toInt(), rand) }
    }

    private fun leiste(links: View, rechts: View?, hell: Int, rand: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = rund(hell, 6 * d, rand)
        setPadding((8 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
        addView(links, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        rechts?.let { addView(it) }
    }

    private fun karteView(k: Karte, kb: Int, kh: Int): View {
        val f = farbenVon(k)
        val rahmen = f[0]; val innen = f[1]; val hell = f[2]; val schrift = f[3]
        val randfarbe = Color.argb(140, Color.red(schrift), Color.green(schrift), Color.blue(schrift))
        val p = when (k) { is Karte.Grund -> k.p; is Karte.Foto -> k.p }
        val sorte = when (k) { is Karte.Grund -> k.sorte; is Karte.Foto -> k.sorte }
        val aussen = FrameLayout(context).apply {
            background = rund(rahmen, 14 * d); setPadding((9 * d).toInt(), (9 * d).toInt(), (9 * d).toInt(), (9 * d).toInt())
        }
        val spalte = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; background = rund(innen, 8 * d)
            setPadding((7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt())
        }
        aussen.addView(spalte, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val pipGroesse = (20 * d).toInt()
        fun pips(vararg ps: TextView) = LinearLayout(context).apply {
            ps.forEach { addView(it, LinearLayout.LayoutParams(pipGroesse, pipGroesse).apply { leftMargin = (3 * d).toInt() }) }
        }
        val datumFmt = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY)

        // ---- Namensleiste
        val phaseFoto = (k as? Karte.Foto)?.let { p.phaseAm(Instant.ofEpochMilli(it.zeit).atZone(ZoneId.systemDefault()).toLocalDate()) }
        val kopfPips = when (k) {
            is Karte.Grund -> pips(
                pip("${sorte?.blueteWochen ?: "?"}", hell, schrift, randfarbe),
                pip("B", Phase.BLUETE.farbe, Color.WHITE, randfarbe))
            is Karte.Foto -> phaseFoto?.let { (ph, t) ->
                pips(pip(ph.kurz, ph.farbe, Color.WHITE, randfarbe), pip("${(t - 1) / 7 + 1}", hell, schrift, randfarbe))
            }
        }
        spalte.addView(leiste(text(p.name, 16f, schrift, true).apply { maxLines = 1 }, kopfPips, hell, randfarbe))

        // ---- Bild
        val bildRahmen = FrameLayout(context).apply { setBackgroundColor(0xFF2C2C2A.toInt()) }
        val bild = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        bildRahmen.addView(bild, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val innenBreite = kb - (32 * d).toInt()
        spalte.addView(bildRahmen, LinearLayout.LayoutParams(MATCH_PARENT, (innenBreite / KartenBild.SEITE).toInt()).apply {
            topMargin = (6 * d).toInt(); bottomMargin = (6 * d).toInt()
        })
        val ort = when (k) { is Karte.Grund -> k.bild; is Karte.Foto -> k.ort }
        if (ort == null) bild.setImageDrawable(BlueteZeichnung(innen, hell))
        else {
            val schl = ort + "|" + KartenBild.einst(context, ort).text()
            val c = bilder.get(schl)
            if (c != null) bild.setImageBitmap(c) else {
                bild.setImageDrawable(BlueteZeichnung(innen, hell))
                Thread {
                    val b = runCatching { KartenBild.fuerKarte(context, ort, 1000) }.getOrNull()
                    if (b != null) haupt.post { bilder.put(schl, b); bild.setImageBitmap(b) }
                }.start()
            }
        }

        // ---- Typzeile
        val typ = when (k) {
            is Karte.Grund -> if (sorte != null) "${sorte.typ} — Indica ${sorte.indica} / Sativa ${sorte.sativa}" else "Sorte unbekannt"
            is Karte.Foto -> phaseFoto?.let { (ph, t) -> "${ph.anzeige} — Woche ${(t - 1) / 7 + 1}, Tag $t" } ?: "Vor dem Start"
        }
        val typRechts = when (k) {
            is Karte.Grund -> sorte?.zuechter ?: ""
            is Karte.Foto -> datumFmt.format(Date(k.zeit))
        }
        spalte.addView(leiste(text(typ, 12f, schrift, true).apply { maxLines = 1 },
            text(typRechts, 10f, randfarbe), hell, randfarbe))

        // ---- Textfeld
        val feld = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; background = rund(hell, 4 * d, randfarbe)
            setPadding((9 * d).toInt(), (7 * d).toInt(), (9 * d).toInt(), (7 * d).toInt())
        }
        spalte.addView(feld, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = (6 * d).toInt() })
        when (k) {
            is Karte.Grund -> {
                if (sorte != null) {
                    feld.addView(text(sorte.faehigkeiten.joinToString(" "), 12.5f, schrift, true))
                    feld.addView(text(sorte.genetik, 12f, schrift))
                    feld.addView(View(context).apply { setBackgroundColor(randfarbe) },
                        LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { topMargin = (5 * d).toInt(); bottomMargin = (4 * d).toInt() })
                    feld.addView(text("„${sorte.aroma}“", 12f, schrift).apply { setTypeface(Typeface.SERIF, Typeface.ITALIC) })
                } else {
                    feld.addView(text(p.beschreibung.ifBlank { "Lange drücken, um die Sorte zu wählen." }, 12f, schrift))
                }
            }
            is Karte.Foto -> werteFuer(k).forEach { feld.addView(text(it, 12f, schrift)) }
        }

        // ---- Fußzeile mit Stärke
        val fuss = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        val fussText = when (k) {
            is Karte.Grund -> sorte?.let { "Blüte ${it.blueteTage} · ${it.hoehe} · ${it.ertrag}" } ?: ""
            is Karte.Foto -> sorte?.name ?: ""
        }
        fuss.addView(text(fussText, 10f, schrift).apply { maxLines = 2 }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val staerke = when (k) {
            is Karte.Grund -> sorte?.let { "${it.thc} / ${it.blueteWochen}" } ?: "– / –"
            is Karte.Foto -> phaseFoto?.let { (ph, t) -> phasenWoche(ph, t) } ?: "–"
        }
        fuss.addView(text(staerke, 15f, schrift, true).apply {
            background = rund(hell, 6 * d, randfarbe); setPadding((10 * d).toInt(), (3 * d).toInt(), (10 * d).toInt(), (3 * d).toInt())
        })
        spalte.addView(fuss, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (6 * d).toInt() })
        return aussen
    }

    /** Werte zum Zeitpunkt eines Fotos: Klima, letzte Trichom-Messung, Notizen des Tages */
    private fun werteFuer(k: Karte.Foto): List<String> {
        val ctx = context
        val l = ArrayList<String>()
        val tag = Instant.ofEpochMilli(k.zeit).atZone(ZoneId.systemDefault()).toLocalDate()
        // Klimawerte nur, wenn die Pflanze zu dieser Zeit im Raum stand (Zuordnung unter Überwachung)
        val klima = if (!Growroom.standImRaum(ctx, k.p.name, k.zeit)) null else Growroom.raumTemperaturen(ctx).filter { it.quelle == "govee" && abs(it.zeit - k.zeit) < 90 * 60_000L }
            .minByOrNull { abs(it.zeit - k.zeit) }
        if (klima != null) l += "🌡 %.1f °C".format(klima.temp) + (klima.feuchte?.let { f ->
            "   💧 %.0f %%   VPD %.2f".format(f, Growroom.vpd(klima.temp, f))
        } ?: "")
        val m = Messungen.alle(ctx).filter {
            it.pflanze == k.p.name && !it.istFoto && it.n > 0 && it.zeit <= k.zeit + 12 * 3_600_000L && it.zeit >= k.zeit - 7 * 86_400_000L
        }.maxByOrNull { it.zeit }
        if (m != null) l += "🔬 klar %d · milchig %d · bernstein %d %%".format(
            Math.round(100f * m.klar / m.n), Math.round(100f * m.milchig / m.n), Math.round(100f * m.bernstein / m.n)) +
            "  (${SimpleDateFormat("dd.MM.", Locale.GERMANY).format(Date(m.zeit))})"
        k.p.notizen.filter { it.tag == tag }.forEach { n -> l += "${n.art.symbol} ${n.art.anzeige}" + (if (n.text.isNotBlank()) ": ${n.text}" else "") }
        if (l.isEmpty()) l += "Keine Messwerte von diesem Tag."
        return l
    }
}

/** einfache gezeichnete Blüte, solange es kein eigenes Foto gibt */
class BlueteZeichnung(private val gruen: Int, private val hell: Int) : android.graphics.drawable.Drawable() {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds; val w = b.width().toFloat(); val h = b.height().toFloat()
        p.color = 0xFF444441.toInt(); c.drawRect(b, p)
        val cx = w / 2; val s = minOf(w, h) / 150f
        p.color = 0xFF3B6D11.toInt(); c.drawRect(cx - 3 * s, h * 0.45f, cx + 3 * s, h, p)
        p.color = 0xFF639922.toInt(); c.drawOval(cx - 38 * s, h * 0.62f - 42 * s, cx + 38 * s, h * 0.62f + 42 * s, p)
        p.color = gruen
        c.drawOval(cx - 38 * s, h * 0.46f - 30 * s, cx + 14 * s, h * 0.46f + 30 * s, p)
        c.drawOval(cx - 12 * s, h * 0.47f - 28 * s, cx + 36 * s, h * 0.47f + 28 * s, p)
        c.drawOval(cx - 20 * s, h * 0.3f - 24 * s, cx + 20 * s, h * 0.3f + 24 * s, p)
        p.color = hell
        val punkte = listOf(-18 to 0.4f, 10 to 0.36f, -5 to 0.53f, 20 to 0.58f, -22 to 0.65f, 5 to 0.73f, 0 to 0.23f, 25 to 0.46f, -28 to 0.52f)
        for ((dx, fy) in punkte) c.drawCircle(cx + dx * s, h * fy, 3 * s, p)
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}
