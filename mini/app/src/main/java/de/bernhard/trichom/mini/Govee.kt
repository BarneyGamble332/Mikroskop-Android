package de.bernhard.trichom.mini

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Liest Govee-Thermo-Hygrometer (H5075, H5072, H5074, H5100/H5101/H5102/H5104, H5174/H5177, H5179 …)
 * passiv über Bluetooth: die Geräte senden Temperatur und Luftfeuchte offen in ihren BLE-Werbepaketen.
 * Keine Kopplung, kein Konto nötig.
 */
object Govee {
    data class Messung(val adresse: String, val name: String, val temp: Float, val feuchte: Float, val akku: Int, val rssi: Int, val zeit: Long)

    /** zuletzt empfangene Werte je Gerät (für die Geräteauswahl) */
    val gesehen = java.util.concurrent.ConcurrentHashMap<String, Messung>()

    fun rechteFehlen(ctx: Context): List<String> {
        val noetig = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.ACCESS_FINE_LOCATION)
            else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        return noetig.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
    }

    fun bluetoothAn(ctx: Context) = runCatching { (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled == true }.getOrDefault(false)

    /** Werbepaket auswerten; null, wenn es kein Govee-Thermometer ist */
    fun auswerten(r: ScanResult): Messung? {
        val rec = r.scanRecord ?: return null
        val name = rec.deviceName ?: r.device?.name ?: ""
        val jetzt = System.currentTimeMillis()
        fun aus3(b0: Int, b1: Int, b2: Int, akku: Int): Messung? {
            var v = (b0 and 0xff shl 16) or (b1 and 0xff shl 8) or (b2 and 0xff)
            val negativ = v and 0x800000 != 0
            v = v and 0x7fffff
            val t = (v / 1000) / 10f * (if (negativ) -1 else 1)
            val f = (v % 1000) / 10f
            if (t < -40 || t > 80 || f < 0 || f > 100) return null
            return Messung(r.device.address, name, t, f, akku and 0xff, r.rssi, jetzt)
        }
        // H5075, H5072, H5179 u. a.: Hersteller-ID 0xEC88, 6 Bytes
        rec.getManufacturerSpecificData(0xEC88)?.let { b ->
            if (b.size == 6) return aus3(b[1].toInt(), b[2].toInt(), b[3].toInt(), b[4].toInt())
            if (b.size == 7) {   // H5074: Temperatur/Feuchte als 16-Bit-Werte (Little Endian, /100)
                val t = ((b[2].toInt() shl 8) or (b[1].toInt() and 0xff)).toShort() / 100f
                val f = (((b[4].toInt() and 0xff) shl 8) or (b[3].toInt() and 0xff)) / 100f
                return Messung(r.device.address, name, t, f, b[5].toInt() and 0xff, r.rssi, jetzt)
            }
        }
        // H5100/H5101/H5102/H5104/H5174/H5177: Hersteller-ID 0x0001, Werte ab Byte 2
        if (name.startsWith("GVH5") || name.startsWith("Govee")) {
            rec.getManufacturerSpecificData(0x0001)?.let { b ->
                if (b.size >= 6) return aus3(b[2].toInt(), b[3].toInt(), b[4].toInt(), b[5].toInt())
            }
        }
        return null
    }

    /**
     * Sucht bis zu [dauerMs] nach Govee-Geräten. Ist ein Gerät gewählt, wird nur dessen Wert geliefert
     * (sonst das stärkste/nächste Gerät). Ergebnis im Haupt-Thread, null wenn nichts empfangen.
     */
    @SuppressLint("MissingPermission")
    fun messe(ctx: Context, dauerMs: Long = 25_000, fertig: (Messung?) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        if (rechteFehlen(ctx).isNotEmpty() || !bluetoothAn(ctx)) { main.post { fertig(null) }; return }
        val scanner = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner
            ?: run { main.post { fertig(null) }; return }
        val gewaehlt = MiniEinstellungen.sensor(ctx)
        var bestes: Messung? = null
        var beendet = false
        lateinit var cb: ScanCallback
        fun ende() {
            if (beendet) return
            beendet = true
            runCatching { scanner.stopScan(cb) }
            fertig(bestes)
        }
        cb = object : ScanCallback() {
            override fun onScanResult(typ: Int, r: ScanResult) {
                val m = auswerten(r) ?: return
                gesehen[m.adresse] = m
                if (gewaehlt.isNotBlank()) {
                    if (m.adresse.equals(gewaehlt, true)) { bestes = m; main.post { ende() } }
                } else if (bestes == null || m.rssi > bestes!!.rssi) bestes = m
            }
            override fun onScanFailed(code: Int) { main.post { ende() } }
        }
        val einst = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        // Wichtig: ohne Filter liefert Android bei ausgeschaltetem Bildschirm keine Ergebnisse
        val filter = if (gewaehlt.isNotBlank()) listOf(ScanFilter.Builder().setDeviceAddress(gewaehlt.uppercase()).build())
            else listOf(
                ScanFilter.Builder().setManufacturerData(0xEC88, ByteArray(0)).build(),
                ScanFilter.Builder().setManufacturerData(0x0001, ByteArray(0)).build(),
            )
        val ok = runCatching { scanner.startScan(filter, einst, cb) }.isSuccess
        if (!ok) { main.post { fertig(null) }; return }
        // ohne feste Auswahl einige Sekunden sammeln und das stärkste Signal nehmen
        main.postDelayed({ if (gewaehlt.isBlank() && bestes != null) ende() }, 8_000)
        main.postDelayed({ ende() }, dauerMs)
    }
}
