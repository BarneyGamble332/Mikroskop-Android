package de.bernhard.trichom

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Verbindung zum Überwachungs-Handy (TrichomScope Mini) im Heim-WLAN:
 * Suche per NSD ("_trichom._tcp"), Abgleich von Fotos (Vorschau + Original) und Temperaturen.
 */
object Growroom {
    private const val NAME = "growroom"
    const val TYP = "_trichom._tcp."

    data class Foto(val name: String, val zeit: Long, val groesse: Long, val gespeichert: String = "")
    /** quelle "akku" (Akku des Mini-Handys) oder "govee" (Raumthermometer mit Luftfeuchte) */
    data class Messwert(val zeit: Long, val temp: Float, val quelle: String, val feuchte: Float? = null)

    /** Luft-VPD in kPa (Dampfdruckdefizit) aus Temperatur und relativer Feuchte */
    fun vpd(temp: Float, feuchte: Float): Float {
        val svp = 0.6108 * Math.exp(17.27 * temp / (temp + 237.3))
        return (svp * (1 - feuchte / 100.0)).toFloat()
    }

    // ---------------------------------------------------------------- Adresse
    fun adresse(ctx: Context): String = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("adresse", "") ?: ""
    fun setzeAdresse(ctx: Context, a: String) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("adresse", a.trim()).apply()

    /** Pflanze, der die Fotos zugeordnet werden ("" = eigener Ordner "Growroom") */
    // ---- welche Pflanzen stehen (bzw. standen) im Raum – für die Zuordnung der Klimawerte
    /** bis = 0: steht noch im Raum */
    data class Belegung(val pflanze: String, val von: Long, val bis: Long = 0L)

    fun belegung(ctx: Context): List<Belegung> = runCatching {
        val a = org.json.JSONArray(ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("belegung", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Belegung(o.getString("p"), o.getLong("von"), o.optLong("bis")) } }
    }.getOrDefault(emptyList())

    private fun speichereBelegung(ctx: Context, l: List<Belegung>) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
        .putString("belegung", org.json.JSONArray(l.map { org.json.JSONObject().put("p", it.pflanze).put("von", it.von).put("bis", it.bis) }).toString())
        .apply()

    // ---- Trocknungsmodus: Zielwerte (60/60-Regel)
    val TROCKEN_TEMP_ZIEL = 16f..20f; val TROCKEN_TEMP_OK = 15f..22f
    val TROCKEN_FEUCHTE_ZIEL = 55f..62f; val TROCKEN_FEUCHTE_OK = 50f..65f

    data class TrocknungsBericht(
        val von: Long, val bis: Long, val laeuft: Boolean, val n: Int,
        val temp: Float, val tMin: Float, val tMax: Float,
        val feuchte: Float?, val fMin: Float?, val fMax: Float?,
    ) {
        val tage get() = (bis - von) / 86_400_000f
        fun json() = org.json.JSONObject().put("von", von).put("bis", bis).put("n", n)
            .put("temp", temp.toDouble()).put("tMin", tMin.toDouble()).put("tMax", tMax.toDouble()).apply {
                feuchte?.let { put("feuchte", it.toDouble()); put("fMin", fMin!!.toDouble()); put("fMax", fMax!!.toDouble()) }
            }.toString()

        companion object {
            fun aus(s: String): TrocknungsBericht? = runCatching {
                val o = org.json.JSONObject(s)
                TrocknungsBericht(o.getLong("von"), o.getLong("bis"), false, o.getInt("n"),
                    o.getDouble("temp").toFloat(), o.getDouble("tMin").toFloat(), o.getDouble("tMax").toFloat(),
                    if (o.has("feuchte")) o.getDouble("feuchte").toFloat() else null,
                    if (o.has("fMin")) o.getDouble("fMin").toFloat() else null,
                    if (o.has("fMax")) o.getDouble("fMax").toFloat() else null)
            }.getOrNull()
        }
    }

