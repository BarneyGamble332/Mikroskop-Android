package de.bernhard.trichom

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class Klasse(val anzeige: String) { KLAR("klar"), MILCHIG("milchig"), BERNSTEIN("bernstein") }

/** Ein erkannter Trichomkopf, Koordinaten im Originalbild. */
data class Kopf(
    val x: Float, val y: Float, val r: Float, val klasse: Klasse,
    val l: Float, val lStd: Float, val a: Float, val b: Float,
    val chroma: Float, val kontrast: Float, val bRel: Float,
)

data class Ergebnis(
    val koepfe: List<Kopf>,
    val bildBreite: Int, val bildHoehe: Int,
    /** Anteil des Bildes, der scharf genug zum Auswerten war (0..1) */
    val scharfAnteil: Float,
    /** Schärfemaske, verkleinert (für die Anzeige), 1 = scharf */
    val maske: ByteArray?, val maskeBreite: Int, val maskeHoehe: Int,
) {
    val n get() = koepfe.size
    fun anzahl(k: Klasse) = koepfe.count { it.klasse == k }
    fun prozent(k: Klasse) = if (n == 0) 0f else 100f * anzahl(k) / n
}

/** Alle Stellschrauben der Erkennung. Werte entsprechen werkzeuge/proto_cv.py. */
data class Parameter(
    val maxKante: Int = 1280,
    val kopfGroesse: Float = 1f / 160f,   // kleinster Kopfradius als Anteil der kurzen Bildkante
    val maxRFaktor: Int = 4,
    val schaerfe: Float = 0.12f,
    val minRund: Float = 0.5f,
    val schwelle: Float = 0.35f,          // Empfindlichkeit der Kopferkennung (kleiner = mehr Köpfe)
    val amberB: Float = 22f, val amberA: Float = -4f, val amberBRel: Float = 8f,
    val milchL: Float = 72f, val milchKontrast: Float = 8f,
    val milchStd: Float = 11f, val milchChroma: Float = 14f,
    val schaerfeFilter: Boolean = true,
)

object Detector {

