package de.bernhard.trichom

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.os.Build

/** Textbericht: welche USB-Geräte und Kameras Android sieht, plus letzte Fehler. */
object Diagnose {
    val protokoll = ArrayList<String>()

    fun log(s: String) {
        synchronized(protokoll) {
            protokoll.add(java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.GERMANY).format(java.util.Date()) + "  " + s)
            if (protokoll.size > 40) protokoll.removeAt(0)
        }
    }

    private fun klasse(c: Int) = when (c) {
        UsbConstants.USB_CLASS_VIDEO -> "Video (UVC)"
        UsbConstants.USB_CLASS_AUDIO -> "Audio"
        UsbConstants.USB_CLASS_MASS_STORAGE -> "Speicher"
        UsbConstants.USB_CLASS_HID -> "HID"
        UsbConstants.USB_CLASS_MISC -> "Misc/Verbund"
        UsbConstants.USB_CLASS_VENDOR_SPEC -> "herstellerspezifisch"
        UsbConstants.USB_CLASS_PER_INTERFACE -> "je Schnittstelle"
        UsbConstants.USB_CLASS_COMM -> "Kommunikation"
        UsbConstants.USB_CLASS_CDC_DATA -> "CDC-Daten"
        else -> "Klasse $c"
    }

    fun bericht(ctx: Context): String = buildString {
        append("TrichomScope ${runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()}\n")
        append("Gerät: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n")

        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val liste = um.deviceList.values
        append("USB-Geräte: ${liste.size}\n")
        if (liste.isEmpty()) append("  (keins – Mikroskop eingesteckt und eingeschaltet? Manche Modelle laden per USB nur)\n")
        for (d in liste) {
            append("• ${d.productName ?: "?"} / ${d.manufacturerName ?: "?"}\n")
            append("  VID:PID %04x:%04x · Geräteklasse: %s/%d · Erlaubnis: %s\n".format(
                d.vendorId, d.productId, klasse(d.deviceClass), d.deviceSubclass, if (um.hasPermission(d)) "ja" else "nein"))
            for (i in 0 until d.interfaceCount) {
                val f = d.getInterface(i)
                append("  Schnittstelle $i: ${klasse(f.interfaceClass)} sub ${f.interfaceSubclass} · ${f.endpointCount} Endpunkte\n")
            }
        }

        append("\nAndroid-Kameras:\n")
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        runCatching {
            for (id in cm.cameraIdList) {
                val c = cm.getCameraCharacteristics(id)
                val lage = when (c.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERN (USB)"
                    CameraCharacteristics.LENS_FACING_BACK -> "hinten"
                    CameraCharacteristics.LENS_FACING_FRONT -> "vorne"
                    else -> "?"
                }
                append("  Kamera $id: $lage\n")
            }
        }.onFailure { append("  nicht abfragbar: ${it.message}\n") }

        append("\nProtokoll:\n")
        synchronized(protokoll) { protokoll.forEach { append("  $it\n") } }
    }
}
