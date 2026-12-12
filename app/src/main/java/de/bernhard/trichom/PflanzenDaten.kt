package de.bernhard.trichom

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Phasenwoche als Kürzel: Tag 1–7 = W1 → z. B. "BW3" für Blüte Woche 3 */
fun phasenWoche(p: Phase, tag: Int) = "${p.kurz}W${(tag - 1) / 7 + 1}"

enum class Phase(val anzeige: String, val kurz: String, val farbe: Int) {
    WACHSTUM("Wachstum", "W", 0xFF7CB342.toInt()),
    BLUETE("Blüte", "B", 0xFFE573B5.toInt()),
    TROCKNUNG("Trocknung", "T", 0xFFFFA726.toInt()),
    LAGERUNG("Lagerung", "L", 0xFF90A4AE.toInt()),
}

enum class NotizArt(val symbol: String, val anzeige: String) {
    GEGOSSEN("💧", "Gegossen"),
    GEDUENGT("🧪", "Gedüngt"),
    BESCHNITTEN("✂️", "Beschnitten"),
    SONSTIGES("📝", "Notiz"),
}

data class Notiz(val id: Long, val tag: LocalDate, val art: NotizArt, val text: String = "") {
    fun json() = JSONObject().put("id", id).put("tag", tag.toString()).put("art", art.name).put("text", text)
    companion object {
        fun aus(o: JSONObject) = Notiz(
            o.getLong("id"), LocalDate.parse(o.getString("tag")),
            runCatching { NotizArt.valueOf(o.getString("art")) }.getOrDefault(NotizArt.SONSTIGES),
            o.optString("text"),
        )
    }
}

/** Eine Pflanze mit ihren Phasen ("Tag 1" je Phase) und Notizen. */
data class PflanzeInfo(
    val name: String,
    val wachstum: LocalDate? = null,
    val bluete: LocalDate? = null,
    val trocknung: LocalDate? = null,
    val lagerung: LocalDate? = null,
    val notizen: List<Notiz> = emptyList(),
    /** Kürzel für den Kalender (leer = automatisch) */
    val kuerzel: String = "",
    /** allgemeine Notiz: Züchter, Samen oder Steckling, Herkunft … */
    val beschreibung: String = "",
    /** Sorte aus dem Sortenkatalog (leer = am Namen erkennen, "-" = keine) */
    val sorte: String = "",
    /** Coverbild der Grundkarte (Pfad oder content://) */
    val cover: String = "",
    /** gespeicherter Trocknungsbericht (JSON), wird beim Start der Lagerung festgehalten */
    val trocknungsBericht: String = "",
) {
    fun beginn(p: Phase) = when (p) {
        Phase.WACHSTUM -> wachstum; Phase.BLUETE -> bluete
        Phase.TROCKNUNG -> trocknung; Phase.LAGERUNG -> lagerung
    }

    /** Phase und Tageszähler (Tag 1 = Beginn der Phase) an einem Datum, oder null vor dem Start. */
    fun phaseAm(tag: LocalDate): Pair<Phase, Int>? {
        for (p in Phase.values().reversed()) {
            val b = beginn(p) ?: continue
            if (!tag.isBefore(b)) return p to (ChronoUnit.DAYS.between(b, tag).toInt() + 1)
        }
        return null
    }

    fun json() = JSONObject().apply {
        put("name", name)
        if (kuerzel.isNotBlank()) put("kuerzel", kuerzel)
        if (beschreibung.isNotBlank()) put("beschreibung", beschreibung)
        if (sorte.isNotBlank()) put("sorte", sorte)
        if (cover.isNotBlank()) put("cover", cover)
        if (trocknungsBericht.isNotBlank()) put("trocknungsBericht", trocknungsBericht)
        wachstum?.let { put("wachstum", it.toString()) }
        bluete?.let { put("bluete", it.toString()) }
        trocknung?.let { put("trocknung", it.toString()) }
        lagerung?.let { put("lagerung", it.toString()) }
        put("notizen", JSONArray(notizen.map { it.json() }))
    }

    companion object {
        private fun datum(o: JSONObject, k: String) = o.optString(k).takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) }
        fun aus(o: JSONObject) = PflanzeInfo(
            o.getString("name"), datum(o, "wachstum"), datum(o, "bluete"), datum(o, "trocknung"), datum(o, "lagerung"),
            o.optJSONArray("notizen")?.let { a -> (0 until a.length()).mapNotNull { runCatching { Notiz.aus(a.getJSONObject(it)) }.getOrNull() } }
                ?: emptyList(),
            o.optString("kuerzel"),
            o.optString("beschreibung"),
            o.optString("sorte"),
            o.optString("cover"),
            o.optString("trocknungsBericht"),
        )
    }
}

/** Pflanzenliste (Reihenfolge = Anzeige), gespeichert als pflanzen.json. */
object Pflanzen {
    private fun datei(ctx: Context) = File(ctx.filesDir, "pflanzen.json")

