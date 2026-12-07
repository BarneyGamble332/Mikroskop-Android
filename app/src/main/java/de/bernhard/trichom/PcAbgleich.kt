package de.bernhard.trichom

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * PC-Abgleich (Linux-Version): verschlüsselter Server (TLS), der nur läuft, solange der Bildschirm
 * „PC-Abgleich“ offen ist. Nur gekoppelte PCs dürfen Daten lesen; das Handy gibt nur Daten heraus,
 * es nimmt nichts an (nur lesen).
 *
 * Kopplung (einmalig, wie bei Bluetooth mit Zahlenvergleich):
 *  1. PC → /v1/koppeln/start?name=…&commit=SHA256(token)   ← Handy antwortet mit Zufallswert (nonce)
 *  2. PC → /v1/koppeln/ende?token=…                          Handy prüft das Commitment
 *  3. beide zeigen einen 6-stelligen Code = SHA256(Zertifikat ‖ token ‖ nonce); stimmt er überein, bestätigt man am Handy.
 *  Der PC merkt sich den Fingerabdruck des Handy-Zertifikats, das Handy nur den Hash des Tokens.
 * Danach: Anfragen mit Kopfzeile „X-Token“, der PC prüft vor jeder Anfrage den Zertifikats-Fingerabdruck.
 */
object PcAbgleich {
    const val PORT = 8766
    const val TYP = "_trichomsync._tcp."
    private const val PREFS = "pcabgleich"

    // ------------------------------------------------------------------ Schlüssel und Zertifikat
    private fun ordner(ctx: Context) = File(ctx.filesDir, "pc").apply { mkdirs() }

    private fun b(vararg i: Int) = ByteArray(i.size) { i[it].toByte() }
    private fun laenge(n: Int): ByteArray = when {
        n < 128 -> b(n)
        n < 256 -> b(0x81, n)
        else -> b(0x82, n shr 8, n and 0xff)
    }
    private fun tlv(tag: Int, inhalt: ByteArray) = b(tag) + laenge(inhalt.size) + inhalt
    private fun seq(vararg teile: ByteArray) = tlv(0x30, teile.fold(ByteArray(0)) { a, x -> a + x })

