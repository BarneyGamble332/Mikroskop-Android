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
    /** vom Nutzer als "kein Kopf" markiert – zählt nicht mit */
    val ignoriert: Boolean = false,
) {
    fun merkmale() = floatArrayOf(l, lStd, a, b, chroma, kontrast, bRel)
}

data class Ergebnis(
    val koepfe: List<Kopf>,
    val bildBreite: Int, val bildHoehe: Int,
    /** Anteil des Bildes, der scharf genug zum Auswerten war (0..1) */
    val scharfAnteil: Float,
    /** Schärfemaske, verkleinert (für die Anzeige), 1 = scharf */
    val maske: ByteArray?, val maskeBreite: Int, val maskeHoehe: Int,
) {
    val gezaehlt get() = koepfe.filter { !it.ignoriert }
    val n get() = koepfe.count { !it.ignoriert }
    fun anzahl(k: Klasse) = koepfe.count { !it.ignoriert && it.klasse == k }
    fun prozent(k: Klasse) = if (n == 0) 0f else 100f * anzahl(k) / n
}

/** Alle Stellschrauben der Erkennung. Werte entsprechen werkzeuge/proto_cv.py. */
data class Parameter(
    val maxKante: Int = 1280,
    val kopfGroesse: Float = 1f / 160f,   // kleinster Kopfradius als Anteil der kurzen Bildkante
    val maxRFaktor: Int = 4,
    val schaerfe: Float = 0.12f,
    val minRund: Float = 0.5f,
    /** Mindest-Rundheit (Verhältnis der Hesse-Eigenwerte) – filtert Blütenhaare, Stiele, Härchen */
    val minRundHesse: Float = 0.35f,
    val schwelle: Float = 0.3f,           // Empfindlichkeit: Mindeststärke relativ zu den stärksten Köpfen (kleiner = mehr)
    // an Anesok-Bildern abgestimmt: Bernstein hat dort b* 14–30 bei leichtem Grünstich (a* ab ca. −4);
    // Blattgrün liegt bei a* < −8. Auf gelbgrünem Blatt ist Bernstein kaum gelber als die Umgebung.
    val amberB: Float = 14f, val amberA: Float = -4f, val amberBRel: Float = -1f,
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

        // ---- Kopferkennung: runde, helle Flecken über mehrere Größenstufen (Laplacian of Gaussian)
        // Kanal = hellster Farbkanal, damit auch bernsteinfarbene Köpfe als hell gelten.
        val kan = ArrayList<Mat>(); Core.split(img, kan)
        val v8 = Mat(); Core.max(kan[0], kan[1], v8); Core.max(v8, kan[2], v8)
        kan.forEach { it.release() }
        val v = Mat(); v8.convertTo(v, CvType.CV_32F, 1.0 / 255.0); v8.release()
        val f640 = 640.0 / w                         // Größen sind auf 640 px Bildbreite bezogen
        val stufen = 12
        val radien = FloatArray(stufen) { i -> (3.0 * Math.pow(40.0 / 3.0, i / (stufen - 1.0)) / f640).toFloat() }
        val staerke = FloatArray(w * h) { -1f }
        val stufeIdx = IntArray(w * h)
        // Hesse-Matrix an der jeweils besten Größe: unterscheidet runde Köpfe von länglichen Haaren/Stielen
        val hxx = FloatArray(w * h); val hyy = FloatArray(w * h); val hxy = FloatArray(w * h)
        val g = Mat(); val lapl = Mat(); val tmp = FloatArray(w * h)
        val mxx = Mat(); val myy = Mat(); val mxy = Mat()
        val axx = FloatArray(w * h); val ayy = FloatArray(w * h); val axy = FloatArray(w * h)
        for ((i, r) in radien.withIndex()) {
            val sig = r / sqrt(2.0)
            Imgproc.GaussianBlur(v, g, Size(0.0, 0.0), sig)
            Imgproc.Sobel(g, mxx, CvType.CV_32F, 2, 0, 3); mxx.get(0, 0, axx)
            Imgproc.Sobel(g, myy, CvType.CV_32F, 0, 2, 3); myy.get(0, 0, ayy)
            Imgproc.Sobel(g, mxy, CvType.CV_32F, 1, 1, 3); mxy.get(0, 0, axy)
            val fak = (-(sig * sig)).toFloat()
            for (j in tmp.indices) {
                val x = fak * (axx[j] + ayy[j])
                if (x > staerke[j]) { staerke[j] = x; stufeIdx[j] = i; hxx[j] = axx[j]; hyy[j] = ayy[j]; hxy[j] = axy[j] }
            }
        }
        g.release(); lapl.release(); v.release(); mxx.release(); myy.release(); mxy.release()
        fun rundheit(j: Int): Float {
            val xx = hxx[j]; val yy = hyy[j]; val xy = hxy[j]
            val d = sqrt(((xx - yy) / 2) * ((xx - yy) / 2) + xy * xy)
            val l1 = (xx + yy) / 2 + d; val l2 = (xx + yy) / 2 - d
            return if (l2 < 0f) (l1 / l2).coerceIn(0f, 1f) else 0f   // 1 = rund, 0 = Linie
        }
        val stMat = Mat(h, w, CvType.CV_32F); stMat.put(0, 0, staerke)
        val dil = Mat()
        Imgproc.dilate(stMat, dil, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0)))
        val dilA = FloatArray(w * h); dil.get(0, 0, dilA)
        stMat.release(); dil.release()
        val kand = ArrayList<FloatArray>()   // [stärke, x, y, radius]
        for (j in staerke.indices) {
            val st = staerke[j]
            if (st > 0.15f && st >= dilA[j] && rundheit(j) >= p.minRundHesse)
                kand.add(floatArrayOf(st, (j % w).toFloat(), (j / w).toFloat(), radien[stufeIdx[j]]))
        }
        kand.sortByDescending { it[0] }
        val alle = ArrayList<FloatArray>()
        for (c in kand) {
            var frei = true
            for (b in alle) {
                val dx = c[1] - b[1]; val dy = c[2] - b[2]
                val gr = 0.8f * max(c[3], b[3])
                if (dx * dx + dy * dy <= gr * gr) { frei = false; break }
            }
            if (frei) alle.add(c)
        }
        // typische Kopfgröße aus den stärksten Treffern (winzige Flecken ausgenommen)
        val gross = alle.filter { it[3] * f640 >= 4.5 }
        val behalten = ArrayList<FloatArray>()
        if (gross.size >= 5) {
            val top = gross.take(max(8, gross.size / 5))
            val dom = top.map { it[3] }.sorted()[top.size / 2]
            val ref = top.map { it[0] }.sorted()[top.size / 2]
            for (c in alle) if (c[3] >= 0.5f * dom && c[3] <= 1.6f * dom && c[0] >= p.schwelle * ref) behalten.add(c)
        }

        val labB = ByteArray(w * h * 3); lab.get(0, 0, labB)
        val papier = papierMaske(labB, w, h)
        val koepfe = ArrayList<Kopf>()
        val inv = (1.0 / s).toFloat()
        for (c in behalten) {
            val x = c[1].toInt(); val y = c[2].toInt(); val r = c[3]
            if (!scharf[y * w + x]) continue
            val m = messe(labB, w, h, x, y, r * 0.9f) ?: continue
            val kl = stufeEin(m, p, orangeAnteil(labB, w, h, x, y, r * 0.9f))
            // vor hellem, farblosem Hintergrund (Millimeterpapier) wirkt jeder klare Kopf milchig → nicht mitzählen
            val unsicher = ringAnteil(papier, w, h, x, y, r * 0.9f, 1.5f, 4f) >= 0.15f
            koepfe.add(Kopf(x * inv, y * inv, r * 1.1f * inv, kl, m[0], m[1], m[2], m[3], m[4], m[5], m[6], ignoriert = unsicher))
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

        listOf(img, lab).forEach { it.release() }
        kanaele.forEach { it.release() }
        return Ergebnis(koepfe, ow, oh, scharfAnteil, mb, mw, mh)
    }

    /** Kopf an einer vom Nutzer angetippten Stelle messen und einstufen (rgb in Originalgröße). */
    fun kopfAn(rgb: Mat, x: Float, y: Float, r: Float, p: Parameter): Kopf? {
        val w = rgb.cols(); val h = rgb.rows()
        val xi = x.roundToInt(); val yi = y.roundToInt()
        if (xi !in 0 until w || yi !in 0 until h) return null
        val lab = Mat(); Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
        val labB = ByteArray(w * h * 3); lab.get(0, 0, labB); lab.release()
        val m = messe(labB, w, h, xi, yi, r * 0.8f) ?: return null
        return Kopf(x, y, r, stufeEin(m, p, orangeAnteil(labB, w, h, xi, yi, r * 0.8f)), m[0], m[1], m[2], m[3], m[4], m[5], m[6])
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

    /**
     * orange: Anteil orangefarbener Pixel (Blütenhaare) um den Kopf. Liegt der Kopf vor Blütenhaaren, zählt er nur
     * als Bernstein, wenn er deutlich gelber und heller ist als seine Umgebung – sonst färbt nur der Hintergrund durch.
     */
    private fun stufeEin(m: FloatArray, p: Parameter, orange: Float = 0f): Klasse {
        val (l, lStd, a, b) = m
        val chroma = m[4]; val kontrast = m[5]; val bRel = m[6]
        val bernsteinMoeglich = orange < 0.15f || (bRel >= 8f && kontrast >= 5f)
        val regelBernstein = b >= p.amberB && a >= p.amberA && bRel >= p.amberBRel && bernsteinMoeglich
        Lernen.modell?.let { mod ->
            if (regelBernstein && !mod.kennt(Klasse.BERNSTEIN)) return Klasse.BERNSTEIN
            mod.klasse(m)?.let { k -> if (k != Klasse.BERNSTEIN || bernsteinMoeglich) return k }
        }
        if (regelBernstein) return Klasse.BERNSTEIN
        var punkte = 0
        if (kontrast >= p.milchKontrast) punkte++
        if (l >= p.milchL) punkte++
        if (lStd <= p.milchStd) punkte++
        if (chroma <= p.milchChroma) punkte++
        return if (punkte >= 3) Klasse.MILCHIG else Klasse.KLAR
    }

    /** große, gleichmäßig helle und farblose Flächen (Millimeterpapier), 1 = Papier */
    private fun papierMaske(lab: ByteArray, w: Int, h: Int): ByteArray {
        val roh = ByteArray(w * h)
        for (i in 0 until w * h) {
            val L = (lab[i * 3].toInt() and 0xFF) * 100f / 255f
            val a = (lab[i * 3 + 1].toInt() and 0xFF) - 128f; val b = (lab[i * 3 + 2].toInt() and 0xFF) - 128f
            if (L >= 75f && a * a + b * b <= 225f) roh[i] = 1
        }
        val m = Mat(h, w, CvType.CV_8U); m.put(0, 0, roh)
        val k = (max(5, (21.0 * w / 640).roundToInt())) or 1
        Imgproc.morphologyEx(m, m, Imgproc.MORPH_OPEN, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(k.toDouble(), k.toDouble())))
        m.get(0, 0, roh); m.release()
        return roh
    }

    /** Anteil der Maskenpixel im Ring ri·r … ra·r um (x, y) */
    private fun ringAnteil(maske: ByteArray, w: Int, h: Int, x: Int, y: Int, r: Float, ri: Float, ra: Float): Float {
        val R = (ra * r).toInt() + 1
        var n = 0; var treffer = 0
        val i2 = ri * r * ri * r; val a2 = ra * r * ra * r
        for (yy in max(0, y - R) until min(h, y + R + 1)) for (xx in max(0, x - R) until min(w, x + R + 1)) {
            val d2 = ((xx - x) * (xx - x) + (yy - y) * (yy - y)).toFloat()
            if (d2 > i2 && d2 <= a2) { n++; if (maske[yy * w + xx].toInt() != 0) treffer++ }
        }
        return if (n == 0) 0f else treffer.toFloat() / n
    }

    /** Anteil orangefarbener Pixel (Blütenhaare) im Ring 1,3·r … 2,5·r */
    private fun orangeAnteil(lab: ByteArray, w: Int, h: Int, x: Int, y: Int, r: Float): Float {
        val R = (2.5f * r).toInt() + 1
        var n = 0; var treffer = 0
        val i2 = 1.69f * r * r; val a2 = 6.25f * r * r
        for (yy in max(0, y - R) until min(h, y + R + 1)) for (xx in max(0, x - R) until min(w, x + R + 1)) {
            val d2 = ((xx - x) * (xx - x) + (yy - y) * (yy - y)).toFloat()
            if (d2 > i2 && d2 <= a2) {
                n++
                val o = (yy * w + xx) * 3
                val a = (lab[o + 1].toInt() and 0xFF) - 128; val b = (lab[o + 2].toInt() and 0xFF) - 128
                if (b >= 18 && a >= -4) treffer++
            }
        }
        return if (n == 0) 0f else treffer.toFloat() / n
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
