package de.bernhard.trichom

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Bildanzeige mit Zoom: zwei Finger zum Zoomen, ein Finger zum Verschieben,
 * Doppeltipp = 3-fach / zurück. Optional: Antippen liefert Bildkoordinaten (für den Maßstab).
 */
class ZoomBild @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private var bild: Bitmap? = null
    private val m = Matrix()
    private var grundSkala = 1f
    private var zoom = 1f
    private val malen = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Wird mit Bildkoordinaten aufgerufen, wenn gesetzt. */
    var beiTipp: ((Float, Float) -> Unit)? = null
    /** Punkte (in Bildkoordinaten), die eingezeichnet werden – z. B. Maßstab. */
    var punkte: List<PointF> = emptyList()
        set(v) { field = v; invalidate() }

    private val punktStift = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 60, 60); strokeWidth = 4f }

    // ---- ausgewählter Kreis (Bildkoordinaten x, y, r): verschieben und Größe ändern
    /** Auswahl [x, y, r] in Bildkoordinaten oder null */
    var auswahl: FloatArray? = null
        set(v) { field = v?.copyOf(); invalidate() }
    /** nach dem Verschieben/Größe ändern (beim Loslassen) */
    var beiAuswahlGeaendert: ((Float, Float, Float) -> Unit)? = null
    /** langes Drücken, Bildkoordinaten */
    var beiLangTipp: ((Float, Float) -> Unit)? = null
    private var ziehen = 0              // 0 = nein, 1 = verschieben, 2 = Größe
    private var versatzX = 0f; private var versatzY = 0f
    private val dichte = ctx.resources.displayMetrics.density
    private val auswahlStift = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * ctx.resources.displayMetrics.density; color = Color.rgb(255, 235, 59)
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(10f, 7f), 0f)
    }
    private val griff = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 235, 59) }
    private val griffRand = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 2f }

    private fun skala(): Float { val v = FloatArray(9); m.getValues(v); return v[Matrix.MSCALE_X] }
    private fun zuBild(x: Float, y: Float): FloatArray { val inv = Matrix(); m.invert(inv); val p = floatArrayOf(x, y); inv.mapPoints(p); return p }
    private fun zuSchirm(x: Float, y: Float): FloatArray { val p = floatArrayOf(x, y); m.mapPoints(p); return p }

    /** Griffpunkt rechts am Kreis (Bildschirmkoordinaten) */
    private fun griffPunkt(a: FloatArray) = zuSchirm(a[0] + a[2], a[1])

    private fun zieheAuswahl(e: MotionEvent): Boolean {
        val a = auswahl ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (e.pointerCount != 1) return false
                val g = griffPunkt(a)
                val dg = kotlin.math.hypot(e.x - g[0], e.y - g[1])
                val c = zuSchirm(a[0], a[1])
                val dc = kotlin.math.hypot(e.x - c[0], e.y - c[1])
                ziehen = when {
                    dg < 26 * dichte -> 2
                    dc < a[2] * skala() + 8 * dichte -> 1
                    else -> 0
                }
                if (ziehen == 1) { val p = zuBild(e.x, e.y); versatzX = p[0] - a[0]; versatzY = p[1] - a[1] }
                if (ziehen != 0) parent?.requestDisallowInterceptTouchEvent(true)
                return ziehen != 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (ziehen == 0) return false
                if (e.pointerCount > 1) { ziehen = 0; return false }
                val p = zuBild(e.x, e.y)
                if (ziehen == 1) { a[0] = p[0] - versatzX; a[1] = p[1] - versatzY }
                else a[2] = kotlin.math.hypot(p[0] - a[0], p[1] - a[1]).coerceIn(2f, 400f)
                invalidate(); return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (ziehen == 0) return false
                ziehen = 0
                beiAuswahlGeaendert?.invoke(a[0], a[1], a[2])
                return true
            }
        }
        return ziehen != 0
    }

    /** gleich großes Bild austauschen, Zoom und Ausschnitt bleiben */
    fun ersetzeBild(b: Bitmap) {
        val alt = bild
        if (alt == null || alt.width != b.width || alt.height != b.height) { setzeBild(b); return }
        bild = b; invalidate()
    }

    fun setzeBild(b: Bitmap?) {
        bild = b; zoom = 1f
        einpassen(); invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        // Größe der Ansicht ändert sich (z. B. Text darunter wird länger): Zoom und Ausschnitt behalten
        if (bild == null || ow == 0 || oh == 0 || zoom <= 1.01f) { einpassen(); return }
        val inv = Matrix(); m.invert(inv)
        val mitte = floatArrayOf(ow / 2f, oh / 2f); inv.mapPoints(mitte)
        val z = zoom
        einpassen(); zoom = 1f
        val p = floatArrayOf(mitte[0], mitte[1]); m.mapPoints(p)
        m.postTranslate(w / 2f - p[0], h / 2f - p[1])
        zoomeUm(z, w / 2f, h / 2f)
    }

    private fun einpassen() {
        val b = bild ?: return
        if (width == 0 || height == 0) return
        grundSkala = min(width.toFloat() / b.width, height.toFloat() / b.height)
        m.reset()
        m.postScale(grundSkala, grundSkala)
        m.postTranslate((width - b.width * grundSkala) / 2f, (height - b.height * grundSkala) / 2f)
    }

    private fun begrenzen() {
        val b = bild ?: return
        val r = RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()); m.mapRect(r)
        var dx = 0f; var dy = 0f
        dx = if (r.width() <= width) (width - r.width()) / 2f - r.left
             else if (r.left > 0) -r.left else if (r.right < width) width - r.right else 0f
        dy = if (r.height() <= height) (height - r.height()) / 2f - r.top
             else if (r.top > 0) -r.top else if (r.bottom < height) height - r.bottom else 0f
        m.postTranslate(dx, dy)
    }

    private fun zoomeUm(faktor: Float, fx: Float, fy: Float) {
        val neu = (zoom * faktor).coerceIn(1f, 12f)
        val f = neu / zoom
        zoom = neu
        m.postScale(f, f, fx, fy)
        begrenzen(); invalidate()
    }

    private val skalierer = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoomeUm(d.scaleFactor, d.focusX, d.focusY); return true }
    })

    private val gesten = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            m.postTranslate(-dx, -dy); begrenzen(); invalidate(); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zoom > 1.5f) { zoom = 1f; einpassen(); invalidate() } else zoomeUm(3f, e.x, e.y)
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            val cb = beiLangTipp ?: return
            val p = zuBild(e.x, e.y)
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            cb(p[0], p[1])
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val cb = beiTipp ?: return false
            val inv = Matrix(); m.invert(inv)
            val p = floatArrayOf(e.x, e.y); inv.mapPoints(p)
            val b = bild ?: return false
            if (p[0] in 0f..b.width.toFloat() && p[1] in 0f..b.height.toFloat()) cb(p[0], p[1])
            return true
        }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (zieheAuswahl(e)) return true
        skalierer.onTouchEvent(e)
        if (!skalierer.isInProgress) gesten.onTouchEvent(e)
        if (zoom > 1.01f) parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }

    override fun onDraw(c: Canvas) {
        val b = bild ?: return
        c.drawBitmap(b, m, malen)
        auswahl?.let { a ->
            val mitte = zuSchirm(a[0], a[1]); val r = a[2] * skala()
            c.drawCircle(mitte[0], mitte[1], r, auswahlStift)
            val g = griffPunkt(a)
            c.drawCircle(g[0], g[1], 9 * dichte, griff)
            c.drawCircle(g[0], g[1], 9 * dichte, griffRand)
        }
        if (punkte.isNotEmpty()) {
            val pts = punkte.flatMap { listOf(it.x, it.y) }.toFloatArray(); m.mapPoints(pts)
            for (i in pts.indices step 2) c.drawCircle(pts[i], pts[i + 1], 9f, punktStift)
            if (pts.size >= 4) c.drawLine(pts[0], pts[1], pts[2], pts[3], punktStift)
        }
    }

    /** Aktueller Bildpunkt-pro-Bildschirmpunkt-Faktor (für Hinweise). */
    fun zoomStufe() = max(1f, zoom)
}