    fun infos(ctx: Context): List<PflanzeInfo> {
        val f = datei(ctx)
        if (f.exists()) runCatching {
            val a = JSONArray(f.readText())
            return (0 until a.length()).map { PflanzeInfo.aus(a.getJSONObject(it)) }
        }
        // Übernahme aus älterer Version (Namen in den Einstellungen bzw. aus Messungen)
        val sp = ctx.getSharedPreferences("pflanzen", Context.MODE_PRIVATE)
        val namen = sp.getString("liste", null)?.let { s ->
            runCatching { JSONArray(s).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrNull()
        } ?: (Messungen.alle(ctx).map { it.pflanze } + Einstellungen.pflanze(ctx)).distinct()
        val alle = Messungen.alle(ctx)
        val l = namen.map { n ->
            val erste = alle.filter { it.pflanze == n }.minOfOrNull { it.zeit }
            PflanzeInfo(n, wachstum = erste?.let { java.time.Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() })
        }.ifEmpty { listOf(PflanzeInfo("Pflanze 1", wachstum = LocalDate.now())) }
        speichereAlle(ctx, l)
        return l
    }

    private fun speichereAlle(ctx: Context, l: List<PflanzeInfo>) =
        datei(ctx).writeText(JSONArray(l.map { it.json() }).toString())

    fun alle(ctx: Context): List<String> = infos(ctx).map { it.name }

    fun info(ctx: Context, name: String) = infos(ctx).firstOrNull { it.name == name }

    fun aendere(ctx: Context, p: PflanzeInfo) =
        speichereAlle(ctx, infos(ctx).map { if (it.name == p.name) p else it })

    fun aktiv(ctx: Context): String {
        val a = Einstellungen.pflanze(ctx)
        val l = alle(ctx)
        return if (a in l || l.isEmpty()) a else l.first()
    }

    fun waehle(ctx: Context, n: String) = Einstellungen.setzePflanze(ctx, n)

    fun neu(ctx: Context, n: String, wachstum: LocalDate = LocalDate.now(), beschreibung: String = ""): Boolean {
        val l = infos(ctx)
        if (n.isBlank() || l.any { it.name.equals(n, true) }) return false
        speichereAlle(ctx, l + PflanzeInfo(n, wachstum = wachstum, beschreibung = beschreibung)); waehle(ctx, n); return true
    }

    fun umbenennen(ctx: Context, alt: String, neu: String): Boolean {
        val l = infos(ctx)
        if (neu.isBlank() || (l.any { it.name.equals(neu, true) } && !alt.equals(neu, true))) return false
        Growroom.pflanzeUmbenennen(ctx, alt, neu)
        speichereAlle(ctx, l.map {
            if (it.name == alt) it.copy(name = neu, cover = if (it.cover.isBlank()) "" else Bildablage.verschiebe(ctx, it.cover, neu)) else it
        })
        Messungen.pflanzeUmbenennen(ctx, alt, neu)
        Bildablage.leereOrdnerEntfernen()
        if (Einstellungen.pflanze(ctx) == alt) waehle(ctx, neu)
        return true
    }

    /** Entfernt die Pflanze samt Messungen und Bildern. */
    fun loesche(ctx: Context, n: String) {
        Messungen.alle(ctx).filter { it.pflanze == n }.forEach { Messungen.loesche(ctx, it.id) }
        info(ctx, n)?.cover?.takeIf { it.isNotBlank() }?.let { Bildablage.loesche(ctx, it) }
        Growroom.pflanzeEntfernen(ctx, n)
        val rest = infos(ctx).filter { it.name != n }
        speichereAlle(ctx, rest.ifEmpty { listOf(PflanzeInfo("Pflanze 1", wachstum = LocalDate.now())) })
        if (Einstellungen.pflanze(ctx) == n) waehle(ctx, rest.firstOrNull()?.name ?: "Pflanze 1")
    }

    fun neueNotiz(ctx: Context, pflanze: String, tag: LocalDate, art: NotizArt, text: String = "") {
        val p = info(ctx, pflanze) ?: return
        aendere(ctx, p.copy(notizen = (p.notizen + Notiz(System.nanoTime(), tag, art, text)).sortedBy { it.tag }))
    }

    fun loescheNotiz(ctx: Context, pflanze: String, id: Long) {
        val p = info(ctx, pflanze) ?: return
        aendere(ctx, p.copy(notizen = p.notizen.filter { it.id != id }))
    }

    /** Kürzel je Pflanze (eigene oder automatisch: erste 3 Buchstaben, eindeutig gemacht) */
    fun kuerzel(l: List<PflanzeInfo>): Map<String, String> {
        val erg = LinkedHashMap<String, String>()
        val vergeben = HashSet<String>()
        for (p in l) if (p.kuerzel.isNotBlank()) { erg[p.name] = p.kuerzel.uppercase(); vergeben.add(p.kuerzel.uppercase()) }
        for (p in l) {
            if (p.name in erg) continue
            val basis = p.name.filter { it.isLetterOrDigit() }.take(3).uppercase().ifBlank { "PFL" }
            var k = basis; var i = 2
            while (k in vergeben) { k = basis.take(2) + i; i++ }
            erg[p.name] = k; vergeben.add(k)
        }
        return erg
    }

    /** Kurzanzeige für die Pflanzen-Leiste, z. B. "B23" */
    fun kurzPhase(ctx: Context, name: String): String? =
        info(ctx, name)?.phaseAm(LocalDate.now())?.let { (p, t) -> phasenWoche(p, t) }
}
