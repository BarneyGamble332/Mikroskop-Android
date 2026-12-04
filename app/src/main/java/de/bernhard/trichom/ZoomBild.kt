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

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { einpassen() }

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
        skalierer.onTouchEvent(e)
        if (!skalierer.isInProgress) gesten.onTouchEvent(e)
        if (zoom > 1.01f) parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }

    override fun onDraw(c: Canvas) {
        val b = bild ?: return
        c.drawBitmap(b, m, malen)
        if (punkte.isNotEmpty()) {
            val pts = punkte.flatMap { listOf(it.x, it.y) }.toFloatArray(); m.mapPoints(pts)
            for (i in pts.indices step 2) c.drawCircle(pts[i], pts[i + 1], 9f, punktStift)
            if (pts.size >= 4) c.drawLine(pts[0], pts[1], pts[2], pts[3], punktStift)
        }
    }

    /** Aktueller Bildpunkt-pro-Bildschirmpunkt-Faktor (für Hinweise). */
    fun zoomStufe() = max(1f, zoom)
}