    /**
     * Trocknung einer Pflanze aus den Raumwerten (Govee): von Trocknungsbeginn bis Lagerung (oder bis jetzt),
     * nur Zeiten, in denen die Pflanze im Raum stand. null, wenn keine Messwerte vorliegen.
     */
    fun trocknungsBericht(ctx: Context, p: PflanzeInfo): TrocknungsBericht? {
        val zone = java.time.ZoneId.systemDefault()
        val von = (p.trocknung ?: return null).atStartOfDay(zone).toInstant().toEpochMilli()
        val bis = p.lagerung?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: System.currentTimeMillis()
        if (bis <= von) return null
        val w = raumTemperaturen(ctx).filter { it.quelle == "govee" && it.zeit in von..bis && standImRaum(ctx, p.name, it.zeit) }
        if (w.isEmpty()) return null
        val f = w.mapNotNull { it.feuchte }
        // tatsächlicher Beginn/Ende: erster/letzter Messwert, falls die Pflanze später in den Raum kam
        return TrocknungsBericht(von, bis, p.lagerung == null, w.size,
            w.map { it.temp }.average().toFloat(), w.minOf { it.temp }, w.maxOf { it.temp },
            if (f.isEmpty()) null else f.average().toFloat(), f.minOrNull(), f.maxOrNull())
    }

    // ---- Glastest: Govee mit Blüten im geschlossenen Glas → Wasseraktivität (aw ≈ rel. Feuchte / 100)
    data class Glastest(val pflanze: String, val von: Long, val bis: Long = 0L, val feuchte: Float? = null, val temp: Float? = null)

    fun glastests(ctx: Context): List<Glastest> = runCatching {
        val a = org.json.JSONArray(ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("glastests", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o ->
            Glastest(o.getString("p"), o.getLong("von"), o.optLong("bis"),
                if (o.has("f")) o.getDouble("f").toFloat() else null, if (o.has("t")) o.getDouble("t").toFloat() else null)
        } }
    }.getOrDefault(emptyList())

    private fun speichereGlastests(ctx: Context, l: List<Glastest>) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
        .putString("glastests", org.json.JSONArray(l.map { g ->
            org.json.JSONObject().put("p", g.pflanze).put("von", g.von).put("bis", g.bis).apply {
                g.feuchte?.let { put("f", it.toDouble()) }; g.temp?.let { put("t", it.toDouble()) }
            }
        }).toString()).apply()

    fun laufenderGlastest(ctx: Context) = glastests(ctx).firstOrNull { it.bis == 0L }

    fun starteGlastest(ctx: Context, pflanze: String) {
        speichereGlastests(ctx, glastests(ctx).filter { it.bis != 0L } + Glastest(pflanze, System.currentTimeMillis()))
    }

    /** beenden; speichern = Ergebnis behalten (sonst Test verwerfen, Zeitraum bleibt aber aus den Raumwerten ausgeklammert) */
    fun beendeGlastest(ctx: Context, speichern: Boolean): Glastest? {
        val t = laufenderGlastest(ctx) ?: return null
        val letzte = glasWerte(ctx, t).lastOrNull()
        val fertig = t.copy(bis = System.currentTimeMillis(), feuchte = if (speichern) letzte?.feuchte else null, temp = if (speichern) letzte?.temp else null)
        speichereGlastests(ctx, glastests(ctx).map { if (it.bis == 0L) fertig else it })
        return fertig
    }

    private fun imGlastest(tests: List<Glastest>, zeit: Long) = tests.any { zeit >= it.von && (it.bis == 0L || zeit <= it.bis) }

    /** Govee-Werte während eines Glastests */
    fun glasWerte(ctx: Context, t: Glastest): List<Messwert> {
        val bis = if (t.bis == 0L) Long.MAX_VALUE else t.bis
        return temperaturen(ctx).filter { it.quelle == "govee" && it.zeit in t.von..bis }
    }

    /** Raumwerte ohne die Zeiten, in denen das Govee im Glas lag */
    fun raumTemperaturen(ctx: Context): List<Messwert> {
        val tests = glastests(ctx)
        val alle = temperaturen(ctx)
        return if (tests.isEmpty()) alle else alle.filter { it.quelle != "govee" || !imGlastest(tests, it.zeit) }
    }

