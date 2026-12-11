package de.bernhard.trichom

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import kotlin.concurrent.thread

/**
 * Bildausschnitt und Drehung je Kartenbild. Das Bild selbst bleibt unverändert;
 * gespeichert wird nur, wie es auf der Karte gezeigt wird.
 */
object KartenBild {
    /** Seitenverhältnis des Bildfelds auf der Karte (Breite / Höhe) */
    const val SEITE = 1.4f
    private const val PREFS = "kartenbild"

    /** drehung in Grad; x, y, b: Ausschnitt relativ zum gedrehten Bild (b = Breite), x < 0 = automatisch mittig */
    data class Einst(val drehung: Int = 0, val x: Float = -1f, val y: Float = 0f, val b: Float = 1f) {
        fun text() = "$drehung;$x;$y;$b"
    }

    fun einst(ctx: Context, ort: String): Einst {
        val t = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ort, null) ?: return Einst()
        return runCatching { t.split(";").let { Einst(it[0].toInt(), it[1].toFloat(), it[2].toFloat(), it[3].toFloat()) } }.getOrDefault(Einst())
    }

    fun setze(ctx: Context, ort: String, e: Einst?) {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (e == null || e == Einst()) sp.remove(ort) else sp.putString(ort, e.text())
        sp.apply()
    }

    fun drehe(b: Bitmap, grad: Int): Bitmap =
        if (grad % 360 == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(grad.toFloat()) }, true)

    /** Ausschnitt in Pixeln des gedrehten Bildes */
    fun rechteck(e: Einst, w: Int, h: Int): RectF {
        if (e.x < 0f) {
            // automatisch: größter mittiger Ausschnitt im Kartenformat
            val bw: Float; val bh: Float
            if (w / h.toFloat() > SEITE) { bh = h.toFloat(); bw = bh * SEITE } else { bw = w.toFloat(); bh = bw / SEITE }
            return RectF((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2)
        }
        val bw = (e.b * w).coerceIn(10f, w.toFloat())
        val bh = (bw / SEITE).coerceAtMost(h.toFloat())
        val x = (e.x * w).coerceIn(0f, w - bw); val y = (e.y * h).coerceIn(0f, h - bh)
        return RectF(x, y, x + bw, y + bh)
    }

    /** Bild für die Karte: gedreht und zugeschnitten */
    fun fuerKarte(ctx: Context, ort: String, max: Int): Bitmap? {
        val roh = Bildablage.lade(ctx, ort, max * 2) ?: return null
        val e = einst(ctx, ort)
        val g = drehe(roh, e.drehung)
        val r = rechteck(e, g.width, g.height)
        val aus = Bitmap.createBitmap(g, r.left.toInt(), r.top.toInt(), r.width().toInt().coerceAtLeast(1), r.height().toInt().coerceAtLeast(1))
        val s = max / maxOf(aus.width, aus.height).toFloat()
        return if (s < 1f) Bitmap.createScaledBitmap(aus, (aus.width * s).toInt(), (aus.height * s).toInt(), true) else aus
    }

    /** Dialog: drehen und Ausschnitt wählen */
    fun bearbeiten(a: Activity, ort: String, fertig: () -> Unit) {
        val d = a.resources.displayMetrics.density
        thread {
            val roh = Bildablage.lade(a, ort, 1600)
            a.runOnUiThread {
                if (roh == null) { android.widget.Toast.makeText(a, "Bild nicht lesbar", android.widget.Toast.LENGTH_SHORT).show(); return@runOnUiThread }
                var e = einst(a, ort)
                val ansicht = AusschnittView(a)
                fun zeige() { ansicht.setze(drehe(roh, e.drehung), e) }
                zeige()
                val inhalt = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), 0) }
                inhalt.addView(TextView(a).apply {
                    text = "Rahmen verschieben, mit zwei Fingern größer/kleiner ziehen."; textSize = 13f
                })
                inhalt.addView(ansicht, LinearLayout.LayoutParams(MATCH_PARENT, (340 * d).toInt()))
                val knoepfe = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                knoepfe.addView(Button(a).apply {
                    text = "⟲ 90°"; setOnClickListener { e = ansicht.einst().copy(drehung = (e.drehung + 270) % 360, x = -1f); zeige() }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                knoepfe.addView(Button(a).apply {
                    text = "⟳ 90°"; setOnClickListener { e = ansicht.einst().copy(drehung = (e.drehung + 90) % 360, x = -1f); zeige() }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                knoepfe.addView(Button(a).apply {
                    text = "Mittig"; setOnClickListener { e = Einst(e.drehung); zeige() }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                inhalt.addView(knoepfe)
                AlertDialog.Builder(a).setTitle("Kartenbild").setView(inhalt)
                    .setPositiveButton("Übernehmen") { _, _ -> setze(a, ort, ansicht.einst().copy(drehung = e.drehung)); fertig() }
                    .setNeutralButton("Zurücksetzen") { _, _ -> setze(a, ort, null); fertig() }
                    .setNegativeButton("Abbrechen", null).show()
            }
        }
    }
}

/** zeigt das Bild mit verschiebbarem Rahmen im Kartenformat */
class AusschnittView(ctx: Context) : View(ctx) {
    private var bild: Bitmap? = null
    private var drehung = 0
    private val r = RectF()          // Ausschnitt in Bildpixeln
    private val anzeige = RectF()    // wo das Bild auf dem Bildschirm liegt
    private var faktor = 1f
    private val dunkel = Paint().apply { color = Color.argb(150, 0, 0, 0) }
    private val rahmen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * resources.displayMetrics.density; color = Color.WHITE }
    private val stift = Paint(Paint.FILTER_BITMAP_FLAG)
    private var letzt: Pair<Float, Float>? = null
    private val skala = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: ScaleGestureDetector): Boolean { skaliere(1f / g.scaleFactor); return true }
    })

    fun setze(b: Bitmap, e: KartenBild.Einst) {
        bild = b; drehung = e.drehung
        r.set(KartenBild.rechteck(e, b.width, b.height))
        invalidate()
    }

    fun einst(): KartenBild.Einst {
        val b = bild ?: return KartenBild.Einst(drehung)
        return KartenBild.Einst(drehung, r.left / b.width, r.top / b.height, r.width() / b.width)
    }

    private fun skaliere(s: Float) {
        val b = bild ?: return
        val cx = r.centerX(); val cy = r.centerY()
        var w = (r.width() * s).coerceIn(b.width * 0.1f, b.width.toFloat())
        var h = w / KartenBild.SEITE
        if (h > b.height) { h = b.height.toFloat(); w = h * KartenBild.SEITE }
        r.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        begrenze(); invalidate()
    }

    private fun begrenze() {
        val b = bild ?: return
        val dx = when { r.left < 0 -> -r.left; r.right > b.width -> b.width - r.right; else -> 0f }
        val dy = when { r.top < 0 -> -r.top; r.bottom > b.height -> b.height - r.bottom; else -> 0f }
        r.offset(dx, dy)
    }

    override fun onDraw(c: Canvas) {
        val b = bild ?: return
        faktor = minOf(width / b.width.toFloat(), height / b.height.toFloat())
        val w = b.width * faktor; val h = b.height * faktor
        anzeige.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        c.drawBitmap(b, null, anzeige, stift)
        val a = RectF(anzeige.left + r.left * faktor, anzeige.top + r.top * faktor, anzeige.left + r.right * faktor, anzeige.top + r.bottom * faktor)
        c.drawRect(anzeige.left, anzeige.top, anzeige.right, a.top, dunkel)
        c.drawRect(anzeige.left, a.bottom, anzeige.right, anzeige.bottom, dunkel)
        c.drawRect(anzeige.left, a.top, a.left, a.bottom, dunkel)
        c.drawRect(a.right, a.top, anzeige.right, a.bottom, dunkel)
        c.drawRect(a, rahmen)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        skala.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> letzt = e.x to e.y
            MotionEvent.ACTION_MOVE -> if (!skala.isInProgress && e.pointerCount == 1) {
                letzt?.let { (lx, ly) -> r.offset((e.x - lx) / faktor, (e.y - ly) / faktor); begrenze(); invalidate() }
                letzt = e.x to e.y
            }
            MotionEvent.ACTION_POINTER_UP -> letzt = null
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> letzt = null
        }
        if (letzt == null && e.actionMasked == MotionEvent.ACTION_MOVE) letzt = e.x to e.y
        return true
    }
}
