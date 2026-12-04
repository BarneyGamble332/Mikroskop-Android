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

/** Einfaches Liniendiagramm: Anteil klar / milchig / bernstein über die Zeit. */
class VerlaufDiagramm @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private var daten: List<Messung> = emptyList()
    private val dichte = resources.displayMetrics.density
    private val linie = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * dichte }
    private val punkt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val raster = Paint().apply { color = Color.argb(50, 255, 255, 255); strokeWidth = 1f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 255, 255, 255); textSize = 11f * dichte }

    fun zeige(m: List<Messung>) { daten = m.sortedBy { it.zeit }; invalidate() }

    override fun onDraw(c: Canvas) {
        val l = 34f * dichte; val r = width - 10f * dichte; val o = 10f * dichte; val u = height - 24f * dichte
        for (p in 0..100 step 25) {
            val y = u - (u - o) * p / 100f
            c.drawLine(l, y, r, y, raster)
            c.drawText("$p %", 2f * dichte, y + 4f * dichte, text)
        }
        if (daten.isEmpty()) { c.drawText("Noch keine Messungen", l + 10 * dichte, (o + u) / 2, text); return }
        val t0 = daten.first().zeit; val t1 = daten.last().zeit
        fun xVon(t: Long) = if (t1 == t0) (l + r) / 2 else l + (r - l) * (t - t0).toFloat() / (t1 - t0)
        fun yVon(p: Float) = u - (u - o) * p / 100f
        val fmt = SimpleDateFormat("dd.MM.", Locale.GERMANY)
        c.drawText(fmt.format(Date(t0)), l, height - 6f * dichte, text)
        if (t1 != t0) c.drawText(fmt.format(Date(t1)), r - 40f * dichte, height - 6f * dichte, text)
        for (k in Klasse.values()) {
            linie.color = Zeichnen.farbe(k); punkt.color = Zeichnen.farbe(k)
            val pfad = Path()
            daten.forEachIndexed { i, m ->
                val wert = m.prozent(when (k) { Klasse.KLAR -> m.klar; Klasse.MILCHIG -> m.milchig; Klasse.BERNSTEIN -> m.bernstein })
                val x = xVon(m.zeit); val y = yVon(wert)
                if (i == 0) pfad.moveTo(x, y) else pfad.lineTo(x, y)
                c.drawCircle(x, y, 3.5f * dichte, punkt)
            }
            c.drawPath(pfad, linie)
        }
    }
}