    /** eingependelt: mindestens 6 h im Glas und in den letzten 2 h weniger als 1 % Schwankung */
    data class GlasStand(val letzte: Messwert?, val stunden: Float, val spanne2h: Float?, val eingependelt: Boolean)

    fun glasStand(ctx: Context, t: Glastest): GlasStand {
        val w = glasWerte(ctx, t)
        val letzte = w.lastOrNull()
        val stunden = ((letzte?.zeit ?: System.currentTimeMillis()) - t.von) / 3_600_000f
        val zuletzt = letzte?.let { l -> w.filter { it.zeit >= l.zeit - 2 * 3_600_000L }.mapNotNull { it.feuchte } } ?: emptyList()
        val spanne = if (zuletzt.size >= 3) zuletzt.max() - zuletzt.min() else null
        return GlasStand(letzte, stunden, spanne, stunden >= 6f && spanne != null && spanne < 1f)
    }

    /** Bewertung der Glas-Feuchte: Text + Stufe (0 gut, 1 knapp, 2 außerhalb) */
    fun glasBewertung(f: Float): Pair<String, Int> = when {
        f > 65f -> "zu feucht – weiter trocknen (Schimmelgefahr über 65 %)" to 2
        f > 62f -> "fast fertig – noch 1–2 Tage trocknen" to 1
        f >= 55f -> "fertig – bereit zum Fermentieren im Glas" to 0
        f >= 50f -> "etwas zu trocken – mit 62-%-Feuchtepack nachfeuchten" to 1
        else -> "zu trocken – Terpene leiden, mit Feuchtepack nachfeuchten" to 2
    }

    /** Pflanzen im Raum, die heute in der Phase Trocknung sind */
    fun trocknend(ctx: Context): List<String> {
        val heute = java.time.LocalDate.now()
        val infos = Pflanzen.infos(ctx).associateBy { it.name }
        return imRaum(ctx).mapNotNull { b -> infos[b.pflanze]?.takeIf { it.phaseAm(heute)?.first == Phase.TROCKNUNG }?.name }
    }

    /** 0 = im Ziel, 1 = grenzwertig, 2 = außerhalb */
    fun bewertung(v: Float, ziel: ClosedFloatingPointRange<Float>, ok: ClosedFloatingPointRange<Float>) =
        when (v) { in ziel -> 0; in ok -> 1; else -> 2 }

    fun imRaum(ctx: Context): List<Belegung> = belegung(ctx).filter { it.bis == 0L }

    /** stand die Pflanze zu diesem Zeitpunkt im Raum? */
    fun standImRaum(ctx: Context, pflanze: String, zeit: Long) =
        belegung(ctx).any { it.pflanze == pflanze && zeit >= it.von && (it.bis == 0L || zeit <= it.bis) }

    /** neue Belegung setzen: entfernte Pflanzen ab jetzt raus, neue ab [seit] drin */
    fun setzeImRaum(ctx: Context, pflanzen: Set<String>, seit: Long) {
        val jetzt = System.currentTimeMillis()
        val alt = belegung(ctx)
        val drin = alt.filter { it.bis == 0L }.map { it.pflanze }.toSet()
        val neu = alt.map { if (it.bis == 0L && it.pflanze !in pflanzen) it.copy(bis = jetzt) else it } +
            (pflanzen - drin).map { Belegung(it, seit) }
        speichereBelegung(ctx, neu)
    }

    fun pflanzeUmbenennen(ctx: Context, alt: String, neu: String) {
        speichereBelegung(ctx, belegung(ctx).map { if (it.pflanze == alt) it.copy(pflanze = neu) else it })
        if (pflanze(ctx) == alt) setzePflanze(ctx, neu)
    }

    fun pflanzeEntfernen(ctx: Context, p: String) {
        speichereBelegung(ctx, belegung(ctx).filter { it.pflanze != p })
        if (pflanze(ctx) == p) setzePflanze(ctx, "")
    }

