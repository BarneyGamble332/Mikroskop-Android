package de.bernhard.trichom.mini

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** Verlauf von Temperatur (orange) und Luftfeuchte (blau) – wie in der Hauptapp */
class VerlaufDiagramm(ctx: Context) : View(ctx) {
    private var werte: List<Wert> = emptyList()
    private var tage = 1
    private val d = resources.displayMetrics.density
    private val linie = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * d; color = Color.rgb(255, 152, 0) }
    private val feuchteLinie = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; color = Color.rgb(79, 195, 247) }
    private val feuchteText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(79, 195, 247); textSize = 10f * d; textAlign = Paint.Align.RIGHT }
    private val raster = Paint().apply { color = Color.argb(45, 255, 255, 255); strokeWidth = 1f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 255, 255, 255); textSize = 10f * d }
    private val tagFmt = SimpleDateFormat("EE dd.", Locale.GERMANY)
    private val stdFmt = SimpleDateFormat("HH", Locale.GERMANY)

    fun zeige(w: List<Wert>, t: Int) { werte = w; tage = t; invalidate() }

    override fun onDraw(c: Canvas) {
        val ende = System.currentTimeMillis(); val start = ende - tage * 86_400_000L
        val raum = werte.filter { it.zeit >= start && it.quelle == "govee" }
        val sicht = raum.ifEmpty { werte.filter { it.zeit >= start } }
        val mitFeuchte = raum.any { it.feuchte != null }
        val l = 30 * d; val r = width - (if (mitFeuchte) 30 else 6) * d; val o = 8 * d; val u = height - 18 * d
        if (sicht.isEmpty()) { c.drawText("Noch keine Messwerte in diesem Zeitraum", l + 8 * d, (o + u) / 2, text); return }
        var min = sicht.minOf { it.temp }.toInt() - 1f; var max = sicht.maxOf { it.temp }.toInt() + 2f
        if (max - min < 6) { val m = (max + min) / 2; min = m - 3; max = m + 3 }
        fun x(t: Long) = l + (r - l) * (t - start).toFloat() / (ende - start)
        fun y(v: Float) = u - (u - o) * (v - min) / (max - min)
        val schritt = if (max - min > 12) 4 else 2
        var g = (min.toInt() / schritt) * schritt.toFloat()
        while (g <= max) { if (g >= min) { c.drawLine(l, y(g), r, y(g), raster); c.drawText("${g.toInt()}°", 2 * d, y(g) + 4 * d, text) }; g += schritt }
        val k = Calendar.getInstance().apply { timeInMillis = start; set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }
        if (tage == 1) {
            // 24 h: alle 6 Stunden eine Linie
            k.add(Calendar.HOUR_OF_DAY, 1)
            while (k.timeInMillis < ende) {
                if (k.get(Calendar.HOUR_OF_DAY) % 6 == 0) {
                    val xx = x(k.timeInMillis); c.drawLine(xx, o, xx, u, raster)
                    c.drawText(stdFmt.format(k.time) + " Uhr", xx + 2 * d, height - 4 * d, text)
                }
                k.add(Calendar.HOUR_OF_DAY, 1)
            }
        } else {
            k.set(Calendar.HOUR_OF_DAY, 0); k.add(Calendar.DAY_OF_MONTH, 1)
            while (k.timeInMillis < ende) {
                val xx = x(k.timeInMillis); c.drawLine(xx, o, xx, u, raster)
                if (tage <= 14) c.drawText(tagFmt.format(k.time), xx + 2 * d, height - 4 * d, text)
                k.add(Calendar.DAY_OF_MONTH, 1)
            }
        }
        val p = Path(); var vor: Wert? = null
        for (m in sicht) {
            if (vor == null || m.zeit - vor.zeit > 2 * 3_600_000L) p.moveTo(x(m.zeit), y(m.temp)) else p.lineTo(x(m.zeit), y(m.temp))
            vor = m
        }
        c.drawPath(p, linie)
        if (mitFeuchte) {
            fun yf(v: Float) = u - (u - o) * v / 100f
            for (g2 in listOf(20, 40, 60, 80)) c.drawText("$g2%", width - 2 * d, yf(g2.toFloat()) + 4 * d, feuchteText)
            val pf = Path(); var vf: Wert? = null
            for (m in raum) {
                val f = m.feuchte ?: continue
                if (vf == null || m.zeit - vf.zeit > 2 * 3_600_000L) pf.moveTo(x(m.zeit), yf(f)) else pf.lineTo(x(m.zeit), yf(f))
                vf = m
            }
            c.drawPath(pf, feuchteLinie)
        }
    }
}
