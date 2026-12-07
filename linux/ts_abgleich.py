"""Abgleich mit dem Handy (TrichomScope, Bildschirm „PC-Abgleich“).

Verbindung: TLS, Zertifikat des Handys wird bei der Kopplung gemerkt (Fingerabdruck) und vor jeder
Anfrage geprüft. Zugriff nur mit dem bei der Kopplung vereinbarten Token.
Rückweg: am PC bearbeitete Erkennungen werden beim Abgleich gesendet; das Handy fragt vor der Übernahme.
"""
import hashlib
import http.client
import json
import os
import secrets
import socket
import ssl
import time
import urllib.parse
from pathlib import Path

PORT = 8766
DIENST = "_trichomsync._tcp.local."

KONFIG = Path(os.environ.get("XDG_CONFIG_HOME", Path.home() / ".config")) / "trichomscope"
DATEN = Path(os.environ.get("TRICHOMSCOPE_ORDNER", Path.home() / "TrichomScope"))


class AbgleichFehler(Exception):
    pass


# ---------------------------------------------------------------- Kopplung speichern
def kopplung_laden():
    f = KONFIG / "kopplung.json"
    if not f.exists():
        return None
    try:
        return json.loads(f.read_text())
    except Exception:
        return None


def kopplung_speichern(k):
    KONFIG.mkdir(parents=True, exist_ok=True)
    f = KONFIG / "kopplung.json"
    tmp = f.with_suffix(".tmp")
    tmp.write_text(json.dumps(k, indent=1))
    os.chmod(tmp, 0o600)
    tmp.replace(f)


def kopplung_loeschen():
    f = KONFIG / "kopplung.json"
    if f.exists():
        f.unlink()


def code(zert: bytes, token: bytes, nonce: bytes) -> str:
    h = hashlib.sha256(zert + token + nonce).digest()
    return "%06d" % (int.from_bytes(h[:4], "big") % 1_000_000)


def fingerabdruck_text(fp_hex: str) -> str:
    return " ".join(fp_hex[i:i + 4] for i in range(0, 16, 4)).upper()


# ---------------------------------------------------------------- Handy im Netz finden
def suche(dauer=4.0):
    """Liste von (name, "ip:port") per mDNS/Zeroconf; leer, wenn zeroconf fehlt oder nichts gefunden."""
    try:
        from zeroconf import ServiceBrowser, Zeroconf
    except Exception:
        return []
    gefunden = {}

    class Hoerer:
        def add_service(self, zc, typ, name):
            info = zc.get_service_info(typ, name, 2000)
            if info:
                for a in info.parsed_addresses():
                    if ":" not in a:
                        gefunden[name.split(".")[0]] = f"{a}:{info.port}"

        def update_service(self, zc, typ, name):
            self.add_service(zc, typ, name)

        def remove_service(self, *a):
            pass

    zc = Zeroconf()
    try:
        ServiceBrowser(zc, DIENST, Hoerer())
        time.sleep(dauer)
    finally:
        zc.close()
    return sorted(gefunden.items())


