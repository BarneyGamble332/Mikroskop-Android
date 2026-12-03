"""Prototyp der Android-Erkennung: nur OpenCV-Funktionen, die es auch in der
OpenCV-Java-API gibt. Dient als Referenz für Detector.kt."""
import sys, cv2, numpy as np

P = dict(maxKante=1280, minRFrac=1/160, maxRFak=4, schaerfe=0.12, minRund=0.5,
         thLevel=0.35, amberB=22, amberA=-4, amberBRel=8,
         milchL=72, milchKontrast=8, milchStd=11, milchChroma=14)

def analyse(img, p=P):
    h, w = img.shape[:2]
    s = min(1.0, p["maxKante"] / max(h, w))
    if s < 1: img = cv2.resize(img, (int(w*s), int(h*s)), interpolation=cv2.INTER_AREA)
    h, w = img.shape[:2]
    lab = cv2.cvtColor(img, cv2.COLOR_BGR2LAB)
    L = lab[:, :, 0]
    minR = max(3, round(min(h, w) * p["minRFrac"])); maxR = minR * p["maxRFak"]
    # Schärfe
    fen = max(15, 4 * maxR) | 1
    lap = cv2.Laplacian(cv2.cvtColor(img, cv2.COLOR_BGR2GRAY).astype(np.float32), cv2.CV_32F, ksize=3)
    en = cv2.blur(lap * lap, (fen, fen)); en = cv2.GaussianBlur(en, (0, 0), fen / 2)
    ref = float(np.percentile(en, 99))  # Android: Histogramm-Perzentil
    mask = (en >= p["schaerfe"] * ref).astype(np.uint8)
    # Top-Hat + Schwelle
    k = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (4*maxR+1, 4*maxR+1))
    th = cv2.morphologyEx(L, cv2.MORPH_TOPHAT, k)
    thr = p["thLevel"] * float(np.percentile(th, 99.5))
    _, bw = cv2.threshold(th, thr, 255, cv2.THRESH_BINARY)
    bw = cv2.morphologyEx(bw, cv2.MORPH_OPEN, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (3, 3)))
    # Distanztransformation -> Kopfmittelpunkte (trennt sich berührende Köpfe)
    dt = cv2.distanceTransform(bw, cv2.DIST_L2, 5)
    dil = cv2.dilate(dt, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2*minR+1, 2*minR+1)))
    peaks = np.argwhere((dt >= dil) & (dt >= 0.6 * minR) & (dt <= maxR))
    cand = sorted([(float(dt[y, x]), x, y) for y, x in peaks], reverse=True)
    kept = []
    for r, x, y in cand:
        if all((x-a)**2 + (y-b)**2 > (0.9*max(r, rr))**2 for rr, a, b in kept):
            kept.append((r, x, y))
    res = []
    n_cc, cc = cv2.connectedComponents(bw)
    for r, x, y in kept:
        if not mask[y, x]: continue
        rr = r * 1.15
        # Rundheit der Komponente lokal (Ausschnitt 2.2 r)
        R = int(2.2*rr) + 2
        y0, y1, x0, x1 = max(0, y-R), min(h, y+R+1), max(0, x-R), min(w, x+R+1)
        comp = (cc[y0:y1, x0:x1] == cc[y, x]).astype(np.uint8)
        cnts, _ = cv2.findContours(comp, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
        c = max(cnts, key=cv2.contourArea); A = cv2.contourArea(c); Pm = cv2.arcLength(c, True)
        if A < 6 or Pm == 0: continue
        rund = 4*np.pi*A/(Pm*Pm)
        verh = 1.0
        if len(c) >= 5:
            (_, _), (a1, a2), _ = cv2.fitEllipse(c); verh = min(a1, a2)/max(a1, a2, 1e-6)
        # Bei großen Klumpen (mehrere Köpfe) Rundheit nicht streng prüfen
        klumpen = A > 2.5 * np.pi * rr * rr
        if not klumpen and (rund < p["minRund"] or verh < 0.45): continue
        m = messe(lab, x, y, rr)
        if m is None: continue
        m["klasse"] = stufe(m, p); m.update(x=x/s, y=y/s, r=rr/s)
        res.append(m)
    return res, mask, s

def messe(lab, x, y, r):
    h, w = lab.shape[:2]; R = max(int(round(r)), 2)
    y0, y1, x0, x1 = max(0, y-2*R), min(h, y+2*R+1), max(0, x-2*R), min(w, x+2*R+1)
    yy, xx = np.ogrid[y0:y1, x0:x1]; d2 = (xx-x)**2 + (yy-y)**2
    patch = lab[y0:y1, x0:x1].astype(np.float32)
    inn = patch[d2 <= (0.8*R)**2]; ring = patch[(d2 > (1.3*R)**2) & (d2 <= (1.9*R)**2)]
    if len(inn) < 5: return None
    L = inn[:, 0]*100/255; a = inn[:, 1]-128; b = inn[:, 2]-128
    body = L < np.percentile(L, 90)
    if body.sum() < 3: body[:] = True
    Lb = np.median(ring[:, 0])*100/255 if len(ring) else np.median(L)
    bb = np.median(ring[:, 2])-128 if len(ring) else 0
    am, bm = np.median(a[body]), np.median(b[body])
    return dict(L=float(np.median(L[body])), Lstd=float(L.std()), a=float(am), b=float(bm),
                chroma=float(np.hypot(am, bm)), kontrast=float(np.median(L[body])-Lb), brel=float(bm-bb))

def stufe(m, p):
    if m["b"] >= p["amberB"] and m["a"] >= p["amberA"] and m["brel"] >= p["amberBRel"]: return "bernstein"
    pk = (m["kontrast"] >= p["milchKontrast"]) + (m["L"] >= p["milchL"]) + (m["Lstd"] <= p["milchStd"]) + (m["chroma"] <= p["milchChroma"])
    return "milchig" if pk >= 3 else "klar"

if __name__ == "__main__":
    img = cv2.imread(sys.argv[1]); res, mask, s = analyse(img)
    from collections import Counter; c = Counter(r["klasse"] for r in res); n = len(res)
    print(n, {k: f"{v} ({100*v/n:.0f}%)" for k, v in c.items()})
    vis = img.copy()
    col = {"klar": (255, 200, 0), "milchig": (255, 255, 255), "bernstein": (0, 140, 255)}
    for r in res: cv2.circle(vis, (int(r["x"]), int(r["y"])), int(r["r"]), col[r["klasse"]], 2)
    cv2.imwrite(sys.argv[2], cv2.resize(vis, None, fx=0.6, fy=0.6))
