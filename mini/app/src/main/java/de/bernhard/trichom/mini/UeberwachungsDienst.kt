package de.bernhard.trichom.mini

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Läuft dauerhaft (am Ladekabel): Fotos zu den eingestellten Zeiten, Temperatur im Intervall,
 * WLAN-Server für die Hauptapp und Anmeldung im Netz (NSD), damit die Hauptapp das Gerät findet.
 */
class UeberwachungsDienst : Service() {

    companion object {
        private const val KANAL = "ueberwachung"
        private const val NOTIZ_ID = 1
        const val AKTION_FOTO = "foto"

        /** zuletzt gemeldeter Zustand für die Bedienoberfläche */
        @Volatile var zustand: String = "gestoppt"
        @Volatile var laeuft = false
        @Volatile var raumZustand: String = "–"

        fun starte(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, UeberwachungsDienst::class.java))
        fun stoppe(ctx: Context) = ctx.stopService(Intent(ctx, UeberwachungsDienst::class.java))
        fun jetztFoto(ctx: Context) = ContextCompat.startForegroundService(ctx,
            Intent(ctx, UeberwachungsDienst::class.java).setAction(AKTION_FOTO))
    }

    private lateinit var thread: HandlerThread
    private lateinit var h: Handler
    private var wach: PowerManager.WakeLock? = null
    private var server: Server? = null
    private var nsd: NsdManager? = null
    private var nsdAnmeldung: NsdManager.RegistrationListener? = null
    @Volatile private var fotoLaeuft = false
    private var letzteTemp = 0L
    private val minutenFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.GERMANY)
    private val uhrFmt = SimpleDateFormat("HH:mm", Locale.GERMANY)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("dienst").apply { start() }
        h = Handler(thread.looper)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(KANAL, "Überwachung", NotificationManager.IMPORTANCE_LOW))
        val notiz = notiz("Startet …")
        if (Build.VERSION.SDK_INT >= 30) {
            var typ = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (Govee.rechteFehlen(this).isEmpty()) typ = typ or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            startForeground(NOTIZ_ID, notiz, typ)
        } else startForeground(NOTIZ_ID, notiz)

        wach = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TrichomMini:dienst").apply { setReferenceCounted(false); acquire() }

        server = Server(MiniEinstellungen.PORT,
            info = { info() },
            fotos = { MiniSpeicher.fotos(this) },
            vorschau = { name ->
                val f = File(MiniSpeicher.vorschauOrdner(this), name)
                if (f.exists()) f else MiniSpeicher.fotos(this).firstOrNull { it.name == name }?.let { Kamera.erzeugeVorschau(this, it) }
            },
            temperaturen = { seit -> MiniSpeicher.temperaturen(this, seit) },
            jetztFoto = { h.post { foto("auf Anfrage") } },
            zeitVon = { MiniSpeicher.zeitVon(it) },
            loeschen = { name ->
                val f = MiniSpeicher.fotos(this).firstOrNull { it.name == name }
                File(MiniSpeicher.vorschauOrdner(this), name).delete()
                f?.delete() ?: false
            },
        ).also { it.starte() }
        meldeImNetzAn()

        laeuft = true
        MiniEinstellungen.setzeAktiv(this, true)
        h.post(schleife)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == AKTION_FOTO) h.post { foto("von Hand") }
        return START_STICKY
    }

    override fun onDestroy() {
        laeuft = false
        h.removeCallbacksAndMessages(null)
        server?.stoppe()
        runCatching { nsdAnmeldung?.let { nsd?.unregisterService(it) } }
        runCatching { wach?.release() }
        thread.quitSafely()
        zustand = "gestoppt"
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Ablauf (alle 20 s)
    private val schleife = object : Runnable {
        override fun run() {
            if (!laeuft) return
            val jetzt = System.currentTimeMillis()
            // Temperatur
            val intervall = MiniEinstellungen.tempIntervall(this@UeberwachungsDienst) * 60_000L
            if (jetzt - letzteTemp >= intervall) {
                letzteTemp = jetzt
                MiniSpeicher.akkuTemperatur(this@UeberwachungsDienst)?.let { MiniSpeicher.merkeTemperatur(this@UeberwachungsDienst, jetzt, it) }
                // Raumthermometer (Govee) per Bluetooth
                Govee.messe(this@UeberwachungsDienst) { m ->
                    raumZustand = when {
                        m != null -> { MiniSpeicher.merkeTemperatur(this@UeberwachungsDienst, m.zeit, m.temp, "govee", m.feuchte); "${m.name} empfangen" }
                        Govee.rechteFehlen(this@UeberwachungsDienst).isNotEmpty() -> "Bluetooth-Berechtigung fehlt"
                        !Govee.bluetoothAn(this@UeberwachungsDienst) -> "Bluetooth ist aus"
                        else -> "kein Thermometer empfangen"
                    }
                }
            }
            // Fotozeit erreicht? (innerhalb von 10 Minuten nachholen, falls verpasst)
            val heute = minutenFmt.format(Date(jetzt)).substring(0, 10)
            for (z in MiniEinstellungen.fotozeiten(this@UeberwachungsDienst)) {
                val schluessel = "$heute $z"
                val soll = runCatching { minutenFmt.parse(schluessel)!!.time }.getOrNull() ?: continue
                if (jetzt >= soll && jetzt - soll < 10 * 60_000L && MiniEinstellungen.letzteAusloesung(this@UeberwachungsDienst) < schluessel) {
                    MiniEinstellungen.setzeLetzteAusloesung(this@UeberwachungsDienst, schluessel)
                    foto("Fotozeit $z")
                }
            }
            aktualisiereNotiz()
            h.postDelayed(this, 20_000)
        }
    }

    private fun foto(grund: String) {
        if (fotoLaeuft) return
        fotoLaeuft = true
        zustand = "nimmt Foto auf ($grund) …"
        aktualisiereNotiz()
        Kamera.nimmFoto(this) { f, fehler ->
            fotoLaeuft = false
            zustand = if (f != null) "Foto ${uhrFmt.format(Date())} gespeichert" else "Foto fehlgeschlagen: $fehler"
            aktualisiereNotiz()
        }
    }

    // ---------------------------------------------------------------- Anzeige
    private fun naechsteFotozeit(): String {
        val jetzt = uhrFmt.format(Date())
        val z = MiniEinstellungen.fotozeiten(this)
        return z.firstOrNull { it > jetzt } ?: z.firstOrNull()?.let { "morgen $it" } ?: "–"
    }

    private fun aktualisiereNotiz() {
        val r = MiniSpeicher.letzterRaumwert(this)
        val t = if (r != null) "%.1f °C · %.0f %%".format(r.temp, r.feuchte ?: 0f)
            else MiniSpeicher.letzteTemperatur(this)?.temp?.let { "Akku %.1f °C".format(it) } ?: "–"
        val text = "$t · nächstes Foto ${naechsteFotozeit()} · ${MiniNetz.adresse(this)}"
        if (!fotoLaeuft && zustand.startsWith("gestoppt")) zustand = "läuft"
        getSystemService(NotificationManager::class.java).notify(NOTIZ_ID, notiz(text))
    }

    private fun notiz(text: String): Notification {
        val oeffnen = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, KANAL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("TrichomScope Mini überwacht")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(oeffnen)
            .build()
    }

    private fun info() = JSONObject().apply {
        put("name", "TrichomScope Mini")
        put("geraet", "${Build.MANUFACTURER} ${Build.MODEL}")
        put("version", runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull())
        put("zeit", System.currentTimeMillis())
        put("fotozeiten", JSONArray(MiniEinstellungen.fotozeiten(this@UeberwachungsDienst)))
        put("intervall", MiniEinstellungen.tempIntervall(this@UeberwachungsDienst))
        MiniSpeicher.letzteTemperatur(this@UeberwachungsDienst)?.let { put("temperatur", it.temp.toDouble()); put("temperaturZeit", it.zeit) }
        MiniSpeicher.letzterRaumwert(this@UeberwachungsDienst)?.let {
            put("raumTemperatur", it.temp.toDouble()); put("feuchte", (it.feuchte ?: 0f).toDouble()); put("raumZeit", it.zeit)
        }
        put("sensorZustand", raumZustand)
        put("akku", MiniSpeicher.akkuProzent(this@UeberwachungsDienst))
        put("laedt", MiniSpeicher.laedt(this@UeberwachungsDienst))
        put("fotos", MiniSpeicher.fotos(this@UeberwachungsDienst).size)
        put("zustand", zustand)
    }

    // ---------------------------------------------------------------- im WLAN auffindbar machen
    private fun meldeImNetzAn() {
        val n = getSystemService(Context.NSD_SERVICE) as NsdManager
        nsd = n
        val dienst = NsdServiceInfo().apply {
            serviceName = "TrichomScope Mini"
            serviceType = "_trichom._tcp."
            port = MiniEinstellungen.PORT
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        nsdAnmeldung = l
        runCatching { n.registerService(dienst, NsdManager.PROTOCOL_DNS_SD, l) }
    }
}
