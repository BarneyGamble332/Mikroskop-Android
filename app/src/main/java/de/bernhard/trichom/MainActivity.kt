package de.bernhard.trichom

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Build
import android.widget.ImageView
import android.content.ClipData
import android.content.ClipboardManager
import android.hardware.camera2.CameraManager
import com.herohan.uvcapp.CameraException
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.serenegiant.usb.Size
import com.serenegiant.usb.UVCCamera
import com.serenegiant.usb.UVCParam
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private var kamera: ICameraHelper? = null
    private lateinit var vorschau: SurfaceView
    private lateinit var rahmen: SeitenRahmen
    private lateinit var overlay: KopfOverlay
    private lateinit var status: TextView
    private lateinit var hinweis: TextView
    private lateinit var liveSchalter: SwitchCompat

    // letztes Kamerabild (NV21)
    private val sperre = Any()
    private var bild: ByteArray? = null
    @Volatile private var bildB = 0
    @Volatile private var bildH = 0
    @Volatile private var bildZeit = 0L
    @Volatile private var verbunden = false
    private var groesseGewaehlt = false
    private var uvcVersuch = 0
    private var flaecheBereit = false
    private var externe: ExterneKamera? = null
    private var externeAktiv = false
    private var superKamera: SuperKamera? = null
    @Volatile private var superAktiv = false
    @Volatile private var letztesBmp: Bitmap? = null
    private lateinit var bildanzeige: ImageView
    private val puffer = SchaerfePuffer()
    @Volatile private var letzteBalkenZeit = 0L
    private lateinit var balken: android.widget.ProgressBar
    private lateinit var serieKnopf: Button
    // Auto-Serie
    private val serieZiel get() = Einstellungen.serieZiel(this)
    @Volatile private var autoSchwelle = 0.7f
    @Volatile private var serieAktiv = false
    private val serie = ArrayList<Pair<Bitmap, Ergebnis>>()
    @Volatile private var letzteAuto = 0L
    @Volatile private var autoLaeuft = false
    // Papier-Messung
    private lateinit var papierKnopf: Button
    @Volatile private var papierAktiv = false
    private var papierPflanze = ""
    private var papierZiel = 3
    private val papierListe = ArrayList<Pair<Bitmap, Ergebnis>>()
    private var kameraHandler: Handler? = null
    private var kameraThread: HandlerThread? = null

    private lateinit var analyseThread: HandlerThread
    private lateinit var analyse: Handler
    @Volatile private var laeuft = false

    private val bildWahl = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) oeffneBild(uri)
    }
    private val kameraRecht = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok && !versucheExterne()) verbindeErstesGeraet()
        else status.text = "Ohne Kamera-Berechtigung kann Android die USB-Kamera nicht freigeben."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OpenCVLoader.initLocal()
        Lernen.lade(this)
        setContentView(R.layout.activity_main)
        // untere Leiste: Kalender · Mikroskop · Auswertung
        (findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.widget.LinearLayout)
            .addView(Navigation.leiste(this, Bereich.MIKROSKOP))

        vorschau = findViewById(R.id.vorschau)
        rahmen = findViewById(R.id.rahmen)
        overlay = findViewById(R.id.overlay)
        status = findViewById(R.id.status)
        hinweis = findViewById(R.id.hinweis)
        liveSchalter = findViewById(R.id.live)
        bildanzeige = findViewById(R.id.bildanzeige)
        balken = findViewById(R.id.schaerfeBalken)
        serieKnopf = findViewById(R.id.serie)
        serieKnopf.setOnClickListener { schalteSerie() }
        papierKnopf = findViewById(R.id.papier)
        papierKnopf.setOnClickListener { schaltePapier() }
        ContextCompat.registerReceiver(this, usbErlaubnis, IntentFilter(AKTION_USB_ERLAUBNIS), ContextCompat.RECEIVER_NOT_EXPORTED)

        vorschau.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {
                flaecheBereit = true
                if (!externeAktiv) kamera?.addSurface(h.surface, false)
                versucheExterne()
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) {
                flaecheBereit = false
                if (!externeAktiv) kamera?.removeSurface(h.surface)
            }
        })

        findViewById<Button>(R.id.messen).setOnClickListener { messen() }
        findViewById<Button>(R.id.laden).setOnClickListener { bildWahl.launch("image/*") }
        findViewById<Button>(R.id.foto).setOnClickListener { foto() }
        fotoUri = savedInstanceState?.getString("fotoUri")?.let { Uri.parse(it) }
        fotoPflanze = savedInstanceState?.getString("fotoPflanze") ?: ""
        findViewById<TextView>(R.id.einstellungen).setOnClickListener { startActivity(Intent(this, EinstellungenActivity::class.java)) }
        status.setOnClickListener { zeigeDiagnose() }
        hinweis.setOnClickListener { zeigeDiagnose() }
        liveSchalter.setOnCheckedChangeListener { _, an -> if (!an) { overlay.zeige(null); zeigeWerte(null) } }

        analyseThread = HandlerThread("analyse").apply { start() }
        analyse = Handler(analyseThread.looper)
    }

    override fun onResume() {
        super.onResume()
        zeigePflanzen()
    }

    override fun onStart() {
        super.onStart()
        kameraThread = HandlerThread("kamera").apply { start() }
        kameraHandler = Handler(kameraThread!!.looper)
        (getSystemService(CAMERA_SERVICE) as CameraManager).registerAvailabilityCallback(verfuegbar, kameraHandler)
        if (kamera == null) {
            kamera = CameraHelper().apply { setStateCallback(zustand) }
        }
        if (versucheSuper()) {
            // Supercamera-Protokoll braucht keine Kamera-Berechtigung
        } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            if (!versucheExterne()) verbindeErstesGeraet()
        } else {
            kameraRecht.launch(Manifest.permission.CAMERA)
        }
        laeuft = true
        analyse.post(liveSchleife)
    }

    override fun onStop() {
        super.onStop()
        laeuft = false
        analyse.removeCallbacksAndMessages(null)
        (getSystemService(CAMERA_SERVICE) as CameraManager).unregisterAvailabilityCallback(verfuegbar)
        externe?.schliesse(); externe = null; externeAktiv = false
        superKamera?.stoppe(); superKamera = null; superAktiv = false
        kameraThread?.quitSafely(); kameraThread = null; kameraHandler = null
        kamera?.release()
        kamera = null
        verbunden = false
        groesseGewaehlt = false
        uvcVersuch = 0
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(usbErlaubnis) }
        analyseThread.quitSafely()
    }

    // ------------------------------------------------------------ Weg C: Supercamera-Protokoll (Anesok u. a.)
    private val AKTION_USB_ERLAUBNIS = "de.bernhard.trichom.USB_ERLAUBNIS"

    private val usbErlaubnis = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val ok = i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            Diagnose.log("USB-Erlaubnis: ${if (ok) "erteilt" else "abgelehnt"}")
            if (ok) versucheSuper() else status.text = "USB-Zugriff wurde nicht erlaubt. Mikroskop neu einstecken."
        }
    }

    /** Startet den Supercamera-Treiber, falls so ein Gerät steckt. true = wird verwendet. */
    private fun versucheSuper(): Boolean {
        if (superAktiv) return true
        val um = getSystemService(USB_SERVICE) as UsbManager
        val d = um.deviceList.values.firstOrNull { SuperKamera.istSuperKamera(it) } ?: return false
        if (!um.hasPermission(d)) {
            val pi = PendingIntent.getBroadcast(this, 0,
                Intent(AKTION_USB_ERLAUBNIS).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
            Diagnose.log("Frage USB-Erlaubnis für Supercamera an")
            um.requestPermission(d, pi)
            status.text = "Bitte USB-Zugriff erlauben …"
            return true
        }
        superAktiv = true
        kamera?.closeCamera()
        Diagnose.log("Starte Supercamera-Treiber für %04x:%04x".format(d.vendorId, d.productId))
        status.text = "Verbinde mit Mikroskop …"
        val sk = SuperKamera(um, d,
            beiBild = { bmp ->
                letztesBmp = bmp
                bildB = bmp.width; bildH = bmp.height
                bildZeit = SystemClock.elapsedRealtime()
                val rgba = Mat(); Utils.bitmapToMat(bmp, rgba)
                val grau = Mat(); Imgproc.cvtColor(rgba, grau, Imgproc.COLOR_RGBA2GRAY); rgba.release()
                bewerteBild(grau) { bmp }
                runOnUiThread {
                    if (superAktiv) {
                        rahmen.setzeVerhaeltnis(bmp.width, bmp.height)
                        bildanzeige.setImageBitmap(bmp)
                    }
                }
            },
            beiKnopf = { runOnUiThread { Diagnose.log("Knopf am Mikroskop"); messen() } },
            beiZustand = { text, ok ->
                runOnUiThread {
                    verbunden = ok
                    if (ok) {
                        hinweis.visibility = View.GONE
                        bildanzeige.visibility = View.VISIBLE
                        vorschau.visibility = View.INVISIBLE
                        status.text = "Mikroskop verbunden · $text"
                    } else {
                        superAktiv = false; superKamera = null
                        bildanzeige.visibility = View.GONE
                        vorschau.visibility = View.VISIBLE
                        verbindungWeg()
                        status.text = "Mikroskop: $text (Tippen für Diagnose)"
                    }
                }
            })
        superKamera = sk
        sk.starte()
        return true
    }

    // ------------------------------------------------------------ Weg B: Android-Kameraschnittstelle
    private val verfuegbar = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(id: String) {
            if (ExterneKamera.externeIds(this@MainActivity).contains(id)) {
                Diagnose.log("Android meldet externe Kamera $id")
                runOnUiThread { versucheExterne() }
            }
        }
    }

    /** Startet die externe Kamera über Camera2, falls Android eine meldet. true = wird verwendet. */
    private fun versucheExterne(): Boolean {
        if (externeAktiv) return true
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return false
        val id = ExterneKamera.externeIds(this).firstOrNull() ?: return false
        val h = kameraHandler ?: return false
        if (!flaecheBereit) return true   // wird in surfaceCreated erneut versucht
        externeAktiv = true
        // UVC-Bibliothek freigeben, damit sie dem System die Kamera nicht streitig macht
        kamera?.closeCamera()
        val ek = ExterneKamera(this, h,
            beiBild = { b, w, hh -> uebernimmBild(b, w, hh) },
            beiZustand = { text, ok ->
                Diagnose.log("Camera2: $text")
                runOnUiThread {
                    verbunden = ok
                    if (ok) { hinweis.visibility = View.GONE; status.text = "Mikroskop verbunden · $text" }
                    else { externeAktiv = false; verbindungWeg(); status.text = "Externe Kamera: $text (Tippen für Diagnose)" }
                }
            })
        externe = ek
        ek.waehleGroesse(id)?.let { g ->
            vorschau.holder.setFixedSize(g.width, g.height)
            rahmen.setzeVerhaeltnis(g.width, g.height)
        }
        Diagnose.log("Öffne externe Kamera $id über Camera2")
        ek.oeffne(id, vorschau.holder.surface)
        return true
    }

    private fun uebernimmBild(b: ByteArray, w: Int, h: Int) {
        synchronized(sperre) {
            var puffer = bild
            if (puffer == null || puffer.size != b.size) { puffer = ByteArray(b.size); bild = puffer }
            System.arraycopy(b, 0, puffer, 0, b.size)
            bildB = w; bildH = h
        }
        bildZeit = SystemClock.elapsedRealtime()
        bewerteNv21(b, w, h)
    }

    private fun zeigeDiagnose() {
        val text = Diagnose.bericht(this)
        val tv = TextView(this).apply {
            this.text = text; setTextIsSelectable(true); textSize = 12f; setPadding(40, 20, 40, 20)
        }
        AlertDialog.Builder(this).setTitle("Diagnose")
            .setView(android.widget.ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Kopieren") { _, _ ->
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("TrichomScope-Diagnose", text))
                Toast.makeText(this, "Kopiert – einfach in den Chat einfügen", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Neu verbinden") { _, _ ->
                uvcVersuch = 0
                if (superKamera != null) {
                    superKamera?.stoppe(); superKamera = null; superAktiv = false
                    status.text = "Verbinde neu …"
                    status.postDelayed({ versucheSuper() }, 1500)   // alter Lesevorgang endet nach max. 1 s
                } else if (!versucheExterne()) { kamera?.closeCamera(); verbindeErstesGeraet() }
            }
            .setNegativeButton("Schließen", null).show()
    }

    // ------------------------------------------------------------ Weg A: UVC-Bibliothek
    private fun verbindeErstesGeraet() {
        if (externeAktiv || superAktiv) return
        if (versucheSuper()) return
        val k = kamera ?: return
        val liste = k.deviceList?.filterNot { SuperKamera.istSuperKamera(it) }
        if (!liste.isNullOrEmpty() && !verbunden) k.selectDevice(liste[0])
    }

    // ------------------------------------------------------------ Kamera-Ereignisse
    private val zustand = object : ICameraHelper.StateCallback {
        override fun onAttach(device: UsbDevice) {
            Diagnose.log("USB angeschlossen: %04x:%04x %s".format(device.vendorId, device.productId, device.productName ?: ""))
            if (SuperKamera.istSuperKamera(device)) { runOnUiThread { versucheSuper() }; return }
            if (externeAktiv || superAktiv) return
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                kamera?.selectDevice(device)
        }

        override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {
            if (externeAktiv || superAktiv || SuperKamera.istSuperKamera(device)) return
            oeffneUvc()
        }

        override fun onCameraOpen(device: UsbDevice) {
            val k = kamera ?: return
            Diagnose.log("UVC geöffnet")
            k.startPreview()
            // größte Auflösung bis Full HD wählen (einmal pro Verbindung)
            if (!groesseGewaehlt) {
                groesseGewaehlt = true
                val beste = runCatching { k.supportedSizeList }.getOrNull()
                    ?.filter { it.width <= 1920 && it.height <= 1080 }
                    ?.maxByOrNull { it.width * it.height }
                val jetzt = k.previewSize
                if (beste != null && jetzt != null && beste.width * beste.height > jetzt.width * jetzt.height) {
                    runCatching { k.setPreviewSize(beste) }
                }
            }
            k.previewSize?.let { s -> bildB = s.width; bildH = s.height; rahmen.setzeVerhaeltnis(s.width, s.height) }
            k.addSurface(vorschau.holder.surface, false)
            k.setFrameCallback({ frame ->
                val n = frame.remaining()
                synchronized(sperre) {
                    var puffer = bild
                    if (puffer == null || puffer.size != n) { puffer = ByteArray(n); bild = puffer }
                    frame.get(puffer, 0, n)
                }
                if (bildB * bildH * 3 / 2 != n) {
                    kamera?.previewSize?.let { s ->
                        bildB = s.width; bildH = s.height
                        runOnUiThread { rahmen.setzeVerhaeltnis(s.width, s.height) }
                    }
                }
                bildZeit = SystemClock.elapsedRealtime()
                val kopie = synchronized(sperre) { bild }
                if (kopie != null && bildB * bildH * 3 / 2 == kopie.size) bewerteNv21(kopie, bildB, bildH)
            }, UVCCamera.PIXEL_FORMAT_NV21)
            verbunden = true
            runOnUiThread {
                hinweis.visibility = View.GONE
                status.text = "Mikroskop verbunden · ${bildB}×${bildH}"
            }
        }

        override fun onCameraClose(device: UsbDevice) {
            kamera?.removeSurface(vorschau.holder.surface)
            verbunden = false
            runOnUiThread { verbindungWeg() }
        }

        override fun onDeviceClose(device: UsbDevice) {}

        override fun onDetach(device: UsbDevice) {
            verbunden = false
            groesseGewaehlt = false
            runOnUiThread { verbindungWeg() }
        }

        override fun onError(device: UsbDevice, e: CameraException) {
            if (superAktiv || SuperKamera.istSuperKamera(device)) return
            val grund = listOfNotNull(e.message, e.cause?.message).joinToString(" / ")
            Diagnose.log("UVC-Fehler (Versuch ${uvcVersuch + 1}, Code ${e.code}): $grund")
            uvcVersuch++
            runOnUiThread {
                when {
                    versucheExterne() -> {}
                    uvcVersuch < 3 -> {
                        status.text = "Öffnen fehlgeschlagen, neuer Versuch ($uvcVersuch/2) …"
                        analyse.postDelayed({ oeffneUvc() }, 800)
                    }
                    else -> status.text = "Mikroskop lässt sich per USB nicht öffnen. Tippen für Diagnose."
                }
            }
        }

        override fun onCancel(device: UsbDevice) {
            runOnUiThread { status.text = "USB-Zugriff wurde nicht erlaubt. Mikroskop neu einstecken." }
        }
    }

    /** Öffnet per UVC; je Versuch andere Einstellungen. */
    private fun oeffneUvc() {
        val k = kamera ?: return
        val p = UVCParam()
        when (uvcVersuch) {
            0 -> p.setQuirks(UVCCamera.UVC_QUIRK_FIX_BANDWIDTH)
            1 -> {}  // ohne Sonderbehandlung
            else -> {
                // kleinste angebotene Auflösung probieren
                runCatching { k.supportedSizeList }.getOrNull()?.minByOrNull { it.width * it.height }?.let { p.previewSize = it }
                p.setQuirks(UVCCamera.UVC_QUIRK_FIX_BANDWIDTH)
            }
        }
        Diagnose.log("UVC öffnen, Versuch ${uvcVersuch + 1}" + (p.previewSize?.let { " mit ${it.width}×${it.height}" } ?: ""))
        k.openCamera(p)
    }

    private fun verbindungWeg() {
        if (serieAktiv) { serieAktiv = false; zeigeSerieKnopf() }
        puffer.leeren()
        balken.progress = 0
        hinweis.visibility = View.VISIBLE
        status.text = "Kein Mikroskop verbunden"
        overlay.zeige(null)
        zeigeWerte(null)
    }

    // ------------------------------------------------------------ Live-Erkennung
    private val liveSchleife = object : Runnable {
        override fun run() {
            if (!laeuft) return
            val start = SystemClock.elapsedRealtime()
            // Während der Papier-Messung keine Live-Erkennung – erst beim Auswerten des Fotos
            if (verbunden && liveSchalter.isChecked && !papierAktiv && start - bildZeit < 2000) {
                val rgb = aktuellesBild()
                if (rgb != null) {
                    val p = Einstellungen.lade(this@MainActivity).copy(maxKante = 800)
                    val e = runCatching { Detector.analysiere(rgb, p, mitMaske = true) }.getOrNull()
                    rgb.release()
                    if (e != null) runOnUiThread {
                        if (liveSchalter.isChecked) { overlay.zeige(e); zeigeWerte(e) }
                        val w = Massstab.wirksam(this@MainActivity, e)
                        val d = Massstab.dichte(e, w.mmBreite)
                        val z = w.zoomFaktor
                        status.text = papierHinweis() + "Mikroskop verbunden · scharf: %.0f %%".format(e.scharfAnteil * 100) +
                            (if (d != null) " · ${if (w.geschaetzt) "≈" else ""}%.0f Köpfe/mm²".format(d) else "") +
                            (if (z != null && kotlin.math.abs(z - 1f) > Massstab.TOLERANZ) " · ⚠ Zoom %.1f×".format(z) else "")
                    }
                }
            }
            val dauer = SystemClock.elapsedRealtime() - start
            analyse.postDelayed(this, maxOf(150L, 600L - dauer))
        }
    }

    /** Kopie des letzten Kamerabilds als RGB-Mat (oder null). */
    private fun alsMat(b: Bitmap): Mat {
        val rgba = Mat(); Utils.bitmapToMat(b, rgba)
        val rgb = Mat(); Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        rgba.release()
        return rgb
    }

    private fun aktuellesBild(): Mat? {
        // schärfstes Bild der letzten Sekunde statt des zufällig letzten
        puffer.bestes(1000)?.let { return alsMat(it.bmp) }
        if (superAktiv) {
            val b = letztesBmp ?: return null
            val rgba = Mat(); Utils.bitmapToMat(b, rgba)
            val rgb = Mat(); Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            rgba.release()
            return rgb
        }
        val w = bildB; val h = bildH
        if (w == 0 || h == 0) return null
        val yuv: Mat
        synchronized(sperre) {
            val b = bild ?: return null
            if (b.size != w * h * 3 / 2) return null
            yuv = Mat(h * 3 / 2, w, CvType.CV_8UC1)
            yuv.put(0, 0, b)
        }
        val rgb = Mat()
        Imgproc.cvtColor(yuv, rgb, Imgproc.COLOR_YUV2RGB_NV21)
        yuv.release()
        return rgb
    }

    private fun zeigeWerte(e: Ergebnis?) {
        fun t(id: Int, name: String, k: Klasse?) {
            val wert = when {
                e == null -> "–"
                k == null -> e.n.toString()
                else -> "%.0f %%".format(e.prozent(k))
            }
            findViewById<TextView>(id).text = "$name\n$wert"
        }
        t(R.id.w_klar, "klar", Klasse.KLAR)
        t(R.id.w_milchig, "milchig", Klasse.MILCHIG)
        t(R.id.w_bernstein, "bernstein", Klasse.BERNSTEIN)
        t(R.id.w_n, "Köpfe", null)
    }

    // ------------------------------------------------------------ Schärfe je Kamerabild
    private fun bewerteNv21(b: ByteArray, w: Int, h: Int) {
        val yuv = Mat(h * 3 / 2, w, CvType.CV_8UC1); yuv.put(0, 0, b)
        val grau = yuv.submat(0, h, 0, w).clone()
        bewerteBild(grau) {
            val rgba = Mat(); Imgproc.cvtColor(yuv, rgba, Imgproc.COLOR_YUV2RGBA_NV21)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(rgba, bmp); rgba.release()
            bmp
        }
        yuv.release()
    }

    /** grau wird freigegeben. erzeuge liefert das Bild nur, wenn es in den Schärfe-Puffer kommt. */
    private fun bewerteBild(grau: Mat, erzeuge: () -> Bitmap?) {
        val wert = runCatching { SchaerfePuffer.bewerte(grau) }.getOrDefault(0f)
        grau.release()
        puffer.neu(wert, erzeuge)
        val rel = puffer.relativ(wert)
        val relS = puffer.relativSitzung(wert)
        val jetzt = SystemClock.elapsedRealtime()
        if (jetzt - letzteBalkenZeit > 100) {
            letzteBalkenZeit = jetzt
            val schwelle = autoSchwelle
            runOnUiThread {
                // Balken = Schärfe im Vergleich zum schärfsten Bild seit dem Verbinden
                balken.progress = (relS * 100).toInt()
                balken.progressTintList = android.content.res.ColorStateList.valueOf(
                    when { relS >= schwelle -> 0xFF8BC34A.toInt(); relS >= schwelle * 0.7f -> 0xFFFFC107.toInt(); else -> 0xFFE53935.toInt() })
            }
        }
        if (serieAktiv) pruefeAuto(rel, relS, jetzt)
    }

    // ------------------------------------------------------------ Auto-Serie
    private fun schalteSerie() {
        if (serieAktiv) {
            serieAktiv = false
            if (synchronized(serie) { serie.isNotEmpty() }) beendeSerie() else zeigeSerieKnopf()
            return
        }
        if (!verbunden) {
            Toast.makeText(this, "Kein Mikroskop verbunden", Toast.LENGTH_SHORT).show(); return
        }
        synchronized(serie) { serie.clear() }
        letzteAuto = 0L
        autoSchwelle = Einstellungen.autoSchaerfe(this)
        serieAktiv = true
        zeigeSerieKnopf()
        Toast.makeText(this, "Mikroskop ruhig an die Blüte halten – scharfe Bilder werden automatisch aufgenommen",
            Toast.LENGTH_LONG).show()
    }

    private fun zeigeSerieKnopf() {
        val n = synchronized(serie) { serie.size }
        serieKnopf.text = if (serieAktiv) "■ Serie $n/$serieZiel" else "🎯 Auto-Serie"
    }

    private fun pruefeAuto(rel: Float, relS: Float, jetzt: Long) {
        // lokal scharf (vs. letzte 10 s) UND absolut scharf (vs. bestes Bild der Sitzung)
        if (autoLaeuft || jetzt - letzteAuto < 1200 || puffer.verlaufDauer() < 1500 || rel < 0.85f || relS < autoSchwelle) return
        autoLaeuft = true; letzteAuto = jetzt
        // kurz warten und dann das schärfste Bild rund um diesen Moment nehmen
        analyse.postDelayed({ autoAufnahme() }, 250)
    }

    private fun autoAufnahme() {
        try {
            if (!serieAktiv) return
            val k = puffer.bestes(600) ?: return
            if (synchronized(serie) { serie.any { it.first === k.bmp } }) return
            val rgb = alsMat(k.bmp)
            val e = runCatching { Detector.analysiere(rgb, Einstellungen.lade(this), mitMaske = true) }.getOrNull()
            rgb.release()
            if (e == null || e.n < 10 || e.scharfAnteil < 0.08f) return
            val anzahl = synchronized(serie) { serie.add(k.bmp to e); serie.size }
            vibriere()
            Diagnose.log("Auto-Serie: Bild $anzahl mit ${e.n} Köpfen")
            runOnUiThread {
                zeigeSerieKnopf()
                if (anzahl >= serieZiel && serieAktiv) { serieAktiv = false; beendeSerie() }
            }
        } finally { autoLaeuft = false }
    }

    private fun vibriere() {
        runCatching {
            val v = if (Build.VERSION.SDK_INT >= 31)
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
            else getSystemService(VIBRATOR_SERVICE) as android.os.Vibrator
            v.vibrate(android.os.VibrationEffect.createOneShot(60, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun beendeSerie() {
        zeigeSerieKnopf()
        val liste = synchronized(serie) { serie.toList() }
        zeigeZusammenfassung(liste, "🎯 Auto-Serie fertig", "Bilder", "Serie", "Auto-Serie aus ${liste.size} Bildern",
            Pflanzen.aktiv(this)) { synchronized(serie) { serie.clear() } }
    }

    /** Zusammenfassung mehrerer Bilder (Auto-Serie oder Papier-Proben) mit Streuung; speichert als eine Messung. */
    private fun zeigeZusammenfassung(liste: List<Pair<Bitmap, Ergebnis>>, titel: String, einheit: String,
                                     dateiArt: String, notiz: String, pflanze: String, verworfen: () -> Unit) {
        if (liste.isEmpty()) return
        val n = liste.sumOf { it.second.n }
        fun summe(k: Klasse) = liste.sumOf { it.second.anzahl(k) }
        fun proz(k: Klasse) = if (n == 0) 0f else 100f * summe(k) / n
        var flaeche = 0f; var geschaetzt = false; var ohneMassstab = false
        for ((_, e) in liste) {
            val w = Massstab.wirksam(this, e)
            val f = Massstab.flaeche(e, w.mmBreite)
            if (f == null) ohneMassstab = true else flaeche += f
            if (w.geschaetzt) geschaetzt = true
        }
        val dichte = if (!ohneMassstab && flaeche > 0f) n / flaeche else null
        // Streuung zwischen den Bildern: 95-%-Bereich des Mittelwerts
        fun streuung(k: Klasse): String {
            val werte = liste.filter { it.second.n > 0 }.map { it.second.prozent(k).toDouble() }
            if (werte.size < 2) return ""
            val m = werte.average()
            val sd = kotlin.math.sqrt(werte.sumOf { (it - m) * (it - m) } / (werte.size - 1))
            val ki = 1.96 * sd / kotlin.math.sqrt(werte.size.toDouble())
            return " ± %.0f".format(ki)
        }
        fun spanne(k: Klasse): String {
            val w = liste.filter { it.second.n > 0 }.map { it.second.prozent(k) }
            return if (w.isEmpty()) "" else "%.0f–%.0f %%".format(w.min(), w.max())
        }
        val text = buildString {
            append("${liste.size} $einheit · $n Köpfe gesamt\n\n")
            for (k in Klasse.values())
                append("${k.anzeige}: ${"%.0f".format(proz(k))} %${streuung(k)}   (einzeln ${spanne(k)})\n")
            append("\n± = 95-%-Bereich. Ist er groß, mehr Proben bzw. Stellen messen.\n")
            if (dichte == null) append("\n📏 Ohne Maßstab keine Köpfe/mm² – einmal mit Millimeterpapier kalibrieren.\n")
            if (dichte != null) append((if (geschaetzt) "≈ " else "") + "%.0f Köpfe/mm² (%.2f mm² ausgewertet)\n".format(dichte, flaeche))
            append("\nSpeichern für 🌿 $pflanze?")
        }
        AlertDialog.Builder(this).setTitle(titel).setMessage(text)
            .setPositiveButton("Speichern") { _, _ -> speichereSerie(liste, pflanze, dichte, flaeche, geschaetzt, dateiArt, notiz) }
            .setNegativeButton("Verwerfen") { _, _ -> verworfen() }
            .setCancelable(false).show()
    }

    private fun speichereSerie(liste: List<Pair<Bitmap, Ergebnis>>, pflanze: String, dichte: Float?, flaeche: Float,
                               geschaetzt: Boolean, dateiArt: String = "Serie", notizText: String = "") {
        status.text = "Speichere …"
        analyse.post {
            val id = System.currentTimeMillis()
            val basis = Bildablage.dateiname(this, pflanze, dateiArt, id).removeSuffix(".jpg")
            val uris = ArrayList<String>()
            var bestesM = ""; var bestesO = ""
            val bester = liste.maxByOrNull { it.second.n }
            var besteE: Ergebnis? = null
            val weitereE = ArrayList<Ergebnis>()
            liste.forEachIndexed { i, (bmp, e) ->
                val markiert = Zeichnen.markiert(bmp, e)
                val m = Bildablage.speichere(this, pflanze, "${basis}_${i + 1}.jpg", markiert, 90)?.toString() ?: ""
                val o = Bildablage.speichere(this, pflanze, "${basis}_${i + 1}_original.jpg", bmp, 95)?.toString() ?: ""
                markiert.recycle()
                if (bmp === bester?.first) { bestesM = m; bestesO = o; besteE = e } else { uris.add(m); uris.add(o); weitereE.add(e) }
            }
            // Erkennung je Bild speichern (Reihenfolge wie bildPaare: Hauptbild, dann weitere) – fürs Nachbearbeiten
            val ergebnisPfade = (listOfNotNull(besteE) + weitereE).mapIndexed { j, e ->
                ErgebnisDatei.pfad(this, id, j).also { ErgebnisDatei.speichere(it, e) }
            }
            val n = liste.sumOf { it.second.n }
            // erste Messung nach dem Kalibrieren: Referenz-Kopfgröße für die Zoomerkennung
            if (Massstab.mmBreite(this) > 0f && Massstab.kopfRef(this) == 0f)
                bester?.second?.let { e -> Massstab.kopfAnteil(e)?.let { Massstab.setzeKopfRef(this, it) } }
            Messungen.neu(this, Messung(
                id = id, zeit = id, pflanze = pflanze, n = n,
                klar = liste.sumOf { it.second.anzahl(Klasse.KLAR) },
                milchig = liste.sumOf { it.second.anzahl(Klasse.MILCHIG) },
                bernstein = liste.sumOf { it.second.anzahl(Klasse.BERNSTEIN) },
                bild = bestesM, original = bestesO, notiz = notizText,
                dichte = dichte ?: -1f, flaecheMm2 = if (dichte != null) flaeche else -1f,
                kopfUm = if (geschaetzt) -1f else bester?.second?.let { Massstab.kopfUm(it, Massstab.mmBreite(this)) } ?: -1f,
                weitere = uris, ergebnisse = ergebnisPfade,
            ))
            synchronized(serie) { serie.clear() }
            runOnUiThread {
                status.text = "Mikroskop verbunden"
                Toast.makeText(this, "Gespeichert in Bilder/${Bildablage.HAUPTORDNER}/${Bildablage.ordnerName(pflanze)}",
                    Toast.LENGTH_LONG).show()
            }
        }
    }

    // ------------------------------------------------------------ Papier-Messung (Proben auf Millimeterpapier)
    private fun papierHinweis() =
        if (papierAktiv) "📄 Probe ${papierListe.size + 1}/$papierZiel · 🌿 $papierPflanze\n" else ""

    private fun zeigePapierZustand() {
        val messKnopf = findViewById<Button>(R.id.messen)
        if (papierAktiv) {
            overlay.zeige(null); zeigeWerte(null)
            liveSchalter.isEnabled = false
            papierKnopf.text = "■ Papier ${papierListe.size}/$papierZiel"
            messKnopf.text = "AUFNEHMEN\nProbe ${papierListe.size + 1}/$papierZiel"
            messKnopf.textSize = 15f
            status.text = papierHinweis() + "Probe auflegen, scharf stellen, AUFNEHMEN – oder „Bild laden“"
        } else {
            liveSchalter.isEnabled = true
            papierKnopf.text = "📄 Papier"
            messKnopf.text = "MESSEN"
            messKnopf.textSize = 18f
        }
    }

    private fun schaltePapier() {
        if (papierAktiv) {
            val b = AlertDialog.Builder(this).setTitle("Papier-Messung beenden?")
            if (papierListe.isNotEmpty()) b.setPositiveButton("Auswerten (${papierListe.size} Proben)") { _, _ -> beendePapier() }
            b.setNegativeButton("Verwerfen") { _, _ -> papierAktiv = false; papierListe.clear(); zeigePapierZustand() }
                .setNeutralButton("Weiter messen", null).show()
            return
        }
        if (serieAktiv) { serieAktiv = false; zeigeSerieKnopf() }
        val pflanzen = Pflanzen.infos(this).filter { it.phaseAm(java.time.LocalDate.now())?.first != Phase.LAGERUNG }
            .map { it.name }.ifEmpty { Pflanzen.alle(this) }
        val vorwahl = pflanzen.indexOf(Pflanzen.aktiv(this)).coerceAtLeast(0)
        var wahl = vorwahl
        AlertDialog.Builder(this).setTitle("📄 Papier-Messung – Pflanze")
            .setSingleChoiceItems(pflanzen.map { "🌿 $it" }.toTypedArray(), vorwahl) { _, i -> wahl = i }
            .setPositiveButton("Weiter") { _, _ ->
                val anzahlen = arrayOf(1, 2, 3, 4, 5, 6, 8, 10)
                var z = 2
                AlertDialog.Builder(this).setTitle("Wie viele Proben?")
                    .setSingleChoiceItems(anzahlen.map { "$it" }.toTypedArray(), z) { _, i -> z = i }
                    .setPositiveButton("Start") { _, _ ->
                        papierPflanze = pflanzen[wahl]
                        Pflanzen.waehle(this, papierPflanze); zeigePflanzen()
                        papierZiel = anzahlen[z]
                        papierListe.clear()
                        papierAktiv = true
                        zeigePapierZustand()
                    }
                    .setNegativeButton("Abbrechen", null).show()
            }
            .setNegativeButton("Abbrechen", null).show()
    }

    private fun papierAufnahme() {
        if (!verbunden) { Toast.makeText(this, "Kein Mikroskop verbunden", Toast.LENGTH_SHORT).show(); return }
        status.text = papierHinweis() + "Werte aus …"
        analyse.post {
            val k = puffer.bestes(2000)
            val bmp = k?.bmp ?: run {
                val rgb = aktuellesBild() ?: return@post
                val rgba = Mat(); Imgproc.cvtColor(rgb, rgba, Imgproc.COLOR_RGB2RGBA)
                val b = Bitmap.createBitmap(rgb.cols(), rgb.rows(), Bitmap.Config.ARGB_8888)
                Utils.matToBitmap(rgba, b); rgb.release(); rgba.release(); b
            }
            runOnUiThread { zeigeFoto(bmp) }
        }
    }

    /** Schritt 1: nur das Foto zeigen – Schärfe prüfen, dann auswerten oder neu aufnehmen. */
    private fun zeigeFoto(bmp: Bitmap) {
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        box.addView(ZoomBild(this).apply { setzeBild(bmp); setBackgroundColor(0xFF000000.toInt()) },
            android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, (340 * d).toInt()))
        box.addView(TextView(this).apply {
            setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), 0); textSize = 13f
            text = "Hineinzoomen und prüfen, ob die Trichome scharf sind. ${bmp.width}×${bmp.height} Pixel."
        })
        status.text = papierHinweis() + "Foto prüfen"
        AlertDialog.Builder(this).setTitle("Probe ${papierListe.size + 1}/$papierZiel · Foto prüfen")
            .setView(box)
            .setPositiveButton("Auswerten") { _, _ -> papierAuswerten(bmp) }
            .setNegativeButton("Neues Foto") { _, _ -> zeigePapierZustand() }
            .setCancelable(false).show()
    }

    /** Schritt 2: Erkennung auf dem fertigen Foto – ohne Schärfemaske (Schärfe wurde von Hand geprüft). */
    private fun papierAuswerten(bmp: Bitmap) {
        status.text = papierHinweis() + "Werte aus …"
        analyse.post {
            val rgb = alsMat(bmp)
            val p = Einstellungen.lade(this).copy(schaerfeFilter = false)
            val e = runCatching { Detector.analysiere(rgb, p, mitMaske = false) }.getOrNull()
            rgb.release()
            if (e == null) { runOnUiThread { status.text = papierHinweis() + "Auswertung fehlgeschlagen" }; return@post }
            val markiert = Zeichnen.markiert(bmp, e)
            runOnUiThread { zeigeProbe(bmp, markiert, e) }
        }
    }

    private fun zeigeProbe(bmp: Bitmap, markiertStart: Bitmap, eStart: Ergebnis) {
        val d = resources.displayMetrics.density
        var e = eStart
        val korrigiert = HashSet<Int>()
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val bildV = ZoomBild(this).apply { setzeBild(markiertStart); setBackgroundColor(0xFF000000.toInt()) }
        box.addView(bildV, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, (320 * d).toInt()))
        val textV = TextView(this).apply { setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), 0); textSize = 15f }
        box.addView(textV)
        fun zeigeText() {
            val w = Massstab.wirksam(this, e)
            val dichte = Massstab.dichte(e, w.mmBreite)
            textV.text = buildString {
                append("${e.n} Köpfe im ganzen Bild\n")
                append("klar %.0f %% · milchig %.0f %% · bernstein %.0f %%".format(
                    e.prozent(Klasse.KLAR), e.prozent(Klasse.MILCHIG), e.prozent(Klasse.BERNSTEIN)))
                if (dichte != null) append("\n%.0f Köpfe/mm²".format(dichte))
                if (e.n < 10) append("\n⚠ Sehr wenige Köpfe – Schärfe/Ausschnitt prüfen")
                append("\n👆 Kreis antippen = korrigieren (klar → milchig → bernstein → kein Kopf) · daneben tippen = Kopf nachtragen")
                if (korrigiert.isNotEmpty()) append(" · ${korrigiert.size} korrigiert")
            }
        }
        zeigeText()
        val nachgetragen = HashSet<Int>()
        val par = Einstellungen.lade(this).copy(schaerfeFilter = false)
        bildV.beiTipp = { x, y ->
            val war = Korrektur.naechster(e, x, y)
            Korrektur.tippe(e, x, y, bmp, par)?.let { (neu, i) ->
                e = neu
                if (war != null) korrigiert.add(i) else nachgetragen.add(i)
                bildV.ersetzeBild(Zeichnen.markiert(bmp, e)); zeigeText()
            }
        }
        AlertDialog.Builder(this).setTitle("Probe ${papierListe.size + 1}/$papierZiel · 🌿 $papierPflanze")
            .setView(box)
            .setPositiveButton("Übernehmen") { _, _ ->
                Lernen.merke(this, korrigiert.mapNotNull { i -> e.koepfe.getOrNull(i)?.takeIf { !it.ignoriert }?.let { it to it.klasse } })
                papierListe.add(bmp to e)
                vibriere()
                if (papierListe.size >= papierZiel) beendePapier() else zeigePapierZustand()
            }
            .setNegativeButton("Neues Foto") { _, _ -> zeigePapierZustand() }
            .setCancelable(false).show()
    }

    private fun beendePapier() {
        val liste = papierListe.toList()
        papierAktiv = false
        papierListe.clear()
        zeigePapierZustand()
        zeigeZusammenfassung(liste, "📄 Papier-Messung fertig", "Proben", "Papier",
            "Papier-Messung, ${liste.size} Proben", papierPflanze) {}
    }

    // ------------------------------------------------------------ Messen / Laden
    private fun messen() {
        if (papierAktiv) { papierAufnahme(); return }
        if (!verbunden) {
            Toast.makeText(this, "Kein Mikroskop verbunden – du kannst ein Bild laden.", Toast.LENGTH_LONG).show()
            return
        }
        analyse.post {
            val bester = puffer.bestes(3000)
            val rgb = bester?.let { alsMat(it.bmp) } ?: aktuellesBild()
            if (rgb == null) {
                runOnUiThread { Toast.makeText(this, "Noch kein Kamerabild", Toast.LENGTH_SHORT).show() }
                return@post
            }
            val bmp = Bitmap.createBitmap(rgb.cols(), rgb.rows(), Bitmap.Config.ARGB_8888)
            val rgba = Mat(); Imgproc.cvtColor(rgb, rgba, Imgproc.COLOR_RGB2RGBA)
            Utils.matToBitmap(rgba, bmp)
            rgb.release(); rgba.release()
            if (bester != null) runOnUiThread {
                Toast.makeText(this, "Schärfstes Bild der letzten 3 Sekunden", Toast.LENGTH_SHORT).show()
            }
            val f = File(cacheDir, "aufnahme.jpg")
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            bmp.recycle()
            runOnUiThread {
                startActivity(Intent(this, ErgebnisActivity::class.java).putExtra(ErgebnisActivity.PFAD, f.absolutePath))
            }
        }
    }

    private fun oeffneBild(uri: Uri) {
        if (papierAktiv) {
            analyse.post {
                val b = runCatching { Bildablage.lade(this, uri.toString(), 2400) }.getOrNull()
                runOnUiThread {
                    if (b == null) Toast.makeText(this, "Bild konnte nicht gelesen werden", Toast.LENGTH_SHORT).show()
                    else zeigeFoto(b)
                }
            }
            return
        }
        val f = File(cacheDir, "geladen.jpg")
        runCatching {
            contentResolver.openInputStream(uri)!!.use { ein -> FileOutputStream(f).use { ein.copyTo(it) } }
        }.onFailure {
            Toast.makeText(this, "Bild konnte nicht gelesen werden", Toast.LENGTH_SHORT).show(); return
        }
        startActivity(Intent(this, ErgebnisActivity::class.java).putExtra(ErgebnisActivity.PFAD, f.absolutePath))
    }

    // ------------------------------------------------------------ Pflanzen
    private fun zeigePflanzen() {
        val leiste = findViewById<android.widget.LinearLayout>(R.id.pflanzenLeiste)
        leiste.removeAllViews()
        val d = resources.displayMetrics.density
        val aktiv = Pflanzen.aktiv(this)
        fun chip(text: String, an: Boolean, klick: () -> Unit, lang: (() -> Unit)? = null) {
            val t = TextView(this).apply {
                this.text = text; textSize = 15f
                setPadding((16 * d).toInt(), (7 * d).toInt(), (16 * d).toInt(), (7 * d).toInt())
                setBackgroundResource(if (an) R.drawable.chip_an else R.drawable.chip_aus)
                setTextColor(if (an) 0xFF0F1410.toInt() else ContextCompat.getColor(this@MainActivity, R.color.text))
                if (an) setTypeface(typeface, android.graphics.Typeface.BOLD)
                setOnClickListener { klick() }
                lang?.let { l -> setOnLongClickListener { l(); true } }
            }
            leiste.addView(t, android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * d).toInt() })
        }
        for (p in Pflanzen.alle(this)) {
            val ph = Pflanzen.kurzPhase(this, p)?.let { " · $it" } ?: ""
            chip("🌿 $p$ph", p == aktiv, { Pflanzen.waehle(this, p); zeigePflanzen() }, { pflanzeBearbeiten(p) })
        }
        chip("＋", false, { neuePflanze() })
    }

    private fun neuePflanze() {
        val feld = EditText(this).apply { hint = "Name, z. B. Sorte oder Nummer"; setSingleLine() }
        AlertDialog.Builder(this).setTitle("Neue Pflanze").setView(feld)
            .setPositiveButton("Anlegen") { _, _ ->
                val n = feld.text.toString().trim()
                if (!Pflanzen.neu(this, n)) {
                    Toast.makeText(this, "Name leer oder schon vorhanden", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Wachstum Tag 1 = heute – im Pflanzenmenü änderbar", Toast.LENGTH_LONG).show()
                    startActivity(Intent(this, PflanzeActivity::class.java).putExtra(PflanzeActivity.PFLANZE, n))
                }
                zeigePflanzen()
            }
            .setNegativeButton("Abbrechen", null).show()
    }

    private fun pflanzeBearbeiten(p: String) {
        val anzahl = Messungen.alle(this).count { it.pflanze == p }
        AlertDialog.Builder(this).setTitle("🌿 $p")
            .setItems(arrayOf("Phasen & Notizen", "Umbenennen", "Löschen")) { _, i ->
                if (i == 0) {
                    startActivity(Intent(this, PflanzeActivity::class.java).putExtra(PflanzeActivity.PFLANZE, p))
                } else if (i == 1) {
                    val feld = EditText(this).apply { setText(p); setSingleLine(); selectAll() }
                    AlertDialog.Builder(this).setTitle("Umbenennen").setView(feld)
                        .setPositiveButton("OK") { _, _ ->
                            if (!Pflanzen.umbenennen(this, p, feld.text.toString().trim()))
                                Toast.makeText(this, "Name leer oder schon vorhanden", Toast.LENGTH_SHORT).show()
                            zeigePflanzen()
                        }
                        .setNegativeButton("Abbrechen", null).show()
                } else {
                    AlertDialog.Builder(this).setTitle("„$p“ löschen?")
                        .setMessage(if (anzahl == 0) "Die Pflanze hat noch keine Einträge."
                            else "$anzahl Einträge (Messungen und Fotos) samt Bildern werden endgültig gelöscht.")
                        .setPositiveButton("Löschen") { _, _ -> Pflanzen.loesche(this, p); zeigePflanzen() }
                        .setNegativeButton("Abbrechen", null).show()
                }
            }.show()
    }

    // ------------------------------------------------------------ Foto mit der Handykamera
    private var fotoUri: Uri? = null
    private var fotoPflanze = ""

    private val fotoAufnahme = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = fotoUri ?: return@registerForActivityResult
        fotoUri = null
        if (ok) {
            val jetzt = System.currentTimeMillis()
            Messungen.neu(this, Messung(id = jetzt, zeit = jetzt, pflanze = fotoPflanze,
                n = 0, klar = 0, milchig = 0, bernstein = 0, bild = u.toString(), typ = "foto"))
            Toast.makeText(this, "Foto gespeichert in Bilder/${Bildablage.HAUPTORDNER}/${Bildablage.ordnerName(fotoPflanze)}",
                Toast.LENGTH_LONG).show()
        } else {
            Bildablage.loesche(this, u.toString())
        }
    }

    private val kameraRechtFuerFoto = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) foto() else Toast.makeText(this, "Für Fotos wird die Kamera-Berechtigung gebraucht", Toast.LENGTH_LONG).show()
    }

    private fun foto() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            kameraRechtFuerFoto.launch(Manifest.permission.CAMERA); return
        }
        val p = Pflanzen.aktiv(this)
        val u = Bildablage.neuerEintrag(this, p, Bildablage.dateiname(this, p, "Foto"))
        if (u == null) { Toast.makeText(this, "Speicherplatz für Foto nicht verfügbar", Toast.LENGTH_SHORT).show(); return }
        fotoUri = u; fotoPflanze = p
        runCatching { fotoAufnahme.launch(u) }.onFailure {
            Bildablage.loesche(this, u.toString()); fotoUri = null
            Toast.makeText(this, "Keine Kamera-App gefunden", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        fotoUri?.let { out.putString("fotoUri", it.toString()) }
        out.putString("fotoPflanze", fotoPflanze)
    }
}
