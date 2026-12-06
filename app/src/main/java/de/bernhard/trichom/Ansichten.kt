package de.bernhard.trichom

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Rahmen, der ein festes Seitenverhältnis einhält (Kamerabild + Overlay liegen deckungsgleich darin). */
class SeitenRahmen @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs) {
    private var verhaeltnis = 4f / 3f

    fun setzeVerhaeltnis(breite: Int, hoehe: Int) {
        if (breite <= 0 || hoehe <= 0) return
        val v = breite.toFloat() / hoehe
        if (v != verhaeltnis) { verhaeltnis = v; requestLayout() }
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val maxW = MeasureSpec.getSize(wSpec); val maxH = MeasureSpec.getSize(hSpec)
        var w = maxW; var h = (w / verhaeltnis).toInt()
        if (maxH in 1 until h) { h = maxH; w = (h * verhaeltnis).toInt() }
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }
}

/** Zeichnet erkannte Köpfe über das Live-Bild. */
class KopfOverlay @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private var ergebnis: Ergebnis? = null
    private val stift = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val schatten = Paint().apply { color = Color.argb(120, 0, 0, 0) }

    fun zeige(e: Ergebnis?) { ergebnis = e; invalidate() }

    override fun onDraw(c: Canvas) {
        val e = ergebnis ?: return
        if (e.bildBreite == 0) return
        val fx = width.toFloat() / e.bildBreite; val fy = height.toFloat() / e.bildHoehe
        e.maske?.let { m ->
            val mx = width.toFloat() / e.maskeBreite; val my = height.toFloat() / e.maskeHoehe
            for (y in 0 until e.maskeHoehe) for (x in 0 until e.maskeBreite)
                if (m[y * e.maskeBreite + x].toInt() == 0) c.drawRect(x * mx, y * my, (x + 1) * mx, (y + 1) * my, schatten)
        }
        for (k in e.koepfe) {
            if (k.ignoriert) continue
            stift.color = Zeichnen.farbe(k.klasse)
            c.drawCircle(k.x * fx, k.y * fy, (k.r * fx).coerceAtLeast(4f), stift)
        }
    }
}

/**
 * Gestapeltes Balkendiagramm: ein Balken je Messung (100 %), unten bernstein, dann milchig, oben klar,
 * Prozentwerte auf den Abschnitten; darunter Datum und Phasenwoche. Breiter als der Bildschirm -> seitlich wischen.
 */
class VerlaufDiagramm @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private var daten: List<Messung> = emptyList()
    /** Phasenwoche je Messung, z. B. "BW3" (optional) */
    var phase: (Messung) -> String? = { null }
    private val dichte = resources.displayMetrics.density
    private val balkenB = 46f * dichte
    private val abstand = 10f * dichte
    private val links = 30f * dichte
    private val unten = 34f * dichte
    private val oben = 6f * dichte
    private val flaeche = Paint(Paint.ANTI_ALIAS_FLAG)
    private val raster = Paint().apply { color = Color.argb(45, 255, 255, 255); strokeWidth = 1f }
    private val achse = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 255, 255, 255); textSize = 10f * dichte }
    private val wert = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * dichte; textAlign = Paint.Align.CENTER; isFakeBoldText = true
    }
    private val datum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255); textSize = 10f * dichte; textAlign = Paint.Align.CENTER
    }
    private val fmt = SimpleDateFormat("dd.MM.", Locale.GERMANY)

    fun zeige(m: List<Messung>) { daten = m.sortedBy { it.zeit }; requestLayout(); invalidate() }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val minB = resources.displayMetrics.widthPixels - (24 * dichte).toInt()
        val noetig = (links + daten.size * (balkenB + abstand) + abstand).toInt()
        setMeasuredDimension(maxOf(minB, noetig), MeasureSpec.getSize(hSpec))
    }

    override fun onDraw(c: Canvas) {
        val u = height - unten
        val hoehe = u - oben
        for (p in 0..100 step 25) {
            val y = u - hoehe * p / 100f
            c.drawLine(links, y, width.toFloat(), y, raster)
            c.drawText("$p", 2f * dichte, y + 4f * dichte, achse)
        }
        if (daten.isEmpty()) { c.drawText("Noch keine Messungen", links + 10 * dichte, u - hoehe / 2, achse); return }
        daten.forEachIndexed { i, m ->
            val x0 = links + abstand + i * (balkenB + abstand)
            val x1 = x0 + balkenB
            var y = u
            // von unten: bernstein, milchig, klar
            for ((k, anzahl) in listOf(Klasse.BERNSTEIN to m.bernstein, Klasse.MILCHIG to m.milchig, Klasse.KLAR to m.klar)) {
                val pz = m.prozent(anzahl)
                if (pz <= 0f) continue
                val h = hoehe * pz / 100f
                flaeche.color = Zeichnen.farbe(k)
                flaeche.alpha = if (k == Klasse.MILCHIG) 225 else 255
                c.drawRect(x0, y - h, x1, y, flaeche)
                if (h >= 13f * dichte) {
                    wert.color = if (k == Klasse.KLAR) Color.rgb(10, 40, 50) else Color.rgb(15, 20, 16)
                    c.drawText("%.0f".format(pz), (x0 + x1) / 2, y - h / 2 + 4f * dichte, wert)
                }
                y -= h
            }
            c.drawText(fmt.format(Date(m.zeit)), (x0 + x1) / 2, u + 13f * dichte, datum)
            phase(m)?.let { c.drawText(it, (x0 + x1) / 2, u + 26f * dichte, datum) }
        }
    }
}
