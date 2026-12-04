package de.bernhard.trichom

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

/**
 * Treiber für "Geek szitman supercamera"-Mikroskope/Endoskope (Protokoll com.useeplus.protocol,
 * z. B. Anesok). Kein UVC: eigenes Bulk-Protokoll, liefert JPEG-Bilder.
 *
 * Nach dem quelloffenen Nachbau von hbens (CC0):
 * https://github.com/hbens/geek-szitman-supercamera
 *
 * Paketaufbau (je Lesevorgang bis 1024 Byte, little-endian):
 *   0-1  Magic 0xBBAA (Bytes AA BB)
 *   2    Kamera-ID (7 oder 11)
 *   3-4  Länge (ohne diese 5 Kopfbytes)
 *   5    Bild-ID (wechselt mit jedem neuen Bild)
 *   6    Kameranummer
 *   7    Flags: Bit0 Lagesensor, Bit1 Knopf gedrückt
 *   8-11 Lagesensor
 *   12.. JPEG-Daten bis 5+Länge
 */
class SuperKamera(
    private val usb: UsbManager,
    private val geraet: UsbDevice,
    private val beiBild: (Bitmap) -> Unit,
    private val beiKnopf: () -> Unit,
    private val beiZustand: (String, Boolean) -> Unit,
) {
    companion object {
        val BEKANNT = setOf(0x0329 to 0x2022, 0x2ce3 to 0x3828, 0x3301 to 0x2001)
        fun istSuperKamera(d: UsbDevice) = (d.vendorId to d.productId) in BEKANNT
    }

    @Volatile private var laeuft = false
    /** fertige JPEGs vom USB-Leser an den Verarbeiter – immer nur das neueste */
    private val fach = java.util.concurrent.ArrayBlockingQueue<ByteArray>(1)
    @Volatile private var verbunden = false
    private var verbindung: UsbDeviceConnection? = null
    private val beansprucht = ArrayList<UsbInterface>()

    fun starte() {
        if (laeuft) return
        laeuft = true
        // Verarbeiter: dekodiert getrennt vom USB-Lesen, damit dort keine Pakete verloren gehen
        thread(name = "superkamera-bilder") {
            while (laeuft) {
                val jpeg = runCatching { fach.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull() ?: continue
                val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: continue
                if (!verbunden) {
                    verbunden = true
                    Diagnose.log("Supercamera: erstes Bild ${bmp.width}×${bmp.height}")
                    beiZustand("${bmp.width}×${bmp.height} (Supercamera-Protokoll)", true)
                }
                runCatching { beiBild(bmp) }
            }
        }
        thread(name = "superkamera") {
            try { lauf() } catch (e: Exception) {
                Diagnose.log("Supercamera: ${e.javaClass.simpleName}: ${e.message}")
                beiZustand("Fehler: ${e.message}", false)
            } finally { aufraeumen() }
        }
    }

    fun stoppe() { laeuft = false }

    private fun endpunkt(f: UsbInterface?, richtung: Int, nummer: Int): UsbEndpoint? {
        if (f == null) return null
        for (i in 0 until f.endpointCount) {
            val e = f.getEndpoint(i)
            if (e.direction == richtung && e.endpointNumber == nummer && e.type == UsbConstants.USB_ENDPOINT_XFER_BULK) return e
        }
        return null
    }

    private fun lauf() {
        val v = usb.openDevice(geraet) ?: run { beiZustand("USB-Gerät lässt sich nicht öffnen", false); return }
        verbindung = v

        // Schnittstellen: 0 (EP2), 1 alt 0 (ohne Endpunkte), 1 alt 1 (EP1)
        val alle = (0 until geraet.interfaceCount).map { geraet.getInterface(it) }
        val ifA = alle.firstOrNull { it.id == 0 }
        val ifB0 = alle.firstOrNull { it.id == 1 && it.alternateSetting == 0 }
        val ifB1 = alle.firstOrNull { it.id == 1 && it.alternateSetting == 1 }
        Diagnose.log("Supercamera: Schnittstellen A=${ifA != null} B0=${ifB0 != null} B1=${ifB1 != null}")

        for (f in listOfNotNull(ifA, ifB0 ?: ifB1)) {
            if (v.claimInterface(f, true)) beansprucht.add(f)
            else Diagnose.log("Supercamera: claimInterface ${f.id} fehlgeschlagen")
        }
        if (ifB1 != null && !v.setInterface(ifB1)) Diagnose.log("Supercamera: setInterface 1/1 fehlgeschlagen")

        // Endpunkte suchen (bei manchen Modellen vertauscht -> Fallback über alle Schnittstellen)
        val alleEp = alle.flatMap { f -> (0 until f.endpointCount).map { f.getEndpoint(it) } }
        fun ep(richtung: Int, nr: Int) = endpunkt(ifB1, richtung, nr) ?: endpunkt(ifA, richtung, nr)
            ?: alleEp.firstOrNull { it.direction == richtung && it.endpointNumber == nr }
        val ep1Out = ep(UsbConstants.USB_DIR_OUT, 1)
        val ep1In = ep(UsbConstants.USB_DIR_IN, 1)
        val ep2Out = ep(UsbConstants.USB_DIR_OUT, 2)
        if (ep1Out == null || ep1In == null || ep2Out == null) {
            beiZustand("Endpunkte nicht gefunden", false); return
        }

        // CLEAR_FEATURE(ENDPOINT_HALT) auf EP1
        v.controlTransfer(0x02, 0x01, 0, ep1Out.address, null, 0, 1000)

        // "Zauberworte": Begrüßung auf EP2, Stream-Start auf EP1
        val hallo = byteArrayOf(0xFF.toByte(), 0x55, 0xFF.toByte(), 0x55, 0xEE.toByte(), 0x10)
        val start = byteArrayOf(0xBB.toByte(), 0xAA.toByte(), 5, 0, 0)
        val r1 = v.bulkTransfer(ep2Out, hallo, hallo.size, 1000)
        val r2 = v.bulkTransfer(ep1Out, start, start.size, 1000)
        Diagnose.log("Supercamera: Init gesendet ($r1/$r2 Bytes)")

        val puf = ByteArray(1024)
        val bildDaten = ByteArrayOutputStream(64 * 1024)
        var bildId = -1
        var bilder = 0
        var kaputt = 0
        var fehlerInFolge = 0
        var knopfVorher = false

        while (laeuft) {
            val n = v.bulkTransfer(ep1In, puf, puf.size, 1000)
            if (n < 0) {
                fehlerInFolge++
                if (fehlerInFolge == 3) Diagnose.log("Supercamera: keine Daten (Timeout)")
                if (fehlerInFolge > 15) { beiZustand("Keine Bilddaten vom Mikroskop", false); return }
                continue
            }
            fehlerInFolge = 0
            if (n < 12) continue
            val magic = (puf[0].toInt() and 0xFF) or ((puf[1].toInt() and 0xFF) shl 8)
            if (magic != 0xBBAA) continue
            val laenge = (puf[3].toInt() and 0xFF) or ((puf[4].toInt() and 0xFF) shl 8)
            if (5 + laenge > n || laenge < 7) continue
            val fid = puf[5].toInt() and 0xFF
            val flags = puf[7].toInt() and 0xFF

            val knopf = (flags and 0x02) != 0
            if (knopf && !knopfVorher) beiKnopf()
            knopfVorher = knopf

            if (bildDaten.size() > 0 && fid != bildId) {
                val jpeg = bildDaten.toByteArray()
                bildDaten.reset()
                bilder++
                // erstes Bild nach dem Start ist unvollständig -> überspringen
                if (bilder > 1) {
                    if (istVollstaendig(jpeg)) {
                        fach.clear(); fach.offer(jpeg)
                    } else {
                        kaputt++
                        if (kaputt == 1 || kaputt % 50 == 0)
                            Diagnose.log("Supercamera: $kaputt unvollständige Bilder verworfen (von $bilder)")
                    }
                }
            }
            if (bildDaten.size() == 0) bildId = fid
            bildDaten.write(puf, 12, 5 + laenge - 12)
        }
    }

    /** JPEG beginnt mit FF D8 und endet (ggf. mit etwas Füllung) mit FF D9 */
    private fun istVollstaendig(j: ByteArray): Boolean {
        if (j.size < 100) return false
        if ((j[0].toInt() and 0xFF) != 0xFF || (j[1].toInt() and 0xFF) != 0xD8) return false
        for (i in j.size - 2 downTo maxOf(0, j.size - 64))
            if ((j[i].toInt() and 0xFF) == 0xFF && (j[i + 1].toInt() and 0xFF) == 0xD9) return true
        return false
    }

    private fun aufraeumen() {
        laeuft = false
        verbindung?.let { v ->
            beansprucht.forEach { runCatching { v.releaseInterface(it) } }
            runCatching { v.close() }
        }
        beansprucht.clear()
        verbindung = null
    }
}
