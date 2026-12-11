package de.bernhard.trichom

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import java.time.LocalDate
import java.time.YearMonth

/**
 * Monatskalender mit Balken: je Woche eine Zeile, darin je Pflanze ein farbiger Balken
 * (Farbe = Phase), Kürzel + Phasenwoche (z. B. BW3) am Balkenanfang, darunter die Symbole des Tages.
 * Balken laufen nur bis heute.
 */
class KalenderBalken(ctx: Context) : View(ctx) {

    /** Ereignis-Symbole je (Pflanze, Tag), z. B. "💧🔬" */
    var symbole: (String, LocalDate) -> String = { _, _ -> "" }
    var beiTag: (LocalDate) -> Unit = {}
    var beiPflanze: (String, LocalDate) -> Unit = { _, _ -> }
    var beiPflanzeLang: (String, LocalDate) -> Unit = { _, _ -> }

    private var monat: YearMonth = YearMonth.now()
    private var pflanzen: List<PflanzeInfo> = emptyList()
    private var kuerzel: Map<String, String> = emptyMap()

    private val d = resources.displayMetrics.density
    private val kopfH = 24 * d          // Zeile mit Tagesnummern
    private val balkenH = 20 * d       // Balkenhöhe mit Notiz-Symbolen im Hintergrund
    private val spurAbstand = 3 * d
    private val zeilenAbstand = 8 * d

