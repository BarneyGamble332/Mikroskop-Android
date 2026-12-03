package de.bernhard.trichom

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.view.Surface

/**
 * Zweiter Kameraweg: Android selbst stellt USB-Kameras (UVC) bei vielen neueren Geräten als
 * "externe Kamera" über Camera2 bereit. Dann kann die UVC-Bibliothek sie oft nicht öffnen,
 * dieser Weg funktioniert aber.
 */
class ExterneKamera(
    private val ctx: Context,
    private val handler: Handler,
    /** NV21-Bild, Breite, Höhe */
    private val beiBild: (ByteArray, Int, Int) -> Unit,
    private val beiZustand: (String, Boolean) -> Unit,
) {
    private val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var geraet: CameraDevice? = null
    private var sitzung: CameraCaptureSession? = null
    private var leser: ImageReader? = null
    private var nv21: ByteArray? = null
    var breite = 0; private set
    var hoehe = 0; private set

    companion object {
        fun externeIds(ctx: Context): List<String> {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            return runCatching {
                cm.cameraIdList.filter {
                    cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                        CameraCharacteristics.LENS_FACING_EXTERNAL
                }
            }.getOrDefault(emptyList())
        }
    }

    /** Wählt die Auflösung und liefert sie zurück (für das Seitenverhältnis der Vorschau). */
    fun waehleGroesse(id: String): android.util.Size? {
        val map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return null
        val groessen = map.getOutputSizes(ImageFormat.YUV_420_888) ?: return null
        return groessen.filter { it.width <= 1920 && it.height <= 1080 }.maxByOrNull { it.width * it.height }
            ?: groessen.minByOrNull { it.width * it.height }
    }

    @SuppressLint("MissingPermission")
    fun oeffne(id: String, vorschau: Surface) {
        val g = waehleGroesse(id) ?: run { beiZustand("Externe Kamera liefert keine Bildgrößen", false); return }
        breite = g.width; hoehe = g.height
        val r = ImageReader.newInstance(g.width, g.height, ImageFormat.YUV_420_888, 3)
        leser = r
        r.setOnImageAvailableListener({ rd ->
            val img = rd.acquireLatestImage() ?: return@setOnImageAvailableListener
            try { beiBild(alsNv21(img), img.width, img.height) } finally { img.close() }
        }, handler)

        try {
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(cd: CameraDevice) {
                    geraet = cd
                    @Suppress("DEPRECATION")
                    cd.createCaptureSession(listOf(vorschau, r.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            sitzung = s
                            val req = cd.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(vorschau); addTarget(r.surface)
                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            }
                            runCatching { s.setRepeatingRequest(req.build(), null, handler) }
                                .onSuccess { beiZustand("${g.width}×${g.height} (Android-Kameraschnittstelle)", true) }
                                .onFailure { beiZustand("Bildstrom startet nicht: ${it.message}", false) }
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            beiZustand("Externe Kamera: Konfiguration fehlgeschlagen", false)
                        }
                    }, handler)
                }
                override fun onDisconnected(cd: CameraDevice) { schliesse(); beiZustand("getrennt", false) }
                override fun onError(cd: CameraDevice, fehler: Int) {
                    schliesse(); beiZustand("Externe Kamera Fehler $fehler", false)
                }
            }, handler)
        } catch (e: Exception) {
            beiZustand("Externe Kamera: ${e.message}", false)
        }
    }

    fun schliesse() {
        runCatching { sitzung?.close() }; sitzung = null
        runCatching { geraet?.close() }; geraet = null
        runCatching { leser?.close() }; leser = null
    }

    /** YUV_420_888 (beliebige Strides) -> NV21 */
    private fun alsNv21(img: Image): ByteArray {
        val w = img.width; val h = img.height
        val groesse = w * h * 3 / 2
        val out = nv21?.takeIf { it.size == groesse } ?: ByteArray(groesse).also { nv21 = it }
        val y = img.planes[0]; val u = img.planes[1]; val v = img.planes[2]
        val yb = y.buffer; val ys = y.rowStride
        var o = 0
        for (r in 0 until h) {
            yb.position(r * ys); yb.get(out, o, w); o += w
        }
        val ub = u.buffer; val vb = v.buffer
        val uvRs = u.rowStride; val uvPs = u.pixelStride
        for (r in 0 until h / 2) {
            for (c in 0 until w / 2) {
                val i = r * uvRs + c * uvPs
                out[o++] = vb.get(i)
                out[o++] = ub.get(i)
            }
        }
        return out
    }
}
