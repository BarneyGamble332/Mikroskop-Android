package de.bernhard.trichom.mini

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foto mit der Rückkamera ohne sichtbare Vorschau (auch bei ausgeschaltetem Bildschirm).
 * Ablauf: Kamera öffnen, ~2,5 s Vorschau ins Leere (Belichtung und Fokus einregeln), dann JPEG aufnehmen.
 * Das Foto wird aufrecht gespeichert (EXIF-Drehung eingerechnet) plus eine kleine Vorschau.
 */
object Kamera {
    private const val MAX_PIXEL = 8_500_000      // ca. 8 MP reichen und schonen den Speicher des A6+

    @SuppressLint("MissingPermission")
    fun nimmFoto(ctx: Context, fertig: (File?, String?) -> Unit) {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = runCatching {
            cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
        }.getOrNull() ?: run { fertig(null, "keine Rückkamera"); return }
        val ch = cm.getCameraCharacteristics(id)
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: run { fertig(null, "keine Bildgrößen"); return }
        val groesse = map.getOutputSizes(ImageFormat.JPEG).filter { it.width * it.height <= MAX_PIXEL }
            .maxByOrNull { it.width * it.height } ?: map.getOutputSizes(ImageFormat.JPEG).minByOrNull { it.width * it.height }!!
        val sensor = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val thread = HandlerThread("foto").apply { start() }
        val h = Handler(thread.looper)
        val erledigt = AtomicBoolean(false)
        var geraet: CameraDevice? = null
        var sitzung: CameraCaptureSession? = null
        val leser = ImageReader.newInstance(groesse.width, groesse.height, ImageFormat.JPEG, 2)
        val st = SurfaceTexture(false).apply { setDefaultBufferSize(640, 480) }
        val vorschau = Surface(st)

        fun ende(f: File?, fehler: String?) {
            if (!erledigt.compareAndSet(false, true)) return
            runCatching { sitzung?.close() }; runCatching { geraet?.close() }
            runCatching { leser.close() }; runCatching { vorschau.release() }; runCatching { st.release() }
            thread.quitSafely()
            fertig(f, fehler)
        }
        h.postDelayed({ ende(null, "Zeitüberschreitung") }, 20_000)

        leser.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val buf = img.planes[0].buffer
                val bytes = ByteArray(buf.remaining()); buf.get(bytes)
                ende(speichere(ctx, bytes), null)
            } catch (e: Exception) {
                ende(null, "Speichern: ${e.message}")
            } finally { img.close() }
        }, h)

        try {
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(cd: CameraDevice) {
                    geraet = cd
                    @Suppress("DEPRECATION")
                    cd.createCaptureSession(listOf(vorschau, leser.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            sitzung = s
                            val vor = cd.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(vorschau)
                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            }.build()
                            runCatching { s.setRepeatingRequest(vor, null, h) }
                            // Belichtung/Fokus einregeln lassen, dann auslösen
                            h.postDelayed({
                                runCatching {
                                    val foto = cd.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                        addTarget(leser.surface)
                                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                        set(CaptureRequest.JPEG_ORIENTATION, (sensor + MiniEinstellungen.drehung(ctx)) % 360)
                                        set(CaptureRequest.JPEG_QUALITY, 92.toByte())
                                    }.build()
                                    s.capture(foto, null, h)
                                }.onFailure { ende(null, "Auslösen: ${it.message}") }
                            }, 2500)
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) = ende(null, "Kamera-Konfiguration fehlgeschlagen")
                    }, h)
                }
                override fun onDisconnected(cd: CameraDevice) = ende(null, "Kamera getrennt")
                override fun onError(cd: CameraDevice, fehler: Int) = ende(null, "Kamerafehler $fehler")
            }, h)
        } catch (e: Exception) {
            ende(null, "Kamera öffnen: ${e.message}")
        }
    }

    /** JPEG aufrecht speichern + Vorschau (640 px) */
    private fun speichere(ctx: Context, jpeg: ByteArray): File {
        val name = MiniSpeicher.neuerFotoName()
        val ziel = File(MiniSpeicher.fotoOrdner(ctx), name)
        val roh = File(ctx.cacheDir, "roh.jpg"); roh.writeBytes(jpeg)
        val grad = when (ExifInterface(roh.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
        if (grad == 0) {
            roh.copyTo(ziel, overwrite = true)
        } else {
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            val gedreht = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(grad.toFloat()) }, true)
            FileOutputStream(ziel).use { gedreht.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            if (gedreht !== bmp) gedreht.recycle(); bmp.recycle()
        }
        roh.delete()
        erzeugeVorschau(ctx, ziel)
        return ziel
    }

    fun erzeugeVorschau(ctx: Context, foto: File): File {
        val ziel = File(MiniSpeicher.vorschauOrdner(ctx), foto.name)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(foto.absolutePath, o)
        var stufe = 1
        while (maxOf(o.outWidth, o.outHeight) / (stufe * 2) >= 640) stufe *= 2
        val b = BitmapFactory.decodeFile(foto.absolutePath, BitmapFactory.Options().apply { inSampleSize = stufe }) ?: return ziel
        FileOutputStream(ziel).use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        b.recycle()
        return ziel
    }
}