    /** selbst signiertes X.509-Zertifikat (ECDSA P-256), ohne Zusatzbibliothek als DER gebaut */
    private fun zertifikat(kp: KeyPair): ByteArray {
        val algo = seq(b(0x06, 0x08, 0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x04, 0x03, 0x02))   // ecdsa-with-SHA256
        val name = seq(tlv(0x31, seq(b(0x06, 0x03, 0x55, 0x04, 0x03), tlv(0x0C, "TrichomScope".toByteArray()))))
        val serie = ByteArray(8).also { SecureRandom().nextBytes(it); it[0] = ((it[0].toInt() and 0x3f) or 0x40).toByte() }
        val gueltig = seq(tlv(0x17, "260101000000Z".toByteArray()), tlv(0x18, "20991231235959Z".toByteArray()))
        val version = tlv(0xA0, tlv(0x02, b(2)))
        val tbs = seq(version, tlv(0x02, serie), algo, name, gueltig, name, kp.public.encoded)
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(kp.private); update(tbs); sign() }
        return seq(tbs, algo, tlv(0x03, b(0) + sig))
    }

    private fun schluessel(ctx: Context): Pair<java.security.PrivateKey, X509Certificate> {
        val kf = File(ordner(ctx), "schluessel.der"); val zf = File(ordner(ctx), "zertifikat.der")
        if (!kf.exists() || !zf.exists()) {
            val g = KeyPairGenerator.getInstance("EC"); g.initialize(ECGenParameterSpec("secp256r1"))
            val kp = g.generateKeyPair()
            zf.writeBytes(zertifikat(kp)); kf.writeBytes(kp.private.encoded)
        }
        val priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(kf.readBytes()))
        val z = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(zf.readBytes())) as X509Certificate
        return priv to z
    }

    fun zertifikatDer(ctx: Context): ByteArray = schluessel(ctx).second.encoded

    /** Fingerabdruck zum Vergleich (wird auch auf dem PC angezeigt) */
    fun fingerabdruck(ctx: Context) = hex(sha256(zertifikatDer(ctx))).take(16).chunked(4).joinToString(" ").uppercase()

    private fun sslKontext(ctx: Context): SSLContext {
        val (priv, z) = schluessel(ctx)
        val pw = "trichom".toCharArray()
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()); ks.load(null, null)
        ks.setKeyEntry("tls", priv, pw, arrayOf(z))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); kmf.init(ks, pw)
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
    }

    // ------------------------------------------------------------------ gekoppelte PCs
    data class Pc(val name: String, val tokenHash: String, val zeit: Long, val zuletzt: Long = 0L)

    fun pcs(ctx: Context): List<Pc> = runCatching {
        val a = JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("pcs", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Pc(o.getString("name"), o.getString("hash"), o.optLong("zeit"), o.optLong("zuletzt")) } }
    }.getOrDefault(emptyList())

    private fun speicherePcs(ctx: Context, l: List<Pc>) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putString("pcs", JSONArray(l.map { JSONObject().put("name", it.name).put("hash", it.tokenHash).put("zeit", it.zeit).put("zuletzt", it.zuletzt) }).toString())
        .apply()

    fun entferne(ctx: Context, hash: String) = speicherePcs(ctx, pcs(ctx).filter { it.tokenHash != hash })

    // ------------------------------------------------------------------ Hilfen
    fun sha256(vararg teile: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run { teile.forEach { update(it) }; digest() }
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun ausHex(s: String): ByteArray? = runCatching {
        if (s.length % 2 != 0 || s.length > 256) null else ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }.getOrNull()

    fun code(zertifikat: ByteArray, token: ByteArray, nonce: ByteArray): String {
        val h = sha256(zertifikat, token, nonce)
        val v = ((h[0].toLong() and 0xff) shl 24) or ((h[1].toLong() and 0xff) shl 16) or ((h[2].toLong() and 0xff) shl 8) or (h[3].toLong() and 0xff)
        return "%06d".format(v % 1_000_000)
    }

    // ------------------------------------------------------------------ Datenstand für den PC
    private fun dateiInfo(ctx: Context, ort: String): Pair<String, Long>? = runCatching {
        if (ort.startsWith("content:")) ctx.contentResolver.query(Uri.parse(ort), arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { c -> if (c.moveToFirst()) (c.getString(0) ?: "bild.jpg") to c.getLong(1) else null }
        else File(ort).takeIf { it.exists() }?.let { it.name to it.length() }
    }.getOrNull()

    fun oeffne(ctx: Context, ort: String): InputStream? = runCatching {
        if (ort.startsWith("content:")) ctx.contentResolver.openInputStream(Uri.parse(ort)) else File(ort).inputStream()
    }.getOrNull()

    /** kompletter Datenstand (ohne Bilddaten) und die Zuordnung Datei-ID → Ort */
    fun stand(ctx: Context): Pair<JSONObject, Map<String, String>> {
        val orte = HashMap<String, String>()
        val dateien = JSONArray()
        fun datei(ort: String, ordner: String): String {
            if (ort.isBlank()) return ""
            val id = hex(sha256(ort.toByteArray())).take(20)
            if (id in orte) return id
            val (name, groesse) = dateiInfo(ctx, ort) ?: return ""
            orte[id] = ort
            dateien.put(JSONObject().put("id", id).put("name", name).put("ordner", ordner).put("groesse", groesse))
            return id
        }
        val ergebnisse = JSONObject()
        val messungen = JSONArray()
        for (m in Messungen.alle(ctx)) {
            val o = m.json()
            o.put("bild", datei(m.bild, m.pflanze)); o.put("original", datei(m.original, m.pflanze))
            o.put("weitere", JSONArray(m.weitere.map { datei(it, m.pflanze) }))
            o.put("ergebnisse", JSONArray(m.ergebnisse.map { p ->
                val f = File(p)
                if (p.isNotBlank() && f.exists()) runCatching { ergebnisse.put(f.name, JSONObject(f.readText())); f.name }.getOrDefault("") else ""
            }))
            messungen.put(o)
        }
        val gOrdner = Growroom.pflanze(ctx).ifBlank { "Growroom" }
        val fotos = JSONArray(Growroom.fotos(ctx).map { f ->
            JSONObject().put("name", f.name).put("zeit", f.zeit).put("datei", datei(f.gespeichert, gOrdner))
        })
        val temps = JSONArray(Growroom.temperaturen(ctx).map { w ->
            JSONArray().put(w.zeit).put(w.temp.toDouble()).put(w.quelle).apply { w.feuchte?.let { put(it.toDouble()) } }
        })
        val j = JSONObject()
            .put("version", 1).put("zeit", System.currentTimeMillis())
            .put("geraet", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            .put("pflanzen", JSONArray(Pflanzen.infos(ctx).map { it.json() }))
            .put("messungen", messungen).put("ergebnisse", ergebnisse)
            .put("growroom", JSONObject().put("fotos", fotos).put("temperaturen", temps))
            .put("dateien", dateien)
        return j to orte
    }

    // ------------------------------------------------------------------ Server
    class Server(
        private val ctx: Context,
        /** Kopplungsanfrage anzeigen und auf Antwort warten (blockiert, max. 90 s) */
        private val frage: (name: String, code: String) -> Boolean,
        private val melde: (String) -> Unit,
    ) {
        private var sock: ServerSocket? = null
        private val pool = Executors.newFixedThreadPool(4)
        @Volatile private var orte: Map<String, String> = emptyMap()
        private data class Offen(val name: String, val commit: ByteArray, val nonce: ByteArray, val zeit: Long)
        @Volatile private var offen: Offen? = null
        @Volatile private var fragtGerade = false
        private val zert by lazy { zertifikatDer(ctx) }

        fun starte() {
            val s = sslKontext(ctx).serverSocketFactory.createServerSocket(PORT)
            sock = s
            Thread {
                while (!s.isClosed) {
                    val c = runCatching { s.accept() }.getOrNull() ?: break
                    pool.execute { runCatching { bediene(c) }; runCatching { c.close() } }
                }
            }.apply { isDaemon = true; start() }
        }

        fun stoppe() { runCatching { sock?.close() }; pool.shutdownNow() }

        private fun bediene(c: Socket) {
            c.soTimeout = 30_000
            val ein = c.getInputStream()
            val kopf = StringBuilder()
            while (kopf.length < 8192) {
                val z = ein.read(); if (z < 0) return
                kopf.append(z.toChar())
                if (kopf.endsWith("\r\n\r\n")) break
            }
            val zeilen = kopf.split("\r\n")
            val teile = zeilen[0].split(" ")
            val aus = c.getOutputStream()
            if (teile.size < 2 || teile[0] != "GET") { antworte(aus, 405, "nur GET"); return }
            val kopfzeilen = zeilen.drop(1).mapNotNull { z -> z.indexOf(':').takeIf { it > 0 }?.let { z.substring(0, it).trim().lowercase() to z.substring(it + 1).trim() } }.toMap()
            val ziel = teile[1]
            val pfad = ziel.substringBefore('?')
            val q = ziel.substringAfter('?', "").split('&').mapNotNull {
                val kv = it.split('='); if (kv.size == 2) kv[0] to URLDecoder.decode(kv[1], "UTF-8") else null
            }.toMap()

            when (pfad) {
                "/v1/hallo" -> json(aus, JSONObject().put("app", "TrichomScope").put("geraet", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"))
                "/v1/koppeln/start" -> {
                    val commit = ausHex(q["commit"] ?: "")
                    val name = (q["name"] ?: "PC").take(40)
                    if (commit == null || commit.size != 32) { antworte(aus, 400, "commit fehlt"); return }
                    if (fragtGerade) { antworte(aus, 409, "Kopplung läuft bereits"); return }
                    val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
                    offen = Offen(name, commit, nonce, System.currentTimeMillis())
                    json(aus, JSONObject().put("nonce", hex(nonce)))
                }
                "/v1/koppeln/ende" -> {
                    val o = offen; offen = null
                    val token = ausHex(q["token"] ?: "")
                    if (o == null || token == null || token.size != 32 || System.currentTimeMillis() - o.zeit > 120_000 ||
                        !MessageDigest.isEqual(sha256(token), o.commit)) { antworte(aus, 403, "Kopplung ungültig"); return }
                    if (fragtGerade) { antworte(aus, 409, "Kopplung läuft bereits"); return }
                    fragtGerade = true
                    val ok = try { frage(o.name, code(zert, token, o.nonce)) } finally { fragtGerade = false }
                    if (!ok) { antworte(aus, 403, "abgelehnt"); return }
                    val h = hex(sha256(token))
                    speicherePcs(ctx, pcs(ctx).filter { it.name != o.name } + Pc(o.name, h, System.currentTimeMillis()))
                    melde("„${o.name}“ gekoppelt")
                    json(aus, JSONObject().put("ok", true))
                }
                "/v1/stand", "/v1/datei" -> {
                    val pc = berechtigt(kopfzeilen["x-token"]) ?: run { antworte(aus, 401, "nicht gekoppelt"); return }
                    if (pfad == "/v1/stand") {
                        melde("„${pc.name}“ gleicht ab …")
                        val (j, o) = stand(ctx); orte = o
                        speicherePcs(ctx, pcs(ctx).map { if (it.tokenHash == pc.tokenHash) it.copy(zuletzt = System.currentTimeMillis()) else it })
                        json(aus, j)
                    } else {
                        if (orte.isEmpty()) orte = stand(ctx).second
                        val ort = orte[q["id"] ?: ""] ?: run { antworte(aus, 404, "unbekannt"); return }
                        val (_, groesse) = dateiInfo(ctx, ort) ?: run { antworte(aus, 404, "fehlt"); return }
                        val s = oeffne(ctx, ort) ?: run { antworte(aus, 404, "fehlt"); return }
                        s.use {
                            aus.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: $groesse\r\nConnection: close\r\n\r\n".toByteArray())
                            it.copyTo(aus); aus.flush()
                        }
                    }
                }
                else -> antworte(aus, 404, "unbekannt")
            }
        }

        private fun berechtigt(token: String?): Pc? {
            val t = ausHex(token ?: return null) ?: return null
            val h = sha256(t)
            return pcs(ctx).firstOrNull { pc -> ausHex(pc.tokenHash)?.let { MessageDigest.isEqual(it, h) } == true }
        }

        private fun json(aus: OutputStream, j: JSONObject) {
            val b = j.toString().toByteArray()
            aus.write("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
            aus.write(b); aus.flush()
        }

        private fun antworte(aus: OutputStream, code: Int, text: String) {
            val b = JSONObject().put("fehler", text).toString().toByteArray()
            aus.write("HTTP/1.1 $code X\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
            aus.write(b); aus.flush()
        }
    }
}