# ---------------------------------------------------------------- Verbindung
class Verbindung:
    def __init__(self, adresse: str, fingerabdruck: str | None = None, token: str | None = None):
        host, _, port = adresse.rpartition(":")
        self.host = host or adresse
        self.port = int(port) if port.isdigit() else PORT
        self.fingerabdruck = fingerabdruck
        self.token = token
        self.zert = None

    def _verbinde(self, zeitlimit=10):
        kontext = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        kontext.minimum_version = ssl.TLSVersion.TLSv1_2
        # selbst signiertes Zertifikat: statt CA-Prüfung wird der Fingerabdruck verglichen
        kontext.check_hostname = False
        kontext.verify_mode = ssl.CERT_NONE
        c = http.client.HTTPSConnection(self.host, self.port, timeout=zeitlimit, context=kontext)
        try:
            c.connect()
        except (OSError, socket.timeout) as e:
            raise AbgleichFehler(f"Handy nicht erreichbar ({self.host}:{self.port}). Ist am Handy „PC-Abgleich“ offen? ({e})")
        zert = c.sock.getpeercert(binary_form=True)
        fp = hashlib.sha256(zert).hexdigest()
        if self.fingerabdruck and not secrets.compare_digest(fp, self.fingerabdruck):
            c.close()
            raise AbgleichFehler("⚠ Das Zertifikat des Handys stimmt nicht mit der Kopplung überein – Verbindung abgebrochen. "
                                 "(Falls die App neu installiert wurde: neu koppeln.)")
        self.zert = zert
        return c

    def hole(self, pfad: str, ziel=None, zeitlimit=30, fortschritt=None, daten: bytes | None = None):
        c = self._verbinde(zeitlimit)
        try:
            kopf = {"X-Token": self.token} if self.token else {}
            if daten is not None:
                kopf["Content-Type"] = "application/json"
                c.request("POST", pfad, body=daten, headers=kopf)
            else:
                c.request("GET", pfad, headers=kopf)
            r = c.getresponse()
            if r.status == 401:
                raise AbgleichFehler("Dieser PC ist am Handy nicht (mehr) gekoppelt – bitte neu koppeln.")
            if r.status != 200:
                try:
                    t = json.loads(r.read()).get("fehler", "")
                except Exception:
                    t = ""
                raise AbgleichFehler(f"Fehler vom Handy: {r.status} {t}")
            if ziel is None:
                return r.read()
            gesamt = int(r.getheader("Content-Length") or 0)
            tmp = Path(str(ziel) + ".teil")
            n = 0
            with open(tmp, "wb") as f:
                while True:
                    b = r.read(65536)
                    if not b:
                        break
                    f.write(b)
                    n += len(b)
                    if fortschritt:
                        fortschritt(n, gesamt)
            if gesamt and n != gesamt:
                tmp.unlink(missing_ok=True)
                raise AbgleichFehler("Übertragung unvollständig")
            tmp.replace(ziel)
            return None
        except (OSError, http.client.HTTPException) as e:
            raise AbgleichFehler(f"Verbindung abgebrochen: {e}")
        finally:
            c.close()

    def json(self, pfad, **kw):
        return json.loads(self.hole(pfad, **kw))


# ---------------------------------------------------------------- Koppeln
def koppeln_start(adresse: str, pc_name: str):
    """Schritt 1+2: liefert (verbindung, token, nonce, code). Der Code wird angezeigt; das Handy
    zeigt nach koppeln_ende denselben Code zur Bestätigung."""
    v = Verbindung(adresse)
    token = secrets.token_bytes(32)
    commit = hashlib.sha256(token).hexdigest()
    q = urllib.parse.urlencode({"name": pc_name, "commit": commit})
    a = v.json(f"/v1/koppeln/start?{q}", zeitlimit=10)
    nonce = bytes.fromhex(a["nonce"])
    zert = v.zert  # Zertifikat der Verbindung von Schritt 1
    return v, token, nonce, code(zert, token, nonce), hashlib.sha256(zert).hexdigest()


def koppeln_ende(v: Verbindung, token: bytes, fp: str, adresse: str, geraet: str = ""):
    """wartet, bis am Handy bestätigt wurde (max. 90 s)"""
    v.fingerabdruck = fp  # zweite Anfrage muss vom selben Handy kommen
    a = v.json(f"/v1/koppeln/ende?token={token.hex()}", zeitlimit=100)
    if not a.get("ok"):
        raise AbgleichFehler("Kopplung abgelehnt")
    k = {"adresse": adresse, "fingerabdruck": fp, "token": token.hex(), "geraet": geraet, "zeit": time.time()}
    kopplung_speichern(k)
    return k


# ---------------------------------------------------------------- am PC bearbeitete Erkennungen
def _aend_datei():
    return DATEN / ".daten" / "aenderungen.json"


def aenderungen_laden():
    try:
        return json.loads(_aend_datei().read_text())
    except Exception:
        return {}


def aenderungen_speichern(a):
    _aend_datei().parent.mkdir(parents=True, exist_ok=True)
    tmp = _aend_datei().with_suffix(".tmp")
    tmp.write_text(json.dumps(a))
    tmp.replace(_aend_datei())


def aenderung_merken(stand, messung_id, index, ergebnis, zusammenfassung):
    m = next((x for x in stand.get("messungen", []) if x["id"] == messung_id), None)
    name = (m.get("ergebnisse") or [""] * (index + 1))[index] if m else ""
    a = aenderungen_laden()
    schl = f"{messung_id}_{index}"
    basis = a.get(schl, {}).get("basis") or stand.get("ergebnisHashes", {}).get(name, "")
    a[schl] = {"messung": messung_id, "index": index, "basis": basis, "ergebnis": ergebnis,
               "zusammenfassung": zusammenfassung, "name": name, "zeit": time.time()}
    aenderungen_speichern(a)


