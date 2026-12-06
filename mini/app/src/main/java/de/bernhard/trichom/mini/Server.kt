package de.bernhard.trichom.mini

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * Sehr kleiner HTTP-Server fürs Heim-WLAN (nur GET). Die Hauptapp holt hierüber ab:
 *   /info                    Gerät, Fotozeiten, aktuelle Temperatur
 *   /fotos?seit=MS           Liste der Fotos (Name, Zeit, Größe)
 *   /foto/NAME, /vorschau/NAME   JPEG
 *   /temperaturen?seit=MS    [[zeit, temp, quelle, feuchte?], …]
 *   /jetztfoto               sofort ein Foto aufnehmen
 *   /loeschen/NAME           Foto (und Vorschau) löschen
 */
class Server(
    private val port: Int,
    private val info: () -> JSONObject,
    private val fotos: () -> List<File>,
    private val vorschau: (String) -> File?,
    private val temperaturen: (Long) -> List<Wert>,
    private val jetztFoto: () -> Unit,
    private val zeitVon: (String) -> Long,
    private val loeschen: (String) -> Boolean,
) {
    @Volatile private var laeuft = false
    private var socket: ServerSocket? = null

    fun starte() {
        if (laeuft) return
        laeuft = true
        thread(name = "mini-server") {
            try {
                val s = ServerSocket(port).also { socket = it }
                while (laeuft) {
                    val c = runCatching { s.accept() }.getOrNull() ?: continue
                    thread(name = "mini-anfrage") { runCatching { bediene(c) }; runCatching { c.close() } }
                }
            } catch (_: Exception) {
            } finally { laeuft = false }
        }
    }

    fun stoppe() { laeuft = false; runCatching { socket?.close() } }

    private fun bediene(c: Socket) {
        c.soTimeout = 15_000
        val ein = BufferedReader(InputStreamReader(c.getInputStream()))
        val zeile = ein.readLine() ?: return
        while (true) { val h = ein.readLine() ?: break; if (h.isEmpty()) break }   // Kopfzeilen überspringen
        val teile = zeile.split(" ")
        if (teile.size < 2 || teile[0] != "GET") { antworte(c.getOutputStream(), 405, "text/plain", "nur GET".toByteArray()); return }
        val ziel = teile[1]
        val pfad = URLDecoder.decode(ziel.substringBefore('?'), "UTF-8")
        val abfrage = ziel.substringAfter('?', "").split('&').mapNotNull {
            val kv = it.split('='); if (kv.size == 2) kv[0] to URLDecoder.decode(kv[1], "UTF-8") else null
        }.toMap()
        val aus = c.getOutputStream()
        when {
            pfad == "/info" -> json(aus, info().toString())
            pfad == "/fotos" -> {
                val seit = abfrage["seit"]?.toLongOrNull() ?: 0L
                val a = JSONArray()
                for (f in fotos()) {
                    val z = zeitVon(f.name)
                    if (z > seit) a.put(JSONObject().put("name", f.name).put("zeit", z).put("groesse", f.length()))
                }
                json(aus, a.toString())
            }
            pfad.startsWith("/foto/") -> datei(aus, fotos().firstOrNull { it.name == pfad.removePrefix("/foto/") })
            pfad.startsWith("/vorschau/") -> datei(aus, vorschau(pfad.removePrefix("/vorschau/")))
            pfad == "/temperaturen" -> {
                val seit = abfrage["seit"]?.toLongOrNull() ?: 0L
                val a = JSONArray()
                for (w in temperaturen(seit)) a.put(JSONArray().put(w.zeit).put(w.temp.toDouble()).put(w.quelle).apply {
                    w.feuchte?.let { put(it.toDouble()) }
                })
                json(aus, a.toString())
            }
            pfad == "/jetztfoto" -> { jetztFoto(); json(aus, "{\"ok\":true}") }
            pfad.startsWith("/loeschen/") -> {
                val name = pfad.removePrefix("/loeschen/")
                val ok = !name.contains("/") && !name.contains("..") && loeschen(name)
                json(aus, "{\"ok\":$ok}")
            }
            else -> antworte(aus, 404, "text/plain", "unbekannt".toByteArray())
        }
    }

    private fun json(aus: OutputStream, s: String) = antworte(aus, 200, "application/json; charset=utf-8", s.toByteArray())

    private fun datei(aus: OutputStream, f: File?) {
        // nur Dateinamen aus der eigenen Liste – keine Pfade von außen
        if (f == null || !f.exists() || f.name.contains("/") || f.name.contains("..")) { antworte(aus, 404, "text/plain", "fehlt".toByteArray()); return }
        val kopf = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.length()}\r\nConnection: close\r\n\r\n"
        aus.write(kopf.toByteArray())
        f.inputStream().use { it.copyTo(aus) }
        aus.flush()
    }

    private fun antworte(aus: OutputStream, code: Int, typ: String, inhalt: ByteArray) {
        val text = when (code) { 200 -> "OK"; 404 -> "Not Found"; else -> "Method Not Allowed" }
        aus.write("HTTP/1.1 $code $text\r\nContent-Type: $typ\r\nContent-Length: ${inhalt.size}\r\nConnection: close\r\n\r\n".toByteArray())
        aus.write(inhalt); aus.flush()
    }
}
