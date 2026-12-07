"""Datenmodell wie in der Android-App (Pflanzen, Phasen, Notizen, Messungen, Growroom)."""
import datetime as dt
import math

HG = "#0F1410"
FLAECHE = "#1A221B"
AKZENT = "#8BC34A"
TEXT = "#E8F0E4"
TEXT2 = "#9DB09A"
KLAR = "#00C8FF"
MILCHIG = "#FFFFFF"
BERNSTEIN = "#FF8C00"

# Schlüssel im JSON, Anzeige, Kürzel, Farbe – Reihenfolge wie in der App
PHASEN = [
    ("wachstum", "Wachstum", "W", "#7CB342"),
    ("bluete", "Blüte", "B", "#E573B5"),
    ("trocknung", "Trocknung", "T", "#FFA726"),
    ("lagerung", "Lagerung", "L", "#90A4AE"),
]

NOTIZARTEN = {
    "GEGOSSEN": ("💧", "Gegossen"),
    "GEDUENGT": ("🧪", "Gedüngt"),
    "BESCHNITTEN": ("✂️", "Beschnitten"),
    "SONSTIGES": ("📝", "Notiz"),
}


def datum(s):
    try:
        return dt.date.fromisoformat(s) if s else None
    except ValueError:
        return None


def phase_am(p, tag: dt.date):
    """(schluessel, anzeige, kurz, farbe, tagNr) der Phase an einem Datum, oder None"""
    for schl, anz, kurz, farbe in reversed(PHASEN):
        b = datum(p.get(schl))
        if b and tag >= b:
            return schl, anz, kurz, farbe, (tag - b).days + 1
    return None


def phasen_woche(kurz, tag_nr):
    return f"{kurz}W{(tag_nr - 1) // 7 + 1}"


def kuerzel(pflanzen):
    erg, vergeben = {}, set()
    for p in pflanzen:
        k = (p.get("kuerzel") or "").upper()
        if k:
            erg[p["name"]] = k
            vergeben.add(k)
    for p in pflanzen:
        if p["name"] in erg:
            continue
        basis = "".join(ch for ch in p["name"] if ch.isalnum())[:3].upper() or "PFL"
        k, i = basis, 2
        while k in vergeben:
            k = basis[:2] + str(i)
            i += 1
        erg[p["name"]] = k
        vergeben.add(k)
    return erg


def zeit(ms):
    return dt.datetime.fromtimestamp(ms / 1000)


def prozent(m, schl):
    return 100.0 * m.get(schl, 0) / m["n"] if m.get("n") else 0.0


def bild_paare(m):
    """(markiert, original) je Bild der Messung (Datei-IDs)"""
    paare = [(m.get("bild", ""), m.get("original", ""))]
    w = m.get("weitere") or []
    for i in range(0, len(w), 2):
        paare.append((w[i], w[i + 1] if i + 1 < len(w) else ""))
    return paare


def vpd(temp, feuchte):
    svp = 0.6108 * math.exp(17.27 * temp / (temp + 237.3))
    return svp * (1 - feuchte / 100.0)


def temperaturen(stand):
    """Liste (zeit_ms, temp, quelle, feuchte|None)"""
    erg = []
    for w in (stand or {}).get("growroom", {}).get("temperaturen", []):
        try:
            erg.append((int(w[0]), float(w[1]), w[2] if len(w) > 2 else "akku", float(w[3]) if len(w) > 3 else None))
        except (ValueError, TypeError, IndexError):
            pass
    return erg


def zaehle(ergebnis):
    k = [x for x in (ergebnis or {}).get("koepfe", []) if not x.get("ign")]
    return {"n": len(k), "klar": sum(1 for x in k if x.get("k") == "KLAR"),
            "milchig": sum(1 for x in k if x.get("k") == "MILCHIG"),
            "bernstein": sum(1 for x in k if x.get("k") == "BERNSTEIN")}


def mit_aenderungen(stand, aenderungen):
    """Datenstand mit den am PC bearbeiteten (noch nicht übertragenen) Erkennungen; Summen werden angepasst."""
    if not stand or not aenderungen:
        return stand
    s = dict(stand)
    erg = dict(stand.get("ergebnisse", {}))
    ms = []
    for m in stand.get("messungen", []):
        offen = [a for a in aenderungen.values() if a["messung"] == m["id"]]
        if not offen:
            ms.append(m)
            continue
        m = dict(m)
        namen = list(m.get("ergebnisse") or [])
        for a in offen:
            i = a["index"]
            if i >= len(namen) or not namen[i]:
                continue
            alt = zaehle(stand.get("ergebnisse", {}).get(namen[i]))
            neu = zaehle(a["ergebnis"])
            for schl in ("n", "klar", "milchig", "bernstein"):
                m[schl] = m.get(schl, 0) - alt[schl] + neu[schl]
            schl_pc = namen[i] + "#pc"
            erg[schl_pc] = a["ergebnis"]
            namen[i] = schl_pc
        if m.get("dichte", -1) > 0 and stand_n(m, stand) > 0:
            m["dichte"] = m["dichte"] * m["n"] / stand_n(m, stand)
        m["ergebnisse"] = namen
        m["_offen"] = len(offen)
        ms.append(m)
    s["messungen"] = ms
    s["ergebnisse"] = erg
    return s


def stand_n(m, stand):
    o = next((x for x in stand.get("messungen", []) if x["id"] == m["id"]), None)
    return o["n"] if o else 0
