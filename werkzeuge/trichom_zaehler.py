#!/usr/bin/env python3
"""
trichom_zaehler.py - Trichomköpfe in Mikroskop-/Makrobildern zählen und
nach Reifegrad (klar / milchig / bernstein) einstufen.

Ablauf
  1. Schärfemaske: nur scharf abgebildete Bildbereiche werden ausgewertet
     (unscharfe Köpfe lassen sich farblich nicht sicher einordnen).
  2. Kopferkennung: helle, runde Strukturen werden per White-Top-Hat +
     Laplacian-of-Gaussian (LoG) als Kreise gefunden.
  3. Farbanalyse je Kopf im Lab-Farbraum:
       - bernstein : deutlicher Gelb/Orange-Anteil (b* hoch, Farbton warm)
       - milchig   : hell, wenig Farbe, innen gleichmäßig (opak)
       - klar      : dunkler/durchscheinend, Hintergrund schimmert durch,
                     innen hoher Kontrast (nur Glanzpunkt hell)
  4. Ausgabe: Prozentwerte, CSV mit allen Köpfen, beschriftetes Bild.

Benutzung
  python3 trichom_zaehler.py bild.jpg
  python3 trichom_zaehler.py bild1.jpg bild2.jpg --out ergebnisse
  python3 trichom_zaehler.py bild.jpg --min-radius 6 --max-radius 30
  python3 trichom_zaehler.py bild.jpg --kein-schaerfefilter
  python3 trichom_zaehler.py bild.jpg --debug      (Messwerte je Kopf einblenden)

Voraussetzungen: pip install opencv-python numpy scikit-image

Hinweis: Die Farbschwellen sind Startwerte. Für standardisierte Messreihen
gleiche Kamera, gleiche Vergrößerung und gleiches (neutralweißes) Licht
verwenden und die Schwellen einmal an einem Referenzbild kalibrieren
(--debug zeigt die Messwerte je Kopf im Bild an).
"""

import argparse
import csv
import json
import os
import sys

import cv2
import numpy as np
from skimage.feature import blob_log

FARBEN = {  # BGR für die Markierung
    "klar": (255, 200, 0),       # cyan-blau
    "milchig": (255, 255, 255),  # weiß
    "bernstein": (0, 140, 255),  # orange
}


# ---------------------------------------------------------------- Vorbereitung
def lade_bild(pfad, max_kante):
    img = cv2.imread(pfad, cv2.IMREAD_COLOR)
    if img is None:
        sys.exit(f"Bild nicht lesbar: {pfad}")
    h, w = img.shape[:2]
    skala = 1.0
    if max(h, w) > max_kante:
        skala = max_kante / max(h, w)
        img = cv2.resize(img, (int(w * skala), int(h * skala)),
                         interpolation=cv2.INTER_AREA)
    return img, skala


def weissabgleich(img):
    """Gray-World-Weißabgleich, damit Farbstiche der Lampe weniger stören."""
    f = img.astype(np.float32)
    mittel = f.reshape(-1, 3).mean(axis=0)
    f *= mittel.mean() / np.maximum(mittel, 1e-6)
    return np.clip(f, 0, 255).astype(np.uint8)


def schaerfemaske(grau, fenster, schwelle_rel):
    """Lokale Schärfe = geglättete |Laplace|-Energie. Bereiche oberhalb
    eines Anteils des Bild-Maximums gelten als scharf."""
    lap = cv2.Laplacian(grau.astype(np.float32), cv2.CV_32F, ksize=3)
    energie = cv2.blur(lap * lap, (fenster, fenster))
    energie = cv2.GaussianBlur(energie, (0, 0), fenster / 2)
    ref = np.percentile(energie, 99)
    maske = (energie >= schwelle_rel * ref).astype(np.uint8)
    maske = cv2.morphologyEx(maske, cv2.MORPH_CLOSE,
                             cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (fenster, fenster)))
    return maske.astype(bool), energie / (ref + 1e-9)


