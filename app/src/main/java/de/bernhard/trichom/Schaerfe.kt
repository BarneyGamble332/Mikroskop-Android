package de.bernhard.trichom

import android.graphics.Bitmap
import android.os.SystemClock
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.min

/**
 * Schärfe einzelner Kamerabilder + Puffer der schärfsten Bilder der letzten Sekunden.
 *
 * Schärfemaß: Bild in 8×6 Kacheln, je Kachel Varianz des Laplace-Bildes; Mittel der besten 25 %.
 * So zählt der scharfe Teil (bei Makro ist immer nur ein Streifen scharf), nicht das ganze Bild.
 */
class SchaerfePuffer(
    private val fensterMs: Long = 3000,
    private val maxBilder: Int = 6,
    private val vergleichMs: Long = 10_000,
) {
    data class Kandidat(val bmp: Bitmap, val wert: Float, val zeit: Long)

    private val kandidaten = ArrayList<Kandidat>()
    private val verlauf = ArrayDeque<Pair<Long, Float>>()
    /** schärfster Wert seit dem Verbinden (absoluter Vergleich gegen "alles unscharf") */
    private var sitzungsMax = 0f

    companion object {
        /** gray: 8-Bit-Graubild beliebiger Größe */
        fun bewerte(gray: Mat): Float {
            val klein = Mat()
            val f = min(1.0, 320.0 / gray.cols())
            Imgproc.resize(gray, klein, Size(gray.cols() * f, gray.rows() * f), 0.0, 0.0, Imgproc.INTER_AREA)
            val lap = Mat()
            Imgproc.Laplacian(klein, lap, CvType.CV_16S, 3)
            val nx = 8; val ny = 6
            val kw = klein.cols() / nx; val kh = klein.rows() / ny
            val werte = ArrayList<Double>(nx * ny)
            val mittel = MatOfDouble(); val abw = MatOfDouble()
            for (y in 0 until ny) for (x in 0 until nx) {
                val roi = lap.submat(Rect(x * kw, y * kh, kw, kh))
                Core.meanStdDev(roi, mittel, abw)
                val s = abw.toArray()[0]
                werte.add(s * s)
                roi.release()
            }
            klein.release(); lap.release(); mittel.release(); abw.release()
            werte.sortDescending()
            val n = maxOf(1, werte.size / 4)
            return (werte.take(n).average()).toFloat()
        }
    }

    /** Neues Bild bewerten lassen; erzeugeBild wird nur aufgerufen, wenn das Bild in den Puffer kommt. */
    @Synchronized
    fun neu(wert: Float, erzeugeBild: () -> Bitmap?) {
        val jetzt = SystemClock.elapsedRealtime()
        verlauf.addLast(jetzt to wert)
        if (wert > sitzungsMax) sitzungsMax = wert
        while (verlauf.isNotEmpty() && jetzt - verlauf.first().first > vergleichMs) verlauf.removeFirst()
        kandidaten.removeAll { jetzt - it.zeit > fensterMs }
        val schlechtester = kandidaten.minByOrNull { it.wert }
        if (kandidaten.size < maxBilder || (schlechtester != null && wert > schlechtester.wert)) {
            val b = erzeugeBild() ?: return
            if (kandidaten.size >= maxBilder && schlechtester != null) kandidaten.remove(schlechtester)
            // jüngstes Bild immer behalten (für die Live-Anzeige), aber höchstens maxBilder
            kandidaten.add(Kandidat(b, wert, jetzt))
        }
    }

    /** Schärfstes Bild der letzten ms Millisekunden. */
    @Synchronized
    fun bestes(ms: Long = fensterMs): Kandidat? {
        val jetzt = SystemClock.elapsedRealtime()
        return kandidaten.filter { jetzt - it.zeit <= ms }.maxByOrNull { it.wert }
    }

    /** Schärfe relativ zum besten Wert der letzten 10 s (0..1). */
    @Synchronized
    fun relativ(wert: Float): Float {
        val max = verlauf.maxOfOrNull { it.second } ?: return 0f
        return if (max <= 0f) 0f else (wert / max).coerceIn(0f, 1f)
    }

    /** Wie lange (ms) schon Bilder bewertet werden – für einen sinnvollen Vergleichswert. */
    @Synchronized
    fun verlaufDauer(): Long {
        if (verlauf.size < 2) return 0
        return verlauf.last().first - verlauf.first().first
    }

    /** Schärfe relativ zum schärfsten Bild der ganzen Sitzung (0..1). */
    @Synchronized
    fun relativSitzung(wert: Float): Float = if (sitzungsMax <= 0f) 0f else (wert / sitzungsMax).coerceIn(0f, 1f)

    @Synchronized
    fun leeren() { kandidaten.clear(); verlauf.clear(); sitzungsMax = 0f }
}
