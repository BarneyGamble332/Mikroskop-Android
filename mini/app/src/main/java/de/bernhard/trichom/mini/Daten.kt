package de.bernhard.trichom.mini

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONArray
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Einstellungen der Mini-App */
object MiniEinstellungen {
    private const val NAME = "mini"
    const val PORT = 8765

    /** Fotozeiten als "HH:mm", sortiert */
    fun fotozeiten(ctx: Context): List<String> {
        val s = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("fotozeiten", null)
            ?: return listOf("08:00", "20:00")
        return runCatching { JSONArray(s).let { a -> (0 until a.length()).map { a.getString(it) } } }
            .getOrDefault(listOf("08:00", "20:00")).sorted()
    }

    fun setzeFotozeiten(ctx: Context, l: List<String>) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString("fotozeiten", JSONArray(l.distinct().sorted()).toString()).apply()

    /** Temperatur-Messabstand in Minuten */
    fun tempIntervall(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getInt("tempIntervall", 10)
    fun setzeTempIntervall(ctx: Context, m: Int) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putInt("tempIntervall", m).apply()

    /** zusätzliche Drehung der Fotos (0/90/180/270), je nachdem wie das Handy steht */
    fun drehung(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getInt("drehung", 0)
    fun setzeDrehung(ctx: Context, g: Int) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putInt("drehung", g).apply()

    /** gewähltes Govee-Thermometer (Bluetooth-Adresse), leer = nächstes Gerät */
    fun sensor(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("sensor", "") ?: ""
    fun setzeSensor(ctx: Context, a: String) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("sensor", a).apply()

    fun aktiv(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getBoolean("aktiv", false)
    fun setzeAktiv(ctx: Context, an: Boolean) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putBoolean("aktiv", an).apply()

    /** zuletzt ausgelöste Fotozeit, z. B. "2026-12-06 08:00" – verhindert Doppelfotos */
    fun letzteAusloesung(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("letzte", "") ?: ""
    fun setzeLetzteAusloesung(ctx: Context, s: String) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("letzte", s).apply()
}

/** ein Messwert: quelle "akku" (Akkutemperatur) oder "govee" (Raumthermometer, mit Luftfeuchte) */
data class Wert(val zeit: Long, val temp: Float, val quelle: String, val feuchte: Float? = null)

/** Fotos und Temperaturen in den App-Dateien */
object MiniSpeicher {
    private val namensFmt = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.GERMANY)

    fun fotoOrdner(ctx: Context) = File(ctx.filesDir, "fotos").apply { mkdirs() }
    fun vorschauOrdner(ctx: Context) = File(ctx.filesDir, "vorschau").apply { mkdirs() }
    private fun tempDatei(ctx: Context) = File(ctx.filesDir, "temperatur.csv")

    fun neuerFotoName(zeit: Long = System.currentTimeMillis()) = "Growroom_${namensFmt.format(Date(zeit))}.jpg"

    /** Zeit aus dem Dateinamen */
    fun zeitVon(name: String): Long =
        runCatching { namensFmt.parse(name.removePrefix("Growroom_").removeSuffix(".jpg"))!!.time }.getOrDefault(0L)

    fun fotos(ctx: Context): List<File> =
        fotoOrdner(ctx).listFiles { f -> f.name.endsWith(".jpg") }?.sortedBy { it.name } ?: emptyList()

    /** Akkutemperatur in °C (das A6+ hat keinen Raumtemperatur-Sensor) */
    fun akkuTemperatur(ctx: Context): Float? {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (t == Int.MIN_VALUE) null else t / 10f
    }

    fun akkuProzent(ctx: Context): Int {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val s = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (l < 0) -1 else l * 100 / s
    }

    fun laedt(ctx: Context): Boolean {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        return i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    /** Messwert anhängen: zeit;temp;quelle[;feuchte] */
    @Synchronized
    fun merkeTemperatur(ctx: Context, zeit: Long, temp: Float, quelle: String = "akku", feuchte: Float? = null) {
        val f = feuchte?.let { ";" + "%.1f".format(Locale.US, it) } ?: ""
        tempDatei(ctx).appendText("$zeit;${"%.1f".format(Locale.US, temp)};$quelle$f\n")
    }

    @Synchronized
    fun temperaturen(ctx: Context, seit: Long = 0L): List<Wert> {
        val f = tempDatei(ctx)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { z ->
            val t = z.split(";")
            if (t.size < 2) null else runCatching {
                Wert(t[0].toLong(), t[1].toFloat(), t.getOrElse(2) { "akku" }, t.getOrNull(3)?.toFloatOrNull())
            }.getOrNull()
        }.filter { it.zeit > seit }
    }

    fun letzteTemperatur(ctx: Context) = temperaturen(ctx).lastOrNull { it.quelle == "akku" }
    fun letzterRaumwert(ctx: Context) = temperaturen(ctx).lastOrNull { it.quelle == "govee" }
}