# ---------------------------------------------------------------- Erkennung
def finde_koepfe(img, min_r, max_r, schwelle):
    lab = cv2.cvtColor(img, cv2.COLOR_BGR2LAB)
    L = lab[:, :, 0]
    # Top-Hat hebt kleine helle Strukturen gegenüber dem Hintergrund hervor
    k = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (4 * max_r + 1, 4 * max_r + 1))
    tophat = cv2.morphologyEx(L, cv2.MORPH_TOPHAT, k).astype(np.float32) / 255.0
    sig_min = min_r / np.sqrt(2)
    sig_max = max_r / np.sqrt(2)
    blobs = blob_log(tophat, min_sigma=sig_min, max_sigma=sig_max,
                     num_sigma=8, threshold=schwelle, overlap=0.3)
    return [(int(x), int(y), max(float(s) * np.sqrt(2), 2.0)) for y, x, s in blobs]


def ist_rund(tophat_u8, x, y, r, min_rund):
    """Prüft, ob die helle Struktur am Kandidaten rund (Kopf) und nicht
    länglich (Blütenhaar, Stiel, Härchen) ist."""
    h, w = tophat_u8.shape
    rr = int(round(2.2 * r)) + 2
    y0, y1 = max(0, y - rr), min(h, y + rr + 1)
    x0, x1 = max(0, x - rr), min(w, x + rr + 1)
    patch = tophat_u8[y0:y1, x0:x1]
    if patch.size < 25:
        return False, 0.0
    _, bw = cv2.threshold(patch, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
    n, lab = cv2.connectedComponents(bw)
    cy, cx = y - y0, x - x0
    lbl = lab[cy, cx]
    if lbl == 0:
        return False, 0.0
    comp = (lab == lbl).astype(np.uint8)
    cnts, _ = cv2.findContours(comp, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    c = max(cnts, key=cv2.contourArea)
    A = cv2.contourArea(c)
    P = cv2.arcLength(c, True)
    if A < 6 or P == 0:
        return False, 0.0
    rund = float(4 * np.pi * A / (P * P))
    # Länglichkeit über Hauptachsen
    if len(c) >= 5:
        (_, _), (ma, MA), _ = cv2.fitEllipse(c)
        verh = min(ma, MA) / max(ma, MA, 1e-6)
    else:
        verh = 1.0
    return (rund >= min_rund and verh >= 0.45), rund


# ---------------------------------------------------------------- Einstufung
def messe_kopf(lab, x, y, r):
    h, w = lab.shape[:2]
    rr = max(int(round(r)), 2)
    y0, y1 = max(0, y - rr), min(h, y + rr + 1)
    x0, x1 = max(0, x - rr), min(w, x + rr + 1)
    yy, xx = np.ogrid[y0:y1, x0:x1]
    innen = (xx - x) ** 2 + (yy - y) ** 2 <= (0.8 * rr) ** 2
    patch = lab[y0:y1, x0:x1].astype(np.float32)
    px = patch[innen]
    if px.shape[0] < 5:
        return None
    L = px[:, 0] * 100 / 255
    a = px[:, 1] - 128
    b = px[:, 2] - 128
    # Glanzpunkte (oberste 10 % Helligkeit) für die Farbe ignorieren
    koerper = L < np.percentile(L, 90)
    if koerper.sum() < 3:
        koerper = np.ones_like(L, bool)
    # lokaler Hintergrund: Ring um den Kopf
    ring = ((xx - x) ** 2 + (yy - y) ** 2 > (1.3 * rr) ** 2) & \
           ((xx - x) ** 2 + (yy - y) ** 2 <= (1.8 * rr) ** 2)
    yb0, yb1 = max(0, y - 2 * rr), min(h, y + 2 * rr + 1)
    xb0, xb1 = max(0, x - 2 * rr), min(w, x + 2 * rr + 1)
    yyb, xxb = np.ogrid[yb0:yb1, xb0:xb1]
    ringb = ((xxb - x) ** 2 + (yyb - y) ** 2 > (1.3 * rr) ** 2) & \
            ((xxb - x) ** 2 + (yyb - y) ** 2 <= (1.9 * rr) ** 2)
    bg = lab[yb0:yb1, xb0:xb1].astype(np.float32)[ringb]
    L_bg = float(np.median(bg[:, 0]) * 100 / 255) if len(bg) else float(np.median(L))
    b_bg = float(np.median(bg[:, 2]) - 128) if len(bg) else 0.0
    return {
        "L": float(np.median(L[koerper])),
        "L_std": float(np.std(L)),
        "a": float(np.median(a[koerper])),
        "b": float(np.median(b[koerper])),
        "chroma": float(np.hypot(np.median(a[koerper]), np.median(b[koerper]))),
        "kontrast_bg": float(np.median(L[koerper]) - L_bg),
        "b_rel": float(np.median(b[koerper]) - b_bg),
    }


def stufe_ein(m, p):
    """Regelbasierte Einstufung. Schwellen über Parameter p anpassbar."""
    # Bernstein: warmer Farbton (b* deutlich positiv, a* nicht stark negativ)
    if m["b"] >= p.amber_b and m["a"] >= p.amber_a_min and m["b_rel"] >= p.amber_b_rel:
        return "bernstein"
    # Milchig: hell, opak (heller als Umgebung), innen eher gleichmäßig, farbarm
    opak = m["kontrast_bg"] >= p.milchig_kontrast
    hell = m["L"] >= p.milchig_L
    gleichmaessig = m["L_std"] <= p.milchig_std
    farbarm = m["chroma"] <= p.milchig_chroma
    punkte = sum([opak, hell, gleichmaessig, farbarm])
    if punkte >= 3:
        return "milchig"
    return "klar"


# ---------------------------------------------------------------- Hauptablauf
def werte_aus(pfad, p, ausgabe_ordner):
    img, skala = lade_bild(pfad, p.max_kante)
    if p.weissabgleich:
        img_k = weissabgleich(img)
    else:
        img_k = img
    lab = cv2.cvtColor(img_k, cv2.COLOR_BGR2LAB)
    grau = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)

    min_r = max(2, int(p.min_radius * skala)) if p.min_radius else max(3, int(round(min(img.shape[:2]) / 160)))
    max_r = max(min_r + 2, int(p.max_radius * skala)) if p.max_radius else min_r * 4

    if p.kein_schaerfefilter:
        maske = np.ones(grau.shape, bool)
        schaerfe = np.ones(grau.shape, np.float32)
    else:
        maske, schaerfe = schaerfemaske(grau, fenster=max(15, 4 * max_r), schwelle_rel=p.schaerfe)

    kandidaten = finde_koepfe(img_k, min_r, max_r, p.erkennung)
    L8 = lab[:, :, 0]
    kth = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (4 * max_r + 1, 4 * max_r + 1))
    tophat_u8 = cv2.morphologyEx(L8, cv2.MORPH_TOPHAT, kth)
    koepfe = []
    verworfen_form = 0
    for x, y, r in kandidaten:
        if not maske[y, x]:
            continue
        ok, rund = ist_rund(tophat_u8, x, y, r, p.min_rundheit)
        if not ok:
            verworfen_form += 1
            continue
        m = messe_kopf(lab, x, y, r)
        if m is None:
            continue
        m.update({"x": round(x / skala), "y": round(y / skala),
                  "radius_px": round(r / skala, 1),
                  "schaerfe": round(float(schaerfe[y, x]), 3),
                  "klasse": stufe_ein(m, p)})
        koepfe.append(m)

    n = len(koepfe)
    zaehl = {k: sum(1 for c in koepfe if c["klasse"] == k) for k in FARBEN}
    proz = {k: (100.0 * v / n if n else 0.0) for k, v in zaehl.items()}

    # --- Ausgaben
    name = os.path.splitext(os.path.basename(pfad))[0]
    os.makedirs(ausgabe_ordner, exist_ok=True)

    vis = img.copy()
    if not p.kein_schaerfefilter:
        dunkel = (vis * 0.45).astype(np.uint8)
        vis[~maske] = dunkel[~maske]
    for c in koepfe:
        x, y, r = int(c["x"] * skala), int(c["y"] * skala), int(round(c["radius_px"] * skala))
        cv2.circle(vis, (x, y), max(r, 3), FARBEN[c["klasse"]], 2, cv2.LINE_AA)
        if p.debug:
            cv2.putText(vis, f'L{c["L"]:.0f} b{c["b"]:.0f}/{c["b_rel"]:.0f} k{c["kontrast_bg"]:.0f}',
                        (x + r, y), cv2.FONT_HERSHEY_SIMPLEX, 0.3, (0, 0, 255), 1)
    legende = [f"Koepfe: {n}"] + [f"{k}: {zaehl[k]} ({proz[k]:.0f} %)" for k in FARBEN]
    cv2.rectangle(vis, (8, 8), (300, 30 + 26 * len(legende)), (0, 0, 0), -1)
    for i, t in enumerate(legende):
        farbe = (255, 255, 255) if i == 0 else FARBEN[list(FARBEN)[i - 1]]
        cv2.putText(vis, t, (18, 34 + 26 * i), cv2.FONT_HERSHEY_SIMPLEX, 0.7, farbe, 2, cv2.LINE_AA)
    cv2.imwrite(os.path.join(ausgabe_ordner, f"{name}_markiert.jpg"), vis,
                [cv2.IMWRITE_JPEG_QUALITY, 92])

    felder = ["x", "y", "radius_px", "klasse", "L", "L_std", "a", "b", "b_rel", "chroma",
              "kontrast_bg", "schaerfe"]
    with open(os.path.join(ausgabe_ordner, f"{name}_koepfe.csv"), "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=felder, delimiter=";")
        w.writeheader()
        for c in koepfe:
            w.writerow({k: (round(c[k], 2) if isinstance(c[k], float) else c[k]) for k in felder})

    anteil_scharf = float(maske.mean() * 100)
    return {"bild": os.path.basename(pfad), "koepfe": n, "verworfen_laenglich": verworfen_form, **{f"n_{k}": v for k, v in zaehl.items()},
            **{f"proz_{k}": round(v, 1) for k, v in proz.items()},
            "scharfer_bildanteil_proz": round(anteil_scharf, 1),
            "radius_bereich_px": [round(min_r / skala), round(max_r / skala)]}


def main():
    ap = argparse.ArgumentParser(description="Trichomköpfe zählen und nach Reife einstufen.")
    ap.add_argument("bilder", nargs="+")
    ap.add_argument("--out", default="trichom_ergebnisse", help="Ausgabeordner")
    ap.add_argument("--max-kante", type=int, default=1600, help="Bild intern auf diese Kantenlänge verkleinern")
    ap.add_argument("--min-radius", type=float, help="kleinster Kopfradius in Pixeln (Originalbild)")
    ap.add_argument("--max-radius", type=float, help="größter Kopfradius in Pixeln (Originalbild)")
    ap.add_argument("--erkennung", type=float, default=0.03, help="LoG-Schwelle (kleiner = mehr Köpfe)")
    ap.add_argument("--schaerfe", type=float, default=0.12, help="Schärfeschwelle relativ zum Maximum")
    ap.add_argument("--kein-schaerfefilter", action="store_true")
    ap.add_argument("--weissabgleich", action="store_true",
                    help="Gray-World-Weißabgleich (nur bei farbneutralem Bildinhalt sinnvoll)")
    ap.add_argument("--min-rundheit", type=float, default=0.5, help="Mindest-Rundheit 0..1 (filtert Haare/Stiele)")
    ap.add_argument("--debug", action="store_true", help="Messwerte im Bild anzeigen")
    # Einstufungsschwellen (Lab: L 0-100, a/b ca. -128..127)
    ap.add_argument("--amber-b", type=float, default=22, help="b*-Mindestwert für bernstein")
    ap.add_argument("--amber-a-min", type=float, default=-4, help="a*-Mindestwert für bernstein")
    ap.add_argument("--amber-b-rel", type=float, default=8, help="b* mind. so viel über Umgebung")
    ap.add_argument("--milchig-L", type=float, default=72, help="Mindesthelligkeit milchig")
    ap.add_argument("--milchig-kontrast", type=float, default=8, help="Mindest-Helligkeitsvorsprung zur Umgebung")
    ap.add_argument("--milchig-std", type=float, default=11, help="max. Helligkeitsstreuung im Kopf")
    ap.add_argument("--milchig-chroma", type=float, default=14, help="max. Farbsättigung milchig")
    p = ap.parse_args()

    ergebnisse = [werte_aus(b, p, p.out) for b in p.bilder]
    for e in ergebnisse:
        print(f'\n{e["bild"]}: {e["koepfe"]} Köpfe im scharfen Bereich '
              f'({e["scharfer_bildanteil_proz"]} % des Bildes)')
        for k in FARBEN:
            print(f'  {k:10s} {e["n_"+k]:5d}  {e["proz_"+k]:5.1f} %')
    with open(os.path.join(p.out, "zusammenfassung.json"), "w") as f:
        json.dump(ergebnisse, f, ensure_ascii=False, indent=2)
    print(f"\nErgebnisse in: {p.out}/")


if __name__ == "__main__":
    main()