    fun pflanze(ctx: Context): String = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("pflanze", "") ?: ""
    fun setzePflanze(ctx: Context, p: String) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("pflanze", p).apply()

    fun letzterAbgleich(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getLong("abgleich", 0L)

    /** Mini im WLAN suchen; meldet "ip:port" oder null nach Zeitablauf */
    fun suche(ctx: Context, fertig: (String?) -> Unit) {
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
        val main = Handler(Looper.getMainLooper())
        var erledigt = false
        var suche: NsdManager.DiscoveryListener? = null
        fun ende(a: String?) {
            if (erledigt) return
            erledigt = true
            runCatching { suche?.let { nsd.stopServiceDiscovery(it) } }
            main.post { fertig(a) }
        }
        suche = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) = ende(null)
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onServiceFound(i: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                runCatching {
                    nsd.resolveService(i, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(i: NsdServiceInfo, e: Int) {}
                        override fun onServiceResolved(i: NsdServiceInfo) {
                            val ip = i.host?.hostAddress ?: return
                            ende("$ip:${i.port}")
                        }
                    })
                }
            }
        }
        runCatching { nsd.discoverServices(TYP, NsdManager.PROTOCOL_DNS_SD, suche) }.onFailure { ende(null) }
        main.postDelayed({ ende(null) }, 8000)
    }

    // ---------------------------------------------------------------- HTTP
    private fun hole(adresse: String, pfad: String, zeitlimit: Int = 8000): ByteArray {
        val c = URL("http://$adresse$pfad").openConnection() as HttpURLConnection
        c.connectTimeout = zeitlimit; c.readTimeout = 30_000
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    fun info(adresse: String): JSONObject = JSONObject(String(hole(adresse, "/info", 4000)))

    fun jetztFoto(adresse: String) { hole(adresse, "/jetztfoto") }

    // ---------------------------------------------------------------- lokale Ablage
    private fun ordner(ctx: Context) = File(ctx.filesDir, "growroom").apply { mkdirs() }
    fun vorschauOrdner(ctx: Context) = File(ordner(ctx), "vorschau").apply { mkdirs() }
    private fun fotoListe(ctx: Context) = File(ordner(ctx), "fotos.json")
    private fun tempDatei(ctx: Context) = File(ordner(ctx), "temperatur.csv")

    fun fotos(ctx: Context): List<Foto> {
        val f = fotoListe(ctx); if (!f.exists()) return emptyList()
        return runCatching {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { i -> a.getJSONObject(i).let {
                Foto(it.getString("name"), it.getLong("zeit"), it.optLong("groesse"), it.optString("gespeichert"))
            } }
        }.getOrDefault(emptyList()).sortedBy { it.zeit }
    }

    private fun speichereFotos(ctx: Context, l: List<Foto>) = fotoListe(ctx).writeText(JSONArray(l.map {
        JSONObject().put("name", it.name).put("zeit", it.zeit).put("groesse", it.groesse).put("gespeichert", it.gespeichert)
    }).toString())

    /** Galerie-Bilder (content://) in den eigenen Ordner umziehen */
    fun umziehen(ctx: Context): Int {
        var n = 0
        val ziel = pflanze(ctx).ifBlank { "Growroom" }
        val neu = fotos(ctx).map { f ->
            val o = Bildablage.umziehen(ctx, f.gespeichert, ziel)
            if (o != f.gespeichert) n++
            f.copy(gespeichert = o)
        }
        speichereFotos(ctx, neu)
        return n
    }

    fun hatGalerieBilder(ctx: Context) = fotos(ctx).any { Bildablage.istAlt(ctx, it.gespeichert) }

    /** Foto löschen: lokal (Original + Vorschau) und – damit es nicht wiederkommt – auf dem Mini-Handy */
    fun loesche(ctx: Context, f: Foto) {
        Bildablage.loesche(ctx, f.gespeichert)
        File(vorschauOrdner(ctx), f.name).delete()
        speichereFotos(ctx, fotos(ctx).filter { it.name != f.name })
        val ign = ignoriert(ctx) + f.name
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putStringSet("ignoriert", ign).apply()
        val a = adresse(ctx)
        if (a.isNotBlank()) Thread { runCatching { hole(a, "/loeschen/${java.net.URLEncoder.encode(f.name, "UTF-8")}", 3000) } }.start()
    }

    private fun ignoriert(ctx: Context): Set<String> =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getStringSet("ignoriert", emptySet())?.toSet() ?: emptySet()

    fun temperaturen(ctx: Context): List<Messwert> {
        val f = tempDatei(ctx); if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { z ->
            val t = z.split(";")
            runCatching { Messwert(t[0].toLong(), t[1].toFloat(), t.getOrElse(2) { "akku" }, t.getOrNull(3)?.toFloatOrNull()) }.getOrNull()
        }
    }

    /**
     * Abgleich: neue Fotos (Vorschau lokal, Original in Bilder/TrichomScope/<Pflanze oder Growroom>/)
     * und neue Temperaturen holen. Läuft im Hintergrund; meldet Fortschritt als Text.
     */
    fun abgleichen(ctx: Context, adresse: String, fortschritt: (String) -> Unit): Pair<Int, Int> {
        // Temperaturen
        val bekannt = temperaturen(ctx)
        // etwas Überlappung (Werte können leicht verzögert gespeichert werden); Doppelte werden aussortiert
        val seit = ((bekannt.maxOfOrNull { it.zeit } ?: 0L) - 3_600_000L).coerceAtLeast(0L)
        val a = JSONArray(String(hole(adresse, "/temperaturen?seit=$seit")))
        val neueTemp = (0 until a.length()).map { i ->
            a.getJSONArray(i).let { Messwert(it.getLong(0), it.getDouble(1).toFloat(), it.optString(2, "akku"),
                if (it.length() > 3) it.getDouble(3).toFloat() else null) }
        }.let { l -> val da = bekannt.filter { it.zeit >= seit }.map { it.zeit to it.quelle }.toHashSet(); l.filter { (it.zeit to it.quelle) !in da } }
        if (neueTemp.isNotEmpty()) tempDatei(ctx).appendText(neueTemp.joinToString("") {
            "${it.zeit};${it.temp};${it.quelle}" + (it.feuchte?.let { f -> ";$f" } ?: "") + "\n"
        })

        // Fotos
        val liste = fotos(ctx).toMutableList()
        val vorhanden = liste.map { it.name }.toHashSet()
        val fa = JSONArray(String(hole(adresse, "/fotos?seit=0")))
        val neu = (0 until fa.length()).map { i -> fa.getJSONObject(i).let { Foto(it.getString("name"), it.getLong("zeit"), it.optLong("groesse")) } }
            .filter { it.name !in vorhanden && it.name !in ignoriert(ctx) }
        val ziel = pflanze(ctx).ifBlank { "Growroom" }
        neu.forEachIndexed { i, f ->
            fortschritt("Hole Foto ${i + 1}/${neu.size} …")
            File(vorschauOrdner(ctx), f.name).writeBytes(hole(adresse, "/vorschau/${f.name}"))
            // Original in den Bilderordner (Name mit Pflanze/Phase, falls zugeordnet)
            val original = hole(adresse, "/foto/${f.name}")
            val tmp = File(ctx.cacheDir, "growroom.jpg"); tmp.writeBytes(original)
            val name = if (ziel == "Growroom") f.name else Bildablage.dateiname(ctx, ziel, "Growroom", f.zeit)
            val uri = Bildablage.speichereDatei(ctx, ziel, name, tmp)?.toString() ?: ""
            tmp.delete()
            liste.add(f.copy(gespeichert = uri))
            speichereFotos(ctx, liste)    // nach jedem Foto sichern
        }
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putLong("abgleich", System.currentTimeMillis()).apply()
        return neu.size to neueTemp.size
    }
}
