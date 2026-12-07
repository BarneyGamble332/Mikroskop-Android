package de.bernhard.trichom

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * „PC-Abgleich“: solange dieser Bildschirm offen ist, kann ein gekoppelter PC (TrichomScope für Linux)
 * per „Abgleichen“ alle Daten verschlüsselt abholen. Beim Verlassen wird der Server beendet.
 */
class PcAbgleichActivity : AppCompatActivity() {

    private var server: PcAbgleich.Server? = null
    private var nsd: NsdManager? = null
    private var anmeldung: NsdManager.RegistrationListener? = null
    private lateinit var status: TextView
    private lateinit var protokoll: TextView
    private lateinit var pcBox: LinearLayout
    private val fmt = SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY)
    private val uhr = SimpleDateFormat("HH:mm:ss", Locale.GERMANY)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val text = ContextCompat.getColor(this, R.color.text)
        val text2 = ContextCompat.getColor(this, R.color.text2)
        val inhalt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        inhalt.addView(TextView(this).apply {
            this.text = "💻 PC-Abgleich"; textSize = 20f; setTextColor(ContextCompat.getColor(this@PcAbgleichActivity, R.color.akzent))
        })
        status = TextView(this).apply { textSize = 15f; setTextColor(text); setPadding(0, pad / 2, 0, pad / 2) }
        inhalt.addView(status)
        inhalt.addView(TextView(this).apply {
            this.text = "Solange dieser Bildschirm offen ist, kann TrichomScope auf dem PC (Linux) mit „Abgleichen“ alle Pflanzen, " +
                "Messungen, Bilder und Growroom-Daten abholen. Die Verbindung ist verschlüsselt (TLS), nur gekoppelte PCs haben Zugriff, " +
                "am PC bearbeitete Kreise werden nur übernommen, wenn du es hier bestätigst.\n\n" +
                "Erstes Mal: am PC „Koppeln“ wählen. Dann erscheint hier und am PC ein 6-stelliger Code – nur bestätigen, wenn beide gleich sind."
            textSize = 13f; setTextColor(text2)
        })
        inhalt.addView(TextView(this).apply {
            this.text = "Gekoppelte PCs"; textSize = 16f; setTextColor(text); setPadding(0, pad, 0, pad / 3)
        })
        pcBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inhalt.addView(pcBox)
        rueckgaengig = Button(this).apply {
            setOnClickListener {
                AlertDialog.Builder(this@PcAbgleichActivity).setTitle("Rückgängig?")
                    .setMessage("Die zuletzt vom PC übernommenen Änderungen werden zurückgenommen (die vorherige Fassung wird wiederhergestellt).")
                    .setPositiveButton("Rückgängig") { _, _ ->
                        isEnabled = false
                        Thread {
                            val n = runCatching { PcUebernahme.rueckgaengig(this@PcAbgleichActivity) }.getOrDefault(0)
                            runOnUiThread { log("$n Änderungen zurückgenommen"); zeigeRueckgaengig() }
                        }.start()
                    }.setNegativeButton("Abbrechen", null).show()
            }
        }
        inhalt.addView(rueckgaengig, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad })
        protokoll = TextView(this).apply { textSize = 12f; setTextColor(text2); setPadding(0, pad, 0, 0) }
        inhalt.addView(protokoll)
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(inhalt) })
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        zeigePcs()
        zeigeRueckgaengig()
    }

    private lateinit var rueckgaengig: Button
    @Volatile private var dialog: AlertDialog? = null

    private fun zeigeRueckgaengig() {
        val l = PcUebernahme.letzteUebernahme(this)
        rueckgaengig.visibility = if (l == null) android.view.View.GONE else android.view.View.VISIBLE
        rueckgaengig.isEnabled = true
        if (l != null) rueckgaengig.text = "↶ Letzte PC-Übernahme rückgängig (${l.first} Bilder, ${fmt.format(Date(l.second))})"
    }

    /** Änderungen vom PC: Liste zeigen und auf Entscheidung warten (im Server-Thread) */
    private fun entscheide(pc: String, zeilen: List<String>, konflikte: Int): Int {
        val wahl = java.util.concurrent.atomic.AtomicInteger(0)
        val fertig = CountDownLatch(1)
        runOnUiThread {
            val text = "„$pc“ möchte ${zeilen.size} bearbeitete Bilder übernehmen:\n\n" + zeilen.joinToString("\n") { "• $it" } +
                (if (konflikte > 0) "\n\n⚠ $konflikte davon wurden inzwischen auch am Handy geändert." else "") +
                "\n\nDie bisherige Fassung wird gesichert und kann rückgängig gemacht werden."
            val b = AlertDialog.Builder(this).setTitle("Änderungen vom PC übernehmen?").setMessage(text)
                .setNegativeButton("Ablehnen") { _, _ -> fertig.countDown() }
                .setOnCancelListener { fertig.countDown() }
            if (konflikte > 0) {
                b.setPositiveButton("Ohne Konflikte") { _, _ -> wahl.set(1); fertig.countDown() }
                b.setNeutralButton("Alle (PC gewinnt)") { _, _ -> wahl.set(2); fertig.countDown() }
            } else b.setPositiveButton("Übernehmen") { _, _ -> wahl.set(2); fertig.countDown() }
            dialog = b.show()
        }
        if (!fertig.await(120, TimeUnit.SECONDS)) {
            runOnUiThread { runCatching { dialog?.dismiss() } }
            return -1   // keine Antwort: Änderungen bleiben am PC
        }
        return wahl.get()
    }

    override fun onStart() {
        super.onStart()
        val s = PcAbgleich.Server(this, frage = { name, code -> frage(name, code) },
            entscheide = { pc, zeilen, konflikte -> entscheide(pc, zeilen, konflikte) },
            melde = { m -> runOnUiThread { log(m); zeigePcs(); zeigeRueckgaengig() } })
        val ok = runCatching { s.starte() }
        if (ok.isFailure) { status.text = "⚠ Server konnte nicht starten: ${ok.exceptionOrNull()?.message}"; return }
        server = s
        anmelden()
        status.text = "● Bereit – jetzt am PC „Abgleichen“ drücken\nAdresse: ${adresse()}\nFingerabdruck: ${PcAbgleich.fingerabdruck(this)}"
    }

    override fun onStop() {
        server?.stoppe(); server = null
        runCatching { anmeldung?.let { nsd?.unregisterService(it) } }; anmeldung = null
        super.onStop()
    }

    private fun log(m: String) { protokoll.text = "${uhr.format(Date())}  $m\n" + protokoll.text }

    /** Kopplungsanfrage: Dialog zeigen und (im Server-Thread) auf die Antwort warten */
    private fun frage(name: String, code: String): Boolean {
        val antwort = AtomicBoolean(false)
        val fertig = CountDownLatch(1)
        runOnUiThread {
            AlertDialog.Builder(this).setTitle("PC koppeln?")
                .setMessage("„$name“ möchte sich koppeln.\n\nCode:  ${code.substring(0, 3)} ${code.substring(3)}\n\n" +
                    "Nur bestätigen, wenn am PC genau derselbe Code angezeigt wird.")
                .setPositiveButton("Code stimmt – koppeln") { _, _ -> antwort.set(true); fertig.countDown() }
                .setNegativeButton("Ablehnen") { _, _ -> fertig.countDown() }
                .setOnCancelListener { fertig.countDown() }
                .show()
        }
        fertig.await(90, TimeUnit.SECONDS)
        return antwort.get()
    }

    private fun zeigePcs() {
        pcBox.removeAllViews()
        val l = PcAbgleich.pcs(this)
        if (l.isEmpty()) pcBox.addView(TextView(this).apply {
            text = "Noch keiner."; setTextColor(ContextCompat.getColor(this@PcAbgleichActivity, R.color.text2))
        })
        for (pc in l) {
            val zeile = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            zeile.addView(TextView(this).apply {
                text = "💻 ${pc.name}\n   gekoppelt ${fmt.format(Date(pc.zeit))}" + (if (pc.zuletzt > 0) " · zuletzt ${fmt.format(Date(pc.zuletzt))}" else "")
                setTextColor(ContextCompat.getColor(this@PcAbgleichActivity, R.color.text))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            zeile.addView(Button(this).apply {
                text = "Entfernen"
                setOnClickListener {
                    AlertDialog.Builder(this@PcAbgleichActivity).setMessage("„${pc.name}“ entfernen? Der PC hat danach keinen Zugriff mehr.")
                        .setPositiveButton("Entfernen") { _, _ -> PcAbgleich.entferne(this@PcAbgleichActivity, pc.tokenHash); zeigePcs() }
                        .setNegativeButton("Abbrechen", null).show()
                }
            })
            pcBox.addView(zeile, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun adresse(): String {
        val ip = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .sortedByDescending { it.name.startsWith("wlan") }
                .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address }?.hostAddress
        }.getOrNull()
        return if (ip == null) "kein WLAN" else "$ip:${PcAbgleich.PORT}"
    }

    private fun anmelden() {
        val n = getSystemService(Context.NSD_SERVICE) as NsdManager
        nsd = n
        val info = NsdServiceInfo().apply {
            serviceName = "TrichomScope ${android.os.Build.MODEL}"
            serviceType = PcAbgleich.TYP
            port = PcAbgleich.PORT
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        anmeldung = l
        runCatching { n.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
    }
}