def aenderung_verwerfen(messung_id, index):
    a = aenderungen_laden()
    a.pop(f"{messung_id}_{index}", None)
    aenderungen_speichern(a)


def _sende_aenderungen(v, fortschritt):
    a = aenderungen_laden()
    if not a:
        return None
    fortschritt(f"Sende {len(a)} bearbeitete Bilder – bitte am Handy bestätigen …")
    daten = json.dumps({"aenderungen": [{k: x[k] for k in ("messung", "index", "basis", "ergebnis", "zusammenfassung")}
                                        for x in a.values()]}).encode()
    antwort = v.json("/v1/aenderungen", daten=daten, zeitlimit=240)
    bericht = {}
    for r in antwort.get("ergebnis", []):
        st = r.get("status")
        bericht[st] = bericht.get(st, 0) + 1
        if st != "fehler":  # übernommen, abgelehnt, Konflikt, ungültig: erledigt; Fehler: später erneut
            a.pop(f"{r['messung']}_{r['index']}", None)
    aenderungen_speichern(a)
    return bericht


# ---------------------------------------------------------------- Abgleich
def sicherer_name(s: str) -> str:
    s = "".join(ch if (ch.isalnum() or ch in " ._-()") else "_" for ch in s).strip(" .")
    return s or "Ohne Namen"


def abgleichen(k, adresse=None, fortschritt=lambda t: None):
    """Sendet bearbeitete Erkennungen, holt dann Datenstand und fehlende/geänderte Bilder.
    Gibt (neue_bilder, stand, bericht) zurück."""
    adresse = adresse or k["adresse"]
    v = Verbindung(adresse, k["fingerabdruck"], k["token"])
    bericht = _sende_aenderungen(v, fortschritt)
    fortschritt("Hole Datenstand …")
    stand = v.json("/v1/stand", zeitlimit=60)
    bilder = DATEN / "Bilder"
    intern = DATEN / ".daten"
    intern.mkdir(parents=True, exist_ok=True)
    # bekannte Dateien (id -> relativer Pfad)
    karte_f = intern / "dateien.json"
    try:
        karte = json.loads(karte_f.read_text())
    except Exception:
        karte = {}
    vers_f = intern / "versionen.json"
    try:
        versionen = json.loads(vers_f.read_text())
    except Exception:
        versionen = {}
    neu = 0
    dateien = stand.get("dateien", [])
    fehlend = []
    for d in dateien:
        rel = karte.get(d["id"])
        if not rel:
            ordner = sicherer_name(d.get("ordner") or "Allgemein")
            name = sicherer_name(d["name"])
            rel = f"{ordner}/{name}"
            if rel in karte.values():
                stamm, punkt, end = name.rpartition(".")
                rel = f"{ordner}/{stamm or name}_{d['id'][:6]}{punkt}{end if stamm else ''}"
            karte[d["id"]] = rel
        p = bilder / rel
        if not p.exists() or (d.get("groesse") and p.stat().st_size != d["groesse"]) or \
                (d.get("v") and versionen.get(d["id"]) != d["v"]):
            fehlend.append((d, p))
    for i, (d, p) in enumerate(fehlend, 1):
        p.parent.mkdir(parents=True, exist_ok=True)
        fortschritt(f"Bild {i}/{len(fehlend)}: {d['name']}")
        v.hole(f"/v1/datei?id={d['id']}", ziel=p, zeitlimit=60)
        neu += 1
        versionen[d["id"]] = d.get("v")
        karte_f.write_text(json.dumps(karte))
        vers_f.write_text(json.dumps(versionen))
    for d in dateien:
        versionen.setdefault(d["id"], d.get("v"))
    karte_f.write_text(json.dumps(karte))
    vers_f.write_text(json.dumps(versionen))
    stand["_pfade"] = karte
    stand["_abgleich"] = time.time()
    stand["_adresse"] = adresse
    tmp = intern / "stand.json.tmp"
    tmp.write_text(json.dumps(stand))
    tmp.replace(intern / "stand.json")
    if adresse != k.get("adresse"):
        k["adresse"] = adresse
        kopplung_speichern(k)
    return neu, stand, bericht


def stand_laden():
    f = DATEN / ".daten" / "stand.json"
    if not f.exists():
        return None
    try:
        return json.loads(f.read_text())
    except Exception:
        return None


def bildpfad(stand, datei_id):
    if not datei_id:
        return None
    rel = stand.get("_pfade", {}).get(datei_id)
    if not rel:
        return None
    p = DATEN / "Bilder" / rel
    return p if p.exists() else None
