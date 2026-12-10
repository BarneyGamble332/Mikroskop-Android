package de.bernhard.trichom.mini

import android.Manifest
import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bedienoberfläche des Überwachungs-Handys (Galaxy A6+) */
class MainActivity : AppCompatActivity() {

    private val h = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var startKnopf: Button
    private lateinit var letztesBild: ImageView
    private lateinit var bildText: TextView
    private lateinit var zeitenBox: LinearLayout
    private val fmt = SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY)

    private val rechte = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.CAMERA] == true) starten()
        else status.text = "Ohne Kamera-Berechtigung keine Fotos."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val text = ContextCompat.getColor(this, R.color.text)
        val text2 = ContextCompat.getColor(this, R.color.text2)
        val akzent = ContextCompat.getColor(this, R.color.akzent)
        val inhalt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        inhalt.addView(TextView(this).apply { this.text = "TrichomScope Mini"; textSize = 22f; setTextColor(akzent) })
        inhalt.addView(TextView(this).apply { this.text = "Überwachung des Growrooms – Fotos und Temperatur"; textSize = 14f; setTextColor(text2) })

        status = TextView(this).apply { textSize = 15f; setTextColor(text); setPadding(0, pad, 0, pad / 2) }
        inhalt.addView(status)
        startKnopf = Button(this).apply { textSize = 17f; setOnClickListener { schalte() } }
        inhalt.addView(startKnopf, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        inhalt.addView(Button(this).apply {
            this.text = "📷 Jetzt Testfoto"
            setOnClickListener {
                if (!UeberwachungsDienst.laeuft) starten()
                UeberwachungsDienst.jetztFoto(this@MainActivity)
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        letztesBild = ImageView(this).apply { adjustViewBounds = true; setBackgroundColor(0xFF000000.toInt()) }
        inhalt.addView(letztesBild, LinearLayout.LayoutParams(MATCH_PARENT, (220 * d).toInt()).apply { topMargin = pad / 2 })
        bildText = TextView(this).apply { textSize = 13f; setTextColor(text2) }
        inhalt.addView(bildText)

        // Verlauf Temperatur / Luftfeuchte
        inhalt.addView(TextView(this).apply { this.text = "Verlauf"; textSize = 17f; setTextColor(text); setPadding(0, pad, 0, 0) })
        val zeitraum = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val knoepfe = listOf(1 to "24 h", 7 to "7 Tage", 30 to "30 Tage").map { (t, n) ->
            Button(this).apply {
                this.text = n
                setOnClickListener { verlaufTage = t; zeigeVerlauf() }
                zeitraum.addView(this, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            } to t
        }
        verlaufKnoepfe = knoepfe
        inhalt.addView(zeitraum)
        verlauf = VerlaufDiagramm(this)
        inhalt.addView(verlauf, LinearLayout.LayoutParams(MATCH_PARENT, (200 * d).toInt()))
        verlaufText = TextView(this).apply { textSize = 13f; setTextColor(text2) }
        inhalt.addView(verlaufText)

        // Fotozeiten
        inhalt.addView(TextView(this).apply { this.text = "Fotozeiten"; textSize = 17f; setTextColor(text); setPadding(0, pad, 0, 0) })
        inhalt.addView(TextView(this).apply {
            this.text = "Zu diesen Uhrzeiten wird jeden Tag ein Foto gemacht. Das Licht muss dann an sein."
            textSize = 13f; setTextColor(text2)
        })
        zeitenBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inhalt.addView(zeitenBox)
        inhalt.addView(Button(this).apply {
            this.text = "＋ Zeit hinzufügen"
            setOnClickListener {
                TimePickerDialog(this@MainActivity, { _, std, min ->
                    MiniEinstellungen.setzeFotozeiten(this@MainActivity,
                        MiniEinstellungen.fotozeiten(this@MainActivity) + "%02d:%02d".format(std, min))
                    zeigeZeiten()
                }, 12, 0, true).show()
            }
        })

        // Temperatur-Intervall
        inhalt.addView(Button(this).apply {
            fun beschrift() { this.text = "🌡 Temperatur alle ${MiniEinstellungen.tempIntervall(this@MainActivity)} Minuten" }
            beschrift()
            setOnClickListener {
                val werte = arrayOf(5, 10, 15, 30, 60)
                AlertDialog.Builder(this@MainActivity).setTitle("Temperatur messen alle …")
                    .setItems(werte.map { "$it Minuten" }.toTypedArray()) { _, i ->
                        MiniEinstellungen.setzeTempIntervall(this@MainActivity, werte[i]); beschrift()
                    }.show()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad })

        // Raumthermometer
        inhalt.addView(Button(this).apply {
            this.text = "🌡 Govee-Thermometer suchen / wählen"
            setOnClickListener { thermometerWaehlen() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Drehung
        inhalt.addView(Button(this).apply {
            fun beschrift() { this.text = "↻ Fotos zusätzlich drehen: ${MiniEinstellungen.drehung(this@MainActivity)}°" }
            beschrift()
            setOnClickListener {
                val werte = arrayOf(0, 90, 180, 270)
                AlertDialog.Builder(this@MainActivity).setTitle("Fotos drehen um …")
                    .setItems(werte.map { "$it°" }.toTypedArray()) { _, i ->
                        MiniEinstellungen.setzeDrehung(this@MainActivity, werte[i]); beschrift()
                    }.show()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Dauerbetrieb
        inhalt.addView(TextView(this).apply {
            this.text = "Für den Dauerbetrieb:\n" +
                "• Handy am Ladekabel lassen und im WLAN.\n" +
                "• Akku-Optimierung für diese App ausschalten (Knopf unten).\n" +
                "• Samsung: Einstellungen → Akku → Hintergrund-Nutzungsgrenzen → „Nie in Standby“ → TrichomScope Mini hinzufügen.\n" +
                "• Die Hauptapp findet dieses Handy im WLAN automatisch (Reiter „Überwachung“)."
            textSize = 13f; setTextColor(text2); setPadding(0, pad, 0, 0)
        })
        inhalt.addView(Button(this).apply {
            this.text = "Akku-Optimierung ausschalten"
            setOnClickListener { akkuOptimierung() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(inhalt) })
        zeigeZeiten()
    }

    override fun onResume() { super.onResume(); h.post(aktualisieren) }
    override fun onPause() { super.onPause(); h.removeCallbacks(aktualisieren) }

    private val aktualisieren = object : Runnable {
        override fun run() { zeigeStatus(); h.postDelayed(this, 4000) }
    }

    private lateinit var verlauf: VerlaufDiagramm
    private lateinit var verlaufText: TextView
    private var verlaufKnoepfe: List<Pair<Button, Int>> = emptyList()
    private var verlaufTage = 1
    private var verlaufGelesen = 0L

    private fun zeigeVerlauf() {
        verlaufGelesen = System.currentTimeMillis()
        val alle = MiniSpeicher.temperaturen(this, System.currentTimeMillis() - 31 * 86_400_000L)
        verlauf.zeige(alle, verlaufTage)
        verlaufKnoepfe.forEach { (b, t) -> b.alpha = if (t == verlaufTage) 1f else 0.5f }
        val start = System.currentTimeMillis() - verlaufTage * 86_400_000L
        val raum = alle.filter { it.zeit >= start && it.quelle == "govee" }
        val basis = raum.ifEmpty { alle.filter { it.zeit >= start } }
        verlaufText.text = if (basis.isEmpty()) "" else buildString {
            append("Orange = Temperatur" + (if (raum.isEmpty()) " (Akku)" else "") + ", blau = Luftfeuchte\n")
            append("Zeitraum: %.1f–%.1f °C".format(basis.minOf { it.temp }, basis.maxOf { it.temp }))
            val f = basis.mapNotNull { it.feuchte }
            if (f.isNotEmpty()) append(" · %.0f–%.0f %%".format(f.min(), f.max()))
            append(" · ${basis.size} Messwerte")
        }
    }

    private fun zeigeStatus() {
        // Verlauf höchstens jede Minute neu einlesen (die Datei kann groß werden)
        if (::verlauf.isInitialized && System.currentTimeMillis() - verlaufGelesen > 60_000) zeigeVerlauf()
        val l = UeberwachungsDienst.laeuft
        val t = MiniSpeicher.letzteTemperatur(this)
        status.text = buildString {
            append(if (l) "● Überwachung läuft" else "○ Überwachung gestoppt")
            if (l) append(" – ${UeberwachungsDienst.zustand}")
            append("\nWLAN-Adresse: ${MiniNetz.adresse(this@MainActivity)}")
            append("\nAkku: ${MiniSpeicher.akkuProzent(this@MainActivity)} %" + if (MiniSpeicher.laedt(this@MainActivity)) " (lädt)" else " ⚠ nicht am Ladekabel")
            val r = MiniSpeicher.letzterRaumwert(this@MainActivity)
            append("\nRaum (Govee): " + (r?.let { "%.1f °C · %.0f %% um %s".format(it.temp, it.feuchte ?: 0f, fmt.format(Date(it.zeit))) } ?: "–"))
            if (l) append(" (${UeberwachungsDienst.raumZustand})")
            append("\nTemperatur (Akku): " + (t?.let { "%.1f °C um %s".format(it.temp, fmt.format(Date(it.zeit))) } ?: "–"))
            append("\nFotos gespeichert: ${MiniSpeicher.fotos(this@MainActivity).size}")
        }
        startKnopf.text = if (l) "■ Überwachung stoppen" else "▶ Überwachung starten"
        startKnopf.backgroundTintList = android.content.res.ColorStateList.valueOf(if (l) 0xFF5D4037.toInt() else 0xFF8BC34A.toInt())
        startKnopf.setTextColor(if (l) 0xFFFFFFFF.toInt() else 0xFF0F1410.toInt())
        val letzte = MiniSpeicher.fotos(this).lastOrNull()
        if (letzte != null && bildText.tag != letzte.name) {
            bildText.tag = letzte.name
            val v = File(MiniSpeicher.vorschauOrdner(this), letzte.name).takeIf { it.exists() } ?: Kamera.erzeugeVorschau(this, letzte)
            BitmapFactory.decodeFile(v.absolutePath)?.let { letztesBild.setImageBitmap(it) }
            bildText.text = "Letztes Foto: ${fmt.format(Date(MiniSpeicher.zeitVon(letzte.name)))}"
        }
        // Bildschirm darf aus – der Dienst arbeitet trotzdem
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun zeigeZeiten() {
        zeitenBox.removeAllViews()
        val d = resources.displayMetrics.density
        for (z in MiniEinstellungen.fotozeiten(this)) {
            val zeile = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            zeile.addView(TextView(this).apply {
                text = "📷 $z Uhr"; textSize = 17f; setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            zeile.addView(Button(this).apply {
                text = "✕"
                setOnClickListener {
                    MiniEinstellungen.setzeFotozeiten(this@MainActivity, MiniEinstellungen.fotozeiten(this@MainActivity) - z)
                    zeigeZeiten()
                }
            }, LinearLayout.LayoutParams((56 * d).toInt(), WRAP_CONTENT))
            zeitenBox.addView(zeile)
        }
        if (MiniEinstellungen.fotozeiten(this).isEmpty()) zeitenBox.addView(TextView(this).apply {
            text = "Keine Fotozeiten – es werden nur Temperaturen aufgezeichnet."
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text2))
        })
    }

    private val btRechte = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (Govee.rechteFehlen(this).isEmpty()) thermometerWaehlen()
        else status.text = "Ohne Standort-/Bluetooth-Berechtigung kann Android keine Thermometer finden."
    }

    /** nach Govee-Geräten suchen und eines auswählen */
    private fun thermometerWaehlen() {
        val fehlt = Govee.rechteFehlen(this)
        if (fehlt.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle("Berechtigung")
                .setMessage("Android verlangt für die Bluetooth-Suche die Standort-Berechtigung. Der Standort selbst wird nicht verwendet.\n\n" +
                    "Wichtig: Standort (GPS) und Bluetooth am Handy müssen eingeschaltet sein.")
                .setPositiveButton("Weiter") { _, _ -> btRechte.launch(fehlt.toTypedArray()) }
                .setNegativeButton("Abbrechen", null).show()
            return
        }
        if (!Govee.bluetoothAn(this)) {
            AlertDialog.Builder(this).setMessage("Bitte zuerst Bluetooth einschalten.").setPositiveButton("OK", null).show(); return
        }
        val warte = AlertDialog.Builder(this).setTitle("Suche Thermometer …")
            .setMessage("Bis zu 25 Sekunden. Das Thermometer muss in der Nähe sein.").setCancelable(false).show()
        Govee.gesehen.clear()
        val vorher = MiniEinstellungen.sensor(this)
        MiniEinstellungen.setzeSensor(this, "")
        Govee.messe(this) { _ ->
            MiniEinstellungen.setzeSensor(this, vorher)
            warte.dismiss()
            val liste = Govee.gesehen.values.sortedByDescending { it.rssi }
            if (liste.isEmpty()) {
                AlertDialog.Builder(this).setTitle("Nichts gefunden")
                    .setMessage("Kein Govee-Thermometer empfangen.\n\n• Standort (GPS) am Handy einschalten – ohne liefert Android 10 keine Bluetooth-Ergebnisse.\n• Batterien im Thermometer prüfen.\n• Näher ans Handy legen.")
                    .setPositiveButton("OK", null).show()
                return@messe
            }
            val texte = liste.map { m ->
                (if (m.adresse.equals(vorher, true)) "✓ " else "") +
                    "${m.name.ifBlank { "Govee" }}  ${"%.1f".format(m.temp)} °C · ${"%.0f".format(m.feuchte)} %  (Akku ${m.akku} %, Signal ${m.rssi})"
            }.toTypedArray() + "Immer das nächste Gerät verwenden"
            AlertDialog.Builder(this).setTitle("Thermometer wählen")
                .setItems(texte) { _, i ->
                    MiniEinstellungen.setzeSensor(this, liste.getOrNull(i)?.adresse ?: "")
                    liste.getOrNull(i)?.let { MiniSpeicher.merkeTemperatur(this, System.currentTimeMillis(), it.temp, "govee", it.feuchte) }
                    zeigeStatus()
                }.show()
        }
    }

    private fun schalte() {
        if (UeberwachungsDienst.laeuft) {
            MiniEinstellungen.setzeAktiv(this, false)
            UeberwachungsDienst.stoppe(this)
            h.postDelayed({ zeigeStatus() }, 500)
        } else starten()
    }

    private fun starten() {
        val fehlt = listOfNotNull(
            Manifest.permission.CAMERA.takeIf { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED },
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS
                .takeIf { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED } else null,
        )
        if (fehlt.isNotEmpty()) { rechte.launch(fehlt.toTypedArray()); return }
        UeberwachungsDienst.starte(this)
        h.postDelayed({ zeigeStatus() }, 800)
    }

    @SuppressLint("BatteryLife")
    private fun akkuOptimierung() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            AlertDialog.Builder(this).setMessage("Die Akku-Optimierung ist für diese App bereits ausgeschaltet.").setPositiveButton("OK", null).show()
            return
        }
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName")))
        }.onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}