    /** rgb: 8-Bit-RGB-Bild (CV_8UC3). Wird nicht verändert. */
    fun analysiere(rgb: Mat, p: Parameter, mitMaske: Boolean = false): Ergebnis {
        val ow = rgb.cols(); val oh = rgb.rows()
        val s = min(1.0, p.maxKante.toDouble() / max(ow, oh))
        val img = Mat()
        if (s < 1.0) Imgproc.resize(rgb, img, Size(ow * s, oh * s), 0.0, 0.0, Imgproc.INTER_AREA)
        else rgb.copyTo(img)
        val w = img.cols(); val h = img.rows()

        val lab = Mat(); Imgproc.cvtColor(img, lab, Imgproc.COLOR_RGB2Lab)
        val kanaele = ArrayList<Mat>(); Core.split(lab, kanaele)
        val L = kanaele[0]
        val minR = max(3, (min(w, h) * p.kopfGroesse).roundToInt())
        val maxR = minR * p.maxRFaktor

        // ---- Schärfemaske
        val scharf = BooleanArray(w * h) { true }
        var scharfAnteil = 1f
        if (p.schaerfeFilter) {
            val fen = max(15, 4 * maxR) or 1
            val grau = Mat(); Imgproc.cvtColor(img, grau, Imgproc.COLOR_RGB2GRAY)
            val gf = Mat(); grau.convertTo(gf, CvType.CV_32F)
            val lap = Mat(); Imgproc.Laplacian(gf, lap, CvType.CV_32F, 3)
            val en = Mat(); Core.multiply(lap, lap, en)
            Imgproc.blur(en, en, Size(fen.toDouble(), fen.toDouble()))
            Imgproc.GaussianBlur(en, en, Size(0.0, 0.0), fen / 2.0)
            val ea = FloatArray(w * h); en.get(0, 0, ea)
            val ref = perzentilF(ea, 0.99f)
            val grenze = p.schaerfe * ref
            var nScharf = 0
            for (i in ea.indices) { val ok = ea[i] >= grenze; scharf[i] = ok; if (ok) nScharf++ }
            scharfAnteil = nScharf.toFloat() / ea.size
            grau.release(); gf.release(); lap.release(); en.release()
        }

        // ---- Top-Hat: kleine helle Strukturen hervorheben
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE,
            Size((4 * maxR + 1).toDouble(), (4 * maxR + 1).toDouble()))
        val th = Mat(); Imgproc.morphologyEx(L, th, Imgproc.MORPH_TOPHAT, k)
        val thA = ByteArray(w * h); th.get(0, 0, thA)
        val thr = p.schwelle * perzentilU8(thA, 0.995f)
        val bw = Mat(); Imgproc.threshold(th, bw, thr.toDouble(), 255.0, Imgproc.THRESH_BINARY)
        Imgproc.morphologyEx(bw, bw, Imgproc.MORPH_OPEN,
            Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0)))

        // ---- Distanztransformation: Mittelpunkte, trennt sich berührende Köpfe
        val dt = Mat(); Imgproc.distanceTransform(bw, dt, Imgproc.DIST_L2, 5)
        val dil = Mat(); Imgproc.dilate(dt, dil, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE,
            Size((2 * minR + 1).toDouble(), (2 * minR + 1).toDouble())))
        val dtA = FloatArray(w * h); dt.get(0, 0, dtA)
        val dilA = FloatArray(w * h); dil.get(0, 0, dilA)
        val unten = 0.6f * minR
        val kand = ArrayList<FloatArray>()
        for (i in dtA.indices) {
            val v = dtA[i]
            if (v >= unten && v <= maxR && v >= dilA[i]) kand.add(floatArrayOf(v, (i % w).toFloat(), (i / w).toFloat()))
        }
        kand.sortByDescending { it[0] }
        val behalten = ArrayList<FloatArray>()
        for (c in kand) {
            var frei = true
            for (b in behalten) {
                val dx = c[1] - b[1]; val dy = c[2] - b[2]
                val g = 0.9f * max(c[0], b[0])
                if (dx * dx + dy * dy <= g * g) { frei = false; break }
            }
            if (frei) behalten.add(c)
        }

        // ---- Zusammenhangskomponenten für die Formprüfung
        val labels = Mat()
        Imgproc.connectedComponents(bw, labels, 8, CvType.CV_32S)
        val labA = IntArray(w * h); labels.get(0, 0, labA)
        val labB = ByteArray(w * h * 3); lab.get(0, 0, labB)

        val koepfe = ArrayList<Kopf>()
        for (c in behalten) {
            val x = c[1].toInt(); val y = c[2].toInt(); val rr = c[0] * 1.15f
            if (!scharf[y * w + x]) continue
            val id = labA[y * w + x]
            if (id == 0) continue
            if (!istRund(labels, id, x, y, rr, w, h, p.minRund)) continue
            val m = messe(labB, w, h, x, y, rr) ?: continue
            val kl = stufeEin(m, p)
            val inv = (1.0 / s).toFloat()
            koepfe.add(Kopf(x * inv, y * inv, rr * inv, kl, m[0], m[1], m[2], m[3], m[4], m[5], m[6]))
        }

        // ---- verkleinerte Maske für die Anzeige
        var mb: ByteArray? = null; var mw = 0; var mh = 0
        if (mitMaske && p.schaerfeFilter) {
            val f = 4
            mw = w / f; mh = h / f
            mb = ByteArray(mw * mh)
            for (yy in 0 until mh) for (xx in 0 until mw)
                mb[yy * mw + xx] = if (scharf[(yy * f) * w + xx * f]) 1 else 0
        }

        listOf(img, lab, th, bw, dt, dil, labels, k).forEach { it.release() }
        kanaele.forEach { it.release() }
        return Ergebnis(koepfe, ow, oh, scharfAnteil, mb, mw, mh)
    }

    /** Rund = Kopf; länglich = Blütenhaar, Stiel, Härchen. Große Klumpen (mehrere Köpfe) werden nicht streng geprüft. */
    private fun istRund(labels: Mat, id: Int, x: Int, y: Int, r: Float, w: Int, h: Int, minRund: Float): Boolean {
        val R = (2.2f * r).toInt() + 2
        val x0 = max(0, x - R); val y0 = max(0, y - R)
        val x1 = min(w, x + R + 1); val y1 = min(h, y + R + 1)
        val roi = labels.submat(Rect(x0, y0, x1 - x0, y1 - y0))
        val comp = Mat()
        Core.compare(roi, Scalar(id.toDouble()), comp, Core.CMP_EQ)
        val konturen = ArrayList<MatOfPoint>()
        val hier = Mat()
        Imgproc.findContours(comp, konturen, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE)
        comp.release(); hier.release(); roi.release()
        val c = konturen.maxByOrNull { Imgproc.contourArea(it) } ?: return false
        val fl = Imgproc.contourArea(c)
        val c2 = MatOfPoint2f(*c.toArray())
        val umfang = Imgproc.arcLength(c2, true)
        if (fl < 6 || umfang == 0.0) { c2.release(); konturen.forEach { it.release() }; return false }
        val rund = 4 * PI * fl / (umfang * umfang)
        var verh = 1.0
        if (c.rows() >= 5) {
            val e = Imgproc.fitEllipse(c2)
            val a = min(e.size.width, e.size.height); val b = max(e.size.width, e.size.height)
            verh = if (b > 1e-6) a / b else 1.0
        }
        c2.release(); konturen.forEach { it.release() }
        val klumpen = fl > 2.5 * PI * r * r
        return klumpen || (rund >= minRund && verh >= 0.45)
    }

    /** Liefert [L, L_std, a, b, chroma, kontrast_zur_Umgebung, b_relativ] oder null. */
    private fun messe(lab: ByteArray, w: Int, h: Int, x: Int, y: Int, r: Float): FloatArray? {
        val R = max(r.roundToInt(), 2)
        val innen2 = (0.8f * R) * (0.8f * R)
        val ringI = (1.3f * R) * (1.3f * R); val ringA = (1.9f * R) * (1.9f * R)
        val li = ArrayList<Float>(); val ai = ArrayList<Float>(); val bi = ArrayList<Float>()
        val lr = ArrayList<Float>(); val br = ArrayList<Float>()
        for (yy in max(0, y - 2 * R) until min(h, y + 2 * R + 1)) {
            for (xx in max(0, x - 2 * R) until min(w, x + 2 * R + 1)) {
                val d2 = ((xx - x) * (xx - x) + (yy - y) * (yy - y)).toFloat()
                val o = (yy * w + xx) * 3
                val L = (lab[o].toInt() and 0xFF) * 100f / 255f
                val B = (lab[o + 2].toInt() and 0xFF) - 128f
                if (d2 <= innen2) {
                    li.add(L); ai.add((lab[o + 1].toInt() and 0xFF) - 128f); bi.add(B)
                } else if (d2 > ringI && d2 <= ringA) {
                    lr.add(L); br.add(B)
                }
            }
        }
        if (li.size < 5) return null
        // Glanzpunkte (oberste 10 % Helligkeit) für die Farbe ignorieren
        val g90 = perzentilListe(li, 0.9f)
        val idx = li.indices.filter { li[it] < g90 }.ifEmpty { li.indices.toList() }
        val lK = median(idx.map { li[it] })
        val aK = median(idx.map { ai[it] })
        val bK = median(idx.map { bi[it] })
        val mittel = li.average().toFloat()
        val std = sqrt(li.fold(0.0) { acc, v -> acc + (v - mittel) * (v - mittel) } / li.size).toFloat()
        val lBg = if (lr.isNotEmpty()) median(lr) else median(li)
        val bBg = if (br.isNotEmpty()) median(br) else 0f
        return floatArrayOf(lK, std, aK, bK, hypot(aK, bK), lK - lBg, bK - bBg)
    }

    private fun stufeEin(m: FloatArray, p: Parameter): Klasse {
        val (l, lStd, a, b) = m
        val chroma = m[4]; val kontrast = m[5]; val bRel = m[6]
        if (b >= p.amberB && a >= p.amberA && bRel >= p.amberBRel) return Klasse.BERNSTEIN
        var punkte = 0
        if (kontrast >= p.milchKontrast) punkte++
        if (l >= p.milchL) punkte++
        if (lStd <= p.milchStd) punkte++
        if (chroma <= p.milchChroma) punkte++
        return if (punkte >= 3) Klasse.MILCHIG else Klasse.KLAR
    }

    // ---------------------------------------------------------------- Hilfen
    private fun median(v: List<Float>): Float {
        if (v.isEmpty()) return 0f
        val s = v.sorted(); val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2f
    }

    private fun perzentilListe(v: List<Float>, q: Float): Float {
        val s = v.sorted()
        return s[((s.size - 1) * q).roundToInt().coerceIn(0, s.size - 1)]
    }

    /** Perzentil über eine Stichprobe (für große Bilder schnell genug). */
    private fun perzentilF(a: FloatArray, q: Float): Float {
        val schritt = max(1, a.size / 200_000)
        val stich = FloatArray((a.size + schritt - 1) / schritt) { a[min(it * schritt, a.size - 1)] }
        stich.sort()
        return stich[((stich.size - 1) * q).roundToInt()]
    }

    private fun perzentilU8(a: ByteArray, q: Float): Float {
        val hist = IntArray(256)
        for (v in a) hist[v.toInt() and 0xFF]++
        val ziel = (a.size * q).toLong()
        var sum = 0L
        for (i in 0 until 256) { sum += hist[i]; if (sum >= ziel) return i.toFloat() }
        return 255f
    }
}