    private val zahl = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * d; textAlign = Paint.Align.CENTER }
    private val heuteKreis = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8BC34A.toInt() }
    private val balken = Paint(Paint.ANTI_ALIAS_FLAG)
    private val etikett = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11 * d; typeface = Typeface.DEFAULT_BOLD; color = 0xFF0F1410.toInt()
    }
    private val symbol = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * d; textAlign = Paint.Align.CENTER; alpha = 150 }
    private val linie = Paint().apply { color = 0x22FFFFFF; strokeWidth = 1f }
    private val zeilenHG = Paint().apply { color = 0xFF1A221B.toInt() }

    /** Aufbau der Zeilen: Wochenbeginn + Pflanzen mit Spur in dieser Woche */
    private data class Zeile(val montag: LocalDate, val spuren: List<PflanzeInfo>, val oben: Float, val hoehe: Float)
    private var zeilen: List<Zeile> = emptyList()

    fun setze(m: YearMonth, p: List<PflanzeInfo>) {
        monat = m; pflanzen = p; kuerzel = Pflanzen.kuerzel(p)
        neuAufbauen(); requestLayout(); invalidate()
    }

    /** Phase an einem Tag – Balken laufen nur bis heute, nicht in die Zukunft */
    private fun aktiv(p: PflanzeInfo, t: LocalDate): Pair<Phase, Int>? =
        if (t.isAfter(LocalDate.now())) null else p.phaseAm(t)?.takeIf { it.first != Phase.LAGERUNG }

    private fun neuAufbauen() {
        val erster = monat.atDay(1)
        var montag = erster.minusDays((erster.dayOfWeek.value - 1).toLong())
        val l = ArrayList<Zeile>()
        var y = 0f
        while (!montag.isAfter(monat.atEndOfMonth())) {
            val m0 = montag
            val spuren = pflanzen.filter { p -> (0..6).any { aktiv(p, m0.plusDays(it.toLong())) != null } }
            val h = kopfH + spuren.size * (balkenH + spurAbstand) + zeilenAbstand
            l.add(Zeile(montag, spuren, y, h))
            y += h
            montag = montag.plusWeeks(1)
        }
        zeilen = l
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        val h = (zeilen.lastOrNull()?.let { it.oben + it.hoehe } ?: 100f).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(c: Canvas) {
        val sw = width / 7f
        val heute = LocalDate.now()
        for (z in zeilen) {
            c.drawRect(0f, z.oben, width.toFloat(), z.oben + z.hoehe - zeilenAbstand / 2, zeilenHG)
            // Tagesnummern
            for (i in 0..6) {
                val t = z.montag.plusDays(i.toLong())
                val cx = sw * i + sw / 2
                val cy = z.oben + kopfH / 2
                val imMonat = t.month == monat.month
                if (t == heute) c.drawCircle(cx, cy, 11 * d, heuteKreis)
                zahl.color = when {
                    t == heute -> 0xFF0F1410.toInt()
                    imMonat -> 0xFFE8F0E4.toInt()
                    else -> 0x66E8F0E4
                }
                zahl.typeface = if (t == heute) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                c.drawText(t.dayOfMonth.toString(), cx, cy + 4.5f * d, zahl)
                if (i > 0) c.drawLine(sw * i, z.oben + kopfH, sw * i, z.oben + z.hoehe - zeilenAbstand / 2, linie)
            }
            // Balken je Pflanze
            z.spuren.forEachIndexed { s, p ->
                val yb = z.oben + kopfH + s * (balkenH + spurAbstand)
                val etiketten = ArrayList<Triple<String, RectF, Float>>()
                var i = 0
                while (i < 7) {
                    val t = z.montag.plusDays(i.toLong())
                    val ph = aktiv(p, t)
                    if (ph == null) { i++; continue }
                    // zusammenhängender Abschnitt gleicher Phase
                    var j = i
                    while (j + 1 < 7 && aktiv(p, z.montag.plusDays((j + 1).toLong()))?.first == ph.first) j++
                    val anfangEcht = aktiv(p, t.minusDays(1))?.first != ph.first
                    val endeEcht = aktiv(p, z.montag.plusDays((j + 1).toLong()))?.first != ph.first
                    val r = RectF(sw * i + (if (anfangEcht) 2 * d else 0f), yb, sw * (j + 1) - (if (endeEcht) 2 * d else 0f), yb + balkenH)
                    balken.color = ph.first.farbe
                    balken.alpha = if (t.month == monat.month || z.montag.plusDays(j.toLong()).month == monat.month) 255 else 110
                    c.drawRoundRect(r, if (anfangEcht || endeEcht) 6 * d else 0f, 6 * d, balken)
                    if (!anfangEcht) c.drawRect(r.left, r.top, r.left + 6 * d, r.bottom, balken)
                    if (!endeEcht) c.drawRect(r.right - 6 * d, r.top, r.right, r.bottom, balken)
                    etiketten += Triple("${kuerzel[p.name] ?: "?"} ${phasenWoche(ph.first, ph.second)}", r, yb)
                    i = j + 1
                }
                // Notiz-Symbole im Balken (Hintergrund), Kürzel darüber
                for (k in 0..6) {
                    val t = z.montag.plusDays(k.toLong())
                    if (aktiv(p, t) == null) continue
                    val sy = symbole(p.name, t)
                    if (sy.isEmpty()) continue
                    val kurz = if (sy.codePointCount(0, sy.length) > 3) sy.substring(0, sy.offsetByCodePoints(0, 2)) + "…" else sy
                    c.drawText(kurz, sw * k + sw / 2, yb + balkenH - 5f * d, symbol)
                }
                for ((text, r, y0) in etiketten) {
                    c.save(); c.clipRect(r)
                    c.drawText(text, r.left + 5 * d, y0 + balkenH - 5.5f * d, etikett)
                    c.restore()
                }
                etiketten.clear()
            }
        }
    }

    // ---------------------------------------------------------------- Antippen
    private fun treffer(x: Float, y: Float): Triple<LocalDate, PflanzeInfo?, Boolean>? {
        val z = zeilen.firstOrNull { y >= it.oben && y < it.oben + it.hoehe } ?: return null
        val tag = z.montag.plusDays((x / (width / 7f)).toInt().coerceIn(0, 6).toLong())
        val innen = y - z.oben
        if (innen < kopfH) return Triple(tag, null, true)
        val s = ((innen - kopfH) / (balkenH + spurAbstand)).toInt()
        val p = z.spuren.getOrNull(s) ?: return Triple(tag, null, false)
        return Triple(tag, p.takeIf { aktiv(it, tag) != null }, false)
    }

    private val gesten = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val (tag, p, kopf) = treffer(e.x, e.y) ?: return false
            if (p != null) beiPflanze(p.name, tag) else beiTag(tag)
            if (kopf) return true
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            val (tag, p, _) = treffer(e.x, e.y) ?: return
            if (p != null) beiPflanzeLang(p.name, tag)
        }
    })

    override fun onTouchEvent(e: MotionEvent) = gesten.onTouchEvent(e) || super.onTouchEvent(e)
}
