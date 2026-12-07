#!/usr/bin/env python3
"""TrichomScope für Linux – zeigt die Daten der Handy-App (Kalender, Pflanzen, Auswertung, Überwachung).

Daten kommen per „Abgleichen“ vom Handy (Bildschirm „PC-Abgleich“ in der App), verschlüsselt und nur
für gekoppelte PCs. Ablage: ~/TrichomScope/Bilder/<Pflanze>/ und ~/TrichomScope/.daten/
"""
import datetime as dt
import json
import os
import socket
import subprocess
import sys
from pathlib import Path

from PySide6.QtCore import QObject, QRectF, QSize, Qt, QThread, QTimer, Signal, QPointF
from PySide6.QtGui import (QColor, QFont, QIcon, QImageReader, QPainter, QPainterPath, QPen,
                           QPixmap)
from PySide6.QtWidgets import (QApplication, QComboBox, QDialog, QFrame, QGraphicsPixmapItem,
                               QGraphicsScene, QGraphicsView, QHBoxLayout, QLabel, QLineEdit, QListWidget,
                               QListWidgetItem, QMainWindow, QMenu, QMessageBox, QPushButton, QScrollArea,
                               QSplitter, QTabWidget, QTextBrowser, QToolButton, QVBoxLayout, QWidget)

import ts_abgleich as ab
import ts_daten as td

VERSION = "1.0"
HIER = Path(getattr(sys, "_MEIPASS", Path(__file__).parent))

STIL = f"""
QWidget {{ background: {td.HG}; color: {td.TEXT}; font-size: 10.5pt; }}
QTabWidget::pane {{ border: 0; }}
QTabBar::tab {{ background: {td.FLAECHE}; color: {td.TEXT2}; padding: 9px 22px; margin-right: 2px;
               border-top-left-radius: 8px; border-top-right-radius: 8px; }}
QTabBar::tab:selected {{ color: {td.AKZENT}; background: #223024; }}
QPushButton, QToolButton {{ background: {td.FLAECHE}; border: 1px solid #2C3A2D; border-radius: 8px; padding: 7px 14px; }}
QPushButton:hover, QToolButton:hover {{ border-color: {td.AKZENT}; }}
QPushButton#haupt {{ background: {td.AKZENT}; color: #0F1410; font-weight: bold; }}
QPushButton:checked {{ border-color: {td.AKZENT}; color: {td.AKZENT}; }}
QListWidget, QTextBrowser, QLineEdit, QComboBox {{ background: {td.FLAECHE}; border: 1px solid #2C3A2D; border-radius: 8px; }}
QListWidget::item {{ padding: 4px; }}
QListWidget::item:selected {{ background: #2A3A2B; color: {td.TEXT}; }}
QLabel#zweit {{ color: {td.TEXT2}; }}
QScrollBar {{ background: {td.HG}; }}
QMenu {{ background: {td.FLAECHE}; }}
QMenu::item:selected {{ background: #2A3A2B; }}
"""


def zweit(text=""):
    l = QLabel(text)
    l.setObjectName("zweit")
    l.setWordWrap(True)
    return l


# ---------------------------------------------------------------- Vorschaubilder
_vorschau = {}


def vorschau(pfad, kante=96):
    if not pfad:
        return None
    k = (str(pfad), kante)
    if k in _vorschau:
        return _vorschau[k]
    r = QImageReader(str(pfad))
    r.setAutoTransform(True)
    g = r.size()
    if g.isValid() and g.width() > 0:
        s = kante / max(g.width(), g.height())
        r.setScaledSize(QSize(max(1, int(g.width() * s)), max(1, int(g.height() * s))))
    img = r.read()
    px = QPixmap.fromImage(img) if not img.isNull() else None
    _vorschau[k] = px
    return px


# ---------------------------------------------------------------- Bildanzeige mit Zoom
class ZoomBild(QGraphicsView):
    def __init__(self):
        super().__init__()
        self.setScene(QGraphicsScene(self))
        self.item = QGraphicsPixmapItem()
        self.item.setTransformationMode(Qt.SmoothTransformation)
        self.scene().addItem(self.item)
        self.setDragMode(QGraphicsView.ScrollHandDrag)
        self.setTransformationAnchor(QGraphicsView.AnchorUnderMouse)
        self.setBackgroundBrush(QColor("#000000"))
        self.setFrameShape(QFrame.NoFrame)
        self._passend = True

    def zeige(self, pfad):
        px = QPixmap()
        if pfad:
            r = QImageReader(str(pfad))
            r.setAutoTransform(True)
            img = r.read()
            if not img.isNull():
                px = QPixmap.fromImage(img)
        self.item.setPixmap(px)
        self.scene().setSceneRect(QRectF(px.rect()))
        self._passend = True
        self.einpassen()

    def einpassen(self):
        if not self.item.pixmap().isNull():
            self.fitInView(self.item, Qt.KeepAspectRatio)

    def resizeEvent(self, e):
        super().resizeEvent(e)
        if self._passend:
            self.einpassen()

    def wheelEvent(self, e):
        f = 1.25 if e.angleDelta().y() > 0 else 0.8
        self._passend = False
        self.scale(f, f)

    def mouseDoubleClickEvent(self, e):
        self._passend = True
        self.einpassen()


# ---------------------------------------------------------------- Hintergrundarbeit
class Arbeiter(QObject):
    fortschritt = Signal(str)
    fertig = Signal(object)
    fehler = Signal(str)

    def __init__(self, f):
        super().__init__()
        self.f = f

    def los(self):
        try:
            self.fertig.emit(self.f(self.fortschritt.emit))
        except ab.AbgleichFehler as e:
            self.fehler.emit(str(e))
        except Exception as e:  # noqa
            self.fehler.emit(f"{type(e).__name__}: {e}")


def im_hintergrund(eltern, f, fertig, fehler, fortschritt=None):
    t = QThread(eltern)
    a = Arbeiter(f)
    a.moveToThread(t)
    t.started.connect(a.los)
    a.fertig.connect(fertig)
    a.fehler.connect(fehler)
    if fortschritt:
        a.fortschritt.connect(fortschritt)
    a.fertig.connect(t.quit)
    a.fehler.connect(t.quit)
    t.finished.connect(a.deleteLater)
    t.finished.connect(t.deleteLater)
    eltern._laufend = getattr(eltern, "_laufend", []) + [(t, a)]
    t.start()


# ---------------------------------------------------------------- Kopplung
class KoppelDialog(QDialog):
    def __init__(self, eltern):
        super().__init__(eltern)
        self.setWindowTitle("Mit dem Handy koppeln")
        self.setMinimumWidth(480)
        self.ergebnis = None
        v = QVBoxLayout(self)
        v.addWidget(zweit("1. Am Handy in TrichomScope: ⚙ Einstellungen → „💻 PC-Abgleich“ öffnen.\n"
                          "2. Hier das Handy wählen (oder die angezeigte Adresse eintragen) und „Koppeln“ drücken.\n"
                          "3. Am Handy erscheint ein Code – nur bestätigen, wenn er mit dem Code hier übereinstimmt."))
        self.liste = QListWidget()
        self.liste.setMaximumHeight(110)
        self.liste.itemClicked.connect(lambda it: self.adresse.setText(it.data(Qt.UserRole)))
        v.addWidget(self.liste)
        z = QHBoxLayout()
        self.adresse = QLineEdit()
        self.adresse.setPlaceholderText("Adresse, z. B. 192.168.178.42:8766")
        z.addWidget(self.adresse, 1)
        b = QPushButton("🔍 Suchen")
        b.clicked.connect(self.suchen)
        z.addWidget(b)
        v.addLayout(z)
        self.pcname = QLineEdit(socket.gethostname())
        z2 = QHBoxLayout()
        z2.addWidget(QLabel("Name dieses PCs:"))
        z2.addWidget(self.pcname, 1)
        v.addLayout(z2)
        self.code = QLabel("")
        self.code.setAlignment(Qt.AlignCenter)
        self.code.setStyleSheet(f"color: {td.AKZENT}; font-size: 30pt; font-weight: bold; letter-spacing: 4px;")
        v.addWidget(self.code)
        self.info = zweit("")
        v.addWidget(self.info)
        knoepfe = QHBoxLayout()
        self.los = QPushButton("Koppeln")
        self.los.setObjectName("haupt")
        self.los.clicked.connect(self.koppeln)
        knoepfe.addStretch(1)
        zu = QPushButton("Schließen")
        zu.clicked.connect(self.reject)
        knoepfe.addWidget(zu)
        knoepfe.addWidget(self.los)
        v.addLayout(knoepfe)
        alt = ab.kopplung_laden()
        if alt:
            self.adresse.setText(alt.get("adresse", ""))
        QTimer.singleShot(100, self.suchen)

    def suchen(self):
        self.info.setText("Suche im WLAN …")
        im_hintergrund(self, lambda _p: ab.suche(3.0), self._gefunden, lambda e: self.info.setText(e))

    def _gefunden(self, l):
        self.liste.clear()
        for name, a in l:
            it = QListWidgetItem(f"📱 {name}   ({a})")
            it.setData(Qt.UserRole, a)
            self.liste.addItem(it)
        if l and not self.adresse.text():
            self.adresse.setText(l[0][1])
        self.info.setText("Gefunden: %d" % len(l) if l else
                          "Kein Handy gefunden – ist „PC-Abgleich“ am Handy offen? Adresse sonst von Hand eintragen.")

    def koppeln(self):
        a = self.adresse.text().strip()
        if not a:
            self.info.setText("Bitte Adresse eintragen oder ein Handy wählen.")
            return
        if ":" not in a:
            a += f":{ab.PORT}"
        name = self.pcname.text().strip() or "PC"
        self.los.setEnabled(False)
        self.info.setText("Verbinde …")

        def schritt1(_p):
            return ab.koppeln_start(a, name)

        def weiter(r):
            v, token, nonce, code, fp = r
            self.code.setText(f"{code[:3]} {code[3:]}")
            self.info.setText("Am Handy erscheint jetzt ein Code. Nur bestätigen, wenn er genau so lautet.\n"
                              f"Fingerabdruck des Handys: {ab.fingerabdruck_text(fp)}\nWarte auf Bestätigung …")
            im_hintergrund(self, lambda _p: ab.koppeln_ende(v, token, fp, a), self._gekoppelt, self._fehler)

        im_hintergrund(self, schritt1, weiter, self._fehler)

    def _gekoppelt(self, k):
        self.ergebnis = k
        QMessageBox.information(self, "Gekoppelt", "Das Handy ist gekoppelt. Ab jetzt reicht „Abgleichen“.")
        self.accept()

    def _fehler(self, e):
        self.code.setText("")
        self.info.setText(e)
        self.los.setEnabled(True)


# ---------------------------------------------------------------- Kalender
class MonatsKalender(QWidget):
    tag_gewaehlt = Signal(object)

    def __init__(self):
        super().__init__()
        self.stand = None
        heute = dt.date.today()
        self.monat = dt.date(heute.year, heute.month, 1)
        self.auswahl = heute
        self.setMinimumHeight(420)

    def setze(self, stand):
        self.stand = stand
        self.update()

    def blaettern(self, d):
        m = self.monat.month - 1 + d
        self.monat = dt.date(self.monat.year + m // 12, m % 12 + 1, 1)
        self.update()

    def _raster(self):
        start = self.monat - dt.timedelta(days=self.monat.weekday())
        w = self.width() / 7
        h = (self.height() - 26) / 6
        return start, w, h

    def mousePressEvent(self, e):
        start, w, h = self._raster()
        sp = int(e.position().x() // w)
        ze = int((e.position().y() - 26) // h)
        if 0 <= sp < 7 and 0 <= ze < 6:
            self.auswahl = start + dt.timedelta(days=ze * 7 + sp)
            self.tag_gewaehlt.emit(self.auswahl)
            self.update()

    def paintEvent(self, _e):
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        start, w, h = self._raster()
        heute = dt.date.today()
        p.setPen(QColor(td.TEXT2))
        for i, n in enumerate(["Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"]):
            p.drawText(QRectF(i * w, 0, w, 24), Qt.AlignCenter, n)
        pflanzen = (self.stand or {}).get("pflanzen", [])
        kz = td.kuerzel(pflanzen)
        klein = QFont(self.font())
        klein.setPointSizeF(8)
        normal = QFont(self.font())
        for ze in range(6):
            for sp in range(7):
                tag = start + dt.timedelta(days=ze * 7 + sp)
                r = QRectF(sp * w + 2, 26 + ze * h + 2, w - 4, h - 4)
                im_monat = tag.month == self.monat.month
                p.setPen(Qt.NoPen)
                p.setBrush(QColor("#223024" if tag == self.auswahl else (td.FLAECHE if im_monat else "#131913")))
                p.drawRoundedRect(r, 6, 6)
                if tag == heute:
                    p.setPen(QPen(QColor(td.AKZENT), 2))
                    p.setBrush(Qt.NoBrush)
                    p.drawRoundedRect(r, 6, 6)
                p.setFont(normal)
                p.setPen(QColor(td.TEXT if im_monat else "#506050"))
                p.drawText(r.adjusted(6, 3, -4, 0), Qt.AlignLeft | Qt.AlignTop, str(tag.day))
                # Pflanzen-Balken (nur bis heute, ohne Lagerung)
                y = r.top() + 22
                bh = min(16.0, (r.height() - 38) / max(1, len(pflanzen)))
                symbole = ""
                for pf in pflanzen:
                    ph = td.phase_am(pf, tag)
                    if ph and tag <= heute and ph[0] != "lagerung" and bh >= 4:
                        p.setPen(Qt.NoPen)
                        p.setBrush(QColor(ph[3]))
                        links = sp == 0 or ph[4] == 1
                        p.drawRoundedRect(QRectF(r.left() + (2 if links else -4), y, r.width() - (2 if links else -6), bh - 2), 3, 3)
                        if (links or (ph[4] - 1) % 7 == 0) and bh >= 11:
                            p.setPen(QColor("#0F1410"))
                            p.setFont(klein)
                            p.drawText(QRectF(r.left() + 5, y, r.width() - 6, bh - 2), Qt.AlignVCenter | Qt.AlignLeft,
                                       f"{kz.get(pf['name'], '')} {td.phasen_woche(ph[2], ph[4])}")
                    y += bh
                    for n in pf.get("notizen", []):
                        if n.get("tag") == tag.isoformat():
                            symbole += td.NOTIZARTEN.get(n.get("art"), td.NOTIZARTEN["SONSTIGES"])[0]
                if symbole:
                    p.setFont(klein)
                    p.setPen(QColor(td.TEXT))
                    p.drawText(r.adjusted(4, 0, -3, -2), Qt.AlignRight | Qt.AlignBottom, symbole[:8])
        p.end()


class KalenderSeite(QWidget):
    def __init__(self):
        super().__init__()
        self.stand = None
        v = QVBoxLayout(self)
        kopf = QHBoxLayout()
        zur = QPushButton("◀")
        vor = QPushButton("▶")
        heute = QPushButton("Heute")
        self.titel = QLabel()
        self.titel.setStyleSheet("font-size: 15pt;")
        kopf.addWidget(zur)
        kopf.addWidget(self.titel, 1, Qt.AlignCenter)
        kopf.addWidget(heute)
        kopf.addWidget(vor)
        v.addLayout(kopf)
        self.kal = MonatsKalender()
        v.addWidget(self.kal, 3)
        self.legende = zweit()
        v.addWidget(self.legende)
        self.details = QTextBrowser()
        self.details.setMaximumHeight(170)
        v.addWidget(self.details, 1)
        zur.clicked.connect(lambda: self._blaettern(-1))
        vor.clicked.connect(lambda: self._blaettern(1))
        heute.clicked.connect(self._heute)
        self.kal.tag_gewaehlt.connect(self.zeige_tag)
        self._titel()

    def _titel(self):
        monate = ["Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober",
                  "November", "Dezember"]
        self.titel.setText(f"{monate[self.kal.monat.month - 1]} {self.kal.monat.year}")

    def _blaettern(self, d):
        self.kal.blaettern(d)
        self._titel()

    def _heute(self):
        h = dt.date.today()
        self.kal.monat = dt.date(h.year, h.month, 1)
        self.kal.auswahl = h
        self.kal.update()
        self._titel()
        self.zeige_tag(h)

    def setze(self, stand):
        self.stand = stand
        self.kal.setze(stand)
        pfl = (stand or {}).get("pflanzen", [])
        kz = td.kuerzel(pfl)
        teile = [f"{kz[p['name']]} = {p['name']}" for p in pfl]
        teile += [f"<span style='color:{f}'>■</span> {a}" for _, a, _, f in td.PHASEN[:3]]
        teile += [f"{s} {a}" for s, a in td.NOTIZARTEN.values()]
        self.legende.setText(" · ".join(teile))
        self.legende.setTextFormat(Qt.RichText)
        self.zeige_tag(self.kal.auswahl)

    def zeige_tag(self, tag):
        pfl = (self.stand or {}).get("pflanzen", [])
        html = f"<b>{tag.strftime('%d.%m.%Y')}</b><br>"
        for p in pfl:
            ph = td.phase_am(p, tag)
            notizen = [n for n in p.get("notizen", []) if n.get("tag") == tag.isoformat()]
            if not ph and not notizen:
                continue
            html += f"<br><b>{p['name']}</b>"
            if ph:
                html += f" – <span style='color:{ph[3]}'>{ph[1]} Tag {ph[4]}</span> ({td.phasen_woche(ph[2], ph[4])})"
            for n in notizen:
                s, a = td.NOTIZARTEN.get(n.get("art"), td.NOTIZARTEN["SONSTIGES"])
                html += f"<br>&nbsp;&nbsp;{s} {a}" + (f": {n['text']}" if n.get("text") else "")
        self.details.setHtml(html)


# ---------------------------------------------------------------- Pflanzen
class PflanzenSeite(QWidget):
    def __init__(self):
        super().__init__()
        self.stand = None
        h = QHBoxLayout(self)
        self.liste = QListWidget()
        self.liste.setMaximumWidth(260)
        self.liste.currentRowChanged.connect(self.zeige)
        h.addWidget(self.liste)
        self.text = QTextBrowser()
        h.addWidget(self.text, 1)

    def setze(self, stand):
        self.stand = stand
        akt = self.liste.currentRow()
        self.liste.clear()
        heute = dt.date.today()
        for p in (stand or {}).get("pflanzen", []):
            ph = td.phase_am(p, heute)
            self.liste.addItem(f"🌿 {p['name']}" + (f"   {td.phasen_woche(ph[2], ph[4])}" if ph else ""))
        if self.liste.count():
            self.liste.setCurrentRow(max(0, min(akt, self.liste.count() - 1)))

    def zeige(self, i):
        pfl = (self.stand or {}).get("pflanzen", [])
        if i < 0 or i >= len(pfl):
            self.text.setHtml("")
            return
        p = pfl[i]
        kz = td.kuerzel(pfl)
        heute = dt.date.today()
        ph = td.phase_am(p, heute)
        h = f"<h2 style='color:{td.AKZENT}'>{p['name']}</h2>"
        h += f"<p>Kürzel: <b>{kz.get(p['name'], '')}</b>"
        if ph:
            h += f" · aktuell <b style='color:{ph[3]}'>{ph[1]} Tag {ph[4]}</b> ({td.phasen_woche(ph[2], ph[4])})"
        h += "</p>"
        if p.get("beschreibung"):
            h += f"<p><i>{p['beschreibung']}</i></p>"
        h += "<h3>Phasen</h3><table cellpadding=3>"
        for schl, anz, _, farbe in td.PHASEN:
            d = td.datum(p.get(schl))
            h += f"<tr><td style='color:{farbe}'>■ {anz}</td><td>{'Tag 1 = ' + d.strftime('%d.%m.%Y') if d else '–'}</td></tr>"
        h += "</table>"
        ms = [m for m in (self.stand or {}).get("messungen", []) if m["pflanze"] == p["name"] and m.get("typ") != "foto"]
        if ms:
            m = max(ms, key=lambda x: x["zeit"])
            h += (f"<h3>Letzte Messung ({td.zeit(m['zeit']).strftime('%d.%m.%Y %H:%M')})</h3>"
                  f"<p><span style='color:{td.KLAR}'>klar {td.prozent(m, 'klar'):.0f} %</span> · "
                  f"milchig {td.prozent(m, 'milchig'):.0f} % · "
                  f"<span style='color:{td.BERNSTEIN}'>bernstein {td.prozent(m, 'bernstein'):.0f} %</span>"
                  f" · {m['n']} Köpfe · {len(ms)} Messungen insgesamt</p>")
        notizen = sorted(p.get("notizen", []), key=lambda n: n.get("tag", ""), reverse=True)
        h += "<h3>Notizen</h3>" + ("" if notizen else "<p>–</p>")
        for n in notizen:
            s, a = td.NOTIZARTEN.get(n.get("art"), td.NOTIZARTEN["SONSTIGES"])
            d = td.datum(n.get("tag"))
            ph2 = td.phase_am(p, d) if d else None
            h += (f"<p>{d.strftime('%d.%m.%Y') if d else ''} "
                  + (f"<span style='color:{td.TEXT2}'>({td.phasen_woche(ph2[2], ph2[4])})</span> " if ph2 else "")
                  + f"{s} <b>{a}</b>" + (f": {n['text']}" if n.get("text") else "") + "</p>")
        self.text.setHtml(h)


# ---------------------------------------------------------------- Auswertung
class VerlaufDiagramm(QWidget):
    gewaehlt = Signal(int)
    BALKEN = 58

    def __init__(self):
        super().__init__()
        self.ms = []
        self.setMinimumHeight(260)

    def setze(self, ms):
        self.ms = ms
        self.setMinimumWidth(max(400, 44 + len(ms) * self.BALKEN))
        self.update()

    def mousePressEvent(self, e):
        i = int((e.position().x() - 40) // self.BALKEN)
        if 0 <= i < len(self.ms):
            self.gewaehlt.emit(i)

    def paintEvent(self, _e):
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        o, u = 10, self.height() - 34
        if not self.ms:
            p.setPen(QColor(td.TEXT2))
            p.drawText(self.rect(), Qt.AlignCenter, "Noch keine Messungen")
            return
        klein = QFont(self.font())
        klein.setPointSizeF(8)
        p.setFont(klein)
        for g in (0, 25, 50, 75, 100):
            y = u - (u - o) * g / 100
            p.setPen(QColor(255, 255, 255, 40))
            p.drawLine(QPointF(36, y), QPointF(self.width(), y))
            p.setPen(QColor(td.TEXT2))
            p.drawText(QRectF(0, y - 8, 32, 16), Qt.AlignRight | Qt.AlignVCenter, f"{g}%")
        for i, m in enumerate(self.ms):
            x = 44 + i * self.BALKEN
            unten = u
            for schl, farbe, textfarbe in (("klar", td.KLAR, "#0A2832"), ("milchig", td.MILCHIG, "#0F1410"),
                                           ("bernstein", td.BERNSTEIN, "#0F1410")):
                pr = td.prozent(m, schl)
                hh = (u - o) * pr / 100
                if hh <= 0:
                    continue
                r = QRectF(x, unten - hh, self.BALKEN - 12, hh)
                p.setPen(Qt.NoPen)
                p.setBrush(QColor(farbe))
                p.drawRect(r)
                if hh > 13:
                    p.setPen(QColor(textfarbe))
                    p.drawText(r, Qt.AlignCenter, f"{pr:.0f}")
                unten -= hh
            z = td.zeit(m["zeit"])
            p.setPen(QColor(td.TEXT2))
            p.drawText(QRectF(x - 6, u + 2, self.BALKEN, 14), Qt.AlignCenter, z.strftime("%d.%m."))
            p.drawText(QRectF(x - 6, u + 15, self.BALKEN, 14), Qt.AlignCenter, f"n={m['n']}")
        p.end()


class KreisBild(ZoomBild):
    """Bild mit Erkennungskreisen; im Bearbeiten-Modus per Maus korrigierbar."""
    FARBEN = {"KLAR": td.KLAR, "MILCHIG": td.MILCHIG, "BERNSTEIN": td.BERNSTEIN}

    def __init__(self):
        super().__init__()
        self.koepfe = None
        self.s = 1.0
        self.bearbeitbar = False
        self.werkzeug = "MILCHIG"
        self.verlauf = []
        self.geaendert = lambda: None
        self._druck = None

    def setze_kreise(self, koepfe, bild_breite_erg):
        self.koepfe = koepfe
        w = self.item.pixmap().width()
        self.s = (w / bild_breite_erg) if (koepfe is not None and bild_breite_erg) else 1.0
        self.verlauf = []
        self.viewport().update()

    def drawForeground(self, p, rect):
        if not self.koepfe:
            return
        p.setRenderHint(QPainter.Antialiasing)
        for k in self.koepfe:
            if k.get("ign"):
                stift = QPen(QColor(150, 150, 150, 200), 1.5, Qt.DashLine)
            else:
                stift = QPen(QColor(self.FARBEN.get(k.get("k"), td.MILCHIG)), 2.2)
            stift.setCosmetic(True)
            p.setPen(stift)
            p.setBrush(Qt.NoBrush)
            p.drawEllipse(QPointF(k["x"] * self.s, k["y"] * self.s), k["r"] * self.s, k["r"] * self.s)

    def _naechster(self, x, y):
        best, bd = None, None
        for i, k in enumerate(self.koepfe or []):
            d = (k["x"] - x) ** 2 + (k["y"] - y) ** 2
            g = max(k["r"] * 1.6, 12)
            if d < g * g and (bd is None or d < bd):
                best, bd = i, d
        return best

    def _typ_radius(self):
        r = sorted(k["r"] for k in self.koepfe if not k.get("ign"))
        return r[len(r) // 2] if r else 10.0

    def _merke(self):
        self.verlauf.append(json.loads(json.dumps(self.koepfe)))
        self.verlauf = self.verlauf[-100:]

    def rueckgaengig(self):
        if self.verlauf:
            self.koepfe[:] = self.verlauf.pop()
            self.viewport().update()
            self.geaendert()

    def mousePressEvent(self, e):
        self._druck = (e.position(), e.button())
        super().mousePressEvent(e)

    def mouseReleaseEvent(self, e):
        super().mouseReleaseEvent(e)
        if not (self.bearbeitbar and self.koepfe is not None and self._druck):
            return
        start, knopf = self._druck
        self._druck = None
        if (e.position() - start).manhattanLength() > 5:
            return  # war ein Verschieben des Bildes
        pt = self.mapToScene(e.position().toPoint())
        x, y = pt.x() / self.s, pt.y() / self.s
        i = self._naechster(x, y)
        if knopf == Qt.RightButton:
            if i is None:
                return
            self._merke()
            self.koepfe[i]["ign"] = not self.koepfe[i].get("ign")
        elif i is not None:
            k = self.koepfe[i]
            self._merke()
            if self.werkzeug == "ENTFERNEN":
                k["ign"] = True
            else:
                if k.get("k") != self.werkzeug or k.get("ign"):
                    k["kor"] = True
                k["k"] = self.werkzeug
                k["ign"] = False
        else:
            if self.werkzeug == "ENTFERNEN":
                return
            self._merke()
            self.koepfe.append({"x": x, "y": y, "r": self._typ_radius(), "k": self.werkzeug, "ign": False,
                                "f": [0.0] * 7, "messen": True, "kor": True, "neu": True})
        self.viewport().update()
        self.geaendert()

    def wheelEvent(self, e):
        if self.bearbeitbar and self.koepfe is not None and e.modifiers() & Qt.ShiftModifier:
            d = e.angleDelta().y() or e.angleDelta().x()
            pt = self.mapToScene(e.position().toPoint())
            i = self._naechster(pt.x() / self.s, pt.y() / self.s)
            if i is not None and d:
                self._merke()
                k = self.koepfe[i]
                k["r"] = max(2.0, k["r"] * (1.08 if d > 0 else 1 / 1.08))
                k["messen"] = True
                self.viewport().update()
                self.geaendert()
            return
        super().wheelEvent(e)

    def keyPressEvent(self, e):
        if e.key() == Qt.Key_Z and e.modifiers() & Qt.ControlModifier:
            self.rueckgaengig()
            return
        tasten = {Qt.Key_1: "KLAR", Qt.Key_2: "MILCHIG", Qt.Key_3: "BERNSTEIN", Qt.Key_4: "ENTFERNEN"}
        if self.bearbeitbar and e.key() in tasten:
            self.werkzeug_gewaehlt(tasten[e.key()])
            return
        super().keyPressEvent(e)

    def werkzeug_gewaehlt(self, w):
        self.werkzeug = w


def bilder_text(n):
    return "1 bearbeitetes Bild" if n == 1 else f"{n} bearbeitete Bilder"


def zusammenfassung(alt, neu):
    um = entf = wieder = groesse = 0
    for i, k in enumerate(neu):
        if k.get("neu"):
            continue
        o = alt[i] if i < len(alt) else None
        if not o:
            continue
        if k.get("ign") and not o.get("ign"):
            entf += 1
        elif not k.get("ign") and o.get("ign"):
            wieder += 1
        elif not k.get("ign") and k.get("k") != o.get("k"):
            um += 1
        if abs(k["r"] - o["r"]) > 0.01 and not k.get("ign"):
            groesse += 1
    nach = sum(1 for k in neu if k.get("neu") and not k.get("ign"))
    teile = [f"{n} {t}" for n, t in ((um, "umgestuft"), (nach, "nachgetragen"), (entf, "entfernt"),
                                     (wieder, "wiederhergestellt"), (groesse, "Größe geändert")) if n]
    return ", ".join(teile)


class MessungDialog(QDialog):
    def __init__(self, fenster, m):
        super().__init__(fenster)
        self.fenster = fenster
        self.m = m
        z = td.zeit(m["zeit"])
        self.setWindowTitle(f"{m['pflanze']} – {z.strftime('%d.%m.%Y %H:%M')}")
        self.resize(1150, 800)
        v = QVBoxLayout(self)
        self.kopf = QLabel()
        self.kopf.setTextFormat(Qt.RichText)
        v.addWidget(self.kopf)
        # Werkzeugleiste (nur beim Bearbeiten)
        self.leiste_bearb = QWidget()
        wl = QHBoxLayout(self.leiste_bearb)
        wl.setContentsMargins(0, 0, 0, 0)
        self.werkzeuge = {}
        for schl, text, farbe in (("KLAR", "1 klar", td.KLAR), ("MILCHIG", "2 milchig", td.MILCHIG),
                                  ("BERNSTEIN", "3 bernstein", td.BERNSTEIN), ("ENTFERNEN", "4 entfernen", "#9DB09A")):
            b = QPushButton(text)
            b.setCheckable(True)
            b.setStyleSheet(f"QPushButton:checked {{ border: 2px solid {farbe}; color: {farbe}; }}")
            b.clicked.connect(lambda _=False, s=schl: self._werkzeug(s))
            wl.addWidget(b)
            self.werkzeuge[schl] = b
        zur = QPushButton("↶ Rückgängig")
        zur.clicked.connect(lambda: self.bild.rueckgaengig())
        wl.addWidget(zur)
        wl.addStretch(1)
        self.zaehler = QLabel()
        self.zaehler.setTextFormat(Qt.RichText)
        wl.addWidget(self.zaehler)
        abbr = QPushButton("✕ Abbrechen")
        abbr.clicked.connect(self._abbrechen)
        wl.addWidget(abbr)
        spei = QPushButton("✓ Speichern")
        spei.setObjectName("haupt")
        spei.clicked.connect(self._speichern)
        wl.addWidget(spei)
        v.addWidget(self.leiste_bearb)
        self.hilfe = zweit("Klick auf Kreis = Werkzeug anwenden · Klick daneben = Kopf nachtragen · Rechtsklick = entfernen/wiederherstellen · "
                           "Shift+Mausrad über Kreis = Größe · Mausrad = Zoom · Ziehen = verschieben · Tasten 1–4 = Werkzeug · Strg+Z")
        v.addWidget(self.hilfe)
        self.bild = KreisBild()
        self.bild.geaendert = self._zaehle
        self.bild.werkzeug_gewaehlt = self._werkzeug
        v.addWidget(self.bild, 1)
        unten = QHBoxLayout()
        self.text = zweit()
        unten.addWidget(self.text, 1)
        self.verwerfen = QPushButton("Änderung verwerfen")
        self.verwerfen.clicked.connect(self._verwerfen)
        unten.addWidget(self.verwerfen)
        self.original = QPushButton("Original zeigen")
        self.original.setCheckable(True)
        self.original.toggled.connect(lambda _: self.zeige(self.index))
        unten.addWidget(self.original)
        self.bearbeiten = QPushButton("✎ Kreise bearbeiten")
        self.bearbeiten.clicked.connect(self._starte_bearbeiten)
        unten.addWidget(self.bearbeiten)
        v.addLayout(unten)
        self.leiste = QListWidget()
        self.leiste.setViewMode(QListWidget.IconMode)
        self.leiste.setFlow(QListWidget.LeftToRight)
        self.leiste.setWrapping(False)
        self.leiste.setIconSize(QSize(110, 110))
        self.leiste.setFixedHeight(140)
        self.leiste.currentRowChanged.connect(self.zeige)
        v.addWidget(self.leiste)
        self.paare = td.bild_paare(m)
        for i, (mk, orig) in enumerate(self.paare):
            pfad = ab.bildpfad(self.stand, mk) or ab.bildpfad(self.stand, orig)
            it = QListWidgetItem(f"Bild {i + 1}")
            px = vorschau(pfad, 110)
            if px:
                it.setIcon(QIcon(px))
            self.leiste.addItem(it)
        self.leiste.setVisible(len(self.paare) > 1)
        self.index = 0
        self.im_bearbeiten = False
        self._modus(False)
        self.leiste.setCurrentRow(0)
        self.zeige(0)

    @property
    def stand(self):
        return self.fenster.stand

    def _messung(self):
        return next((x for x in self.stand.get("messungen", []) if x["id"] == self.m["id"]), self.m)

    def _kopfzeile(self):
        m = self._messung()
        if m.get("typ") == "foto":
            info = "📷 Foto"
        else:
            info = (f"<b>{m['n']} Köpfe</b> · <span style='color:{td.KLAR}'>klar {td.prozent(m, 'klar'):.0f} %</span>"
                    f" · milchig {td.prozent(m, 'milchig'):.0f} %"
                    f" · <span style='color:{td.BERNSTEIN}'>bernstein {td.prozent(m, 'bernstein'):.0f} %</span>")
            if m.get("dichte", -1) > 0:
                info += f" · {m['dichte']:.0f} Köpfe/mm²"
            if m.get("kopfUm", -1) > 0:
                info += f" · Kopf ⌀ {m['kopfUm']:.0f} µm"
            if m.get("_offen"):
                info += f" &nbsp; <span style='color:{td.AKZENT}'>✎ {bilder_text(m['_offen'])} – noch nicht abgeglichen</span>"
        if m.get("notiz"):
            info += f"<br><i>{m['notiz']}</i>"
        self.kopf.setText(info)

    def _erg_name(self, i, roh=False):
        m = self.fenster.roh_messung(self.m["id"]) if roh else self._messung()
        e = (m or {}).get("ergebnisse") or []
        return e[i] if i < len(e) else ""

    def _ergebnis(self, i):
        n = self._erg_name(i)
        return self.stand.get("ergebnisse", {}).get(n) if n else None

    def _quelle(self, i):
        mk, orig = self.paare[i]
        return ab.bildpfad(self.stand, orig) or ab.bildpfad(self.stand, mk)

    def _modus(self, an):
        self.im_bearbeiten = an
        self.leiste_bearb.setVisible(an)
        self.hilfe.setVisible(an)
        self.bild.bearbeitbar = an
        self.leiste.setEnabled(not an)
        for w in (self.original, self.bearbeiten, self.verwerfen):
            w.setVisible(not an)
        if an:
            self._werkzeug(self.bild.werkzeug)
            self.bild.setFocus()

    def _werkzeug(self, w):
        self.bild.werkzeug = w
        for s, b in self.werkzeuge.items():
            b.setChecked(s == w)

    def _zaehle(self):
        z = td.zaehle({"koepfe": self.bild.koepfe})
        n = z["n"] or 1
        self.zaehler.setText(f"{z['n']} Köpfe · <span style='color:{td.KLAR}'>{100 * z['klar'] / n:.0f}</span> / "
                             f"{100 * z['milchig'] / n:.0f} / <span style='color:{td.BERNSTEIN}'>{100 * z['bernstein'] / n:.0f} %</span>")

    def zeige(self, i):
        if i < 0 or i >= len(self.paare):
            return
        self.index = i
        self._kopfzeile()
        mk, orig = self.paare[i]
        hat_orig = bool(ab.bildpfad(self.stand, orig))
        offen = self._erg_name(i).endswith("#pc")
        erg = self._ergebnis(i)
        self.bearbeiten.setVisible(bool(erg) and bool(self._quelle(i)))
        self.verwerfen.setVisible(offen)
        self.original.setVisible(hat_orig and bool(mk) and not offen)
        if offen:
            # noch nicht übertragen: Original mit den am PC bearbeiteten Kreisen zeigen
            pfad = self._quelle(i)
            self.bild.zeige(pfad)
            self.bild.setze_kreise(json.loads(json.dumps(erg["koepfe"])), erg.get("b"))
        else:
            pfad = ab.bildpfad(self.stand, orig) if (self.original.isChecked() and hat_orig) else (
                ab.bildpfad(self.stand, mk) or ab.bildpfad(self.stand, orig))
            self.bild.zeige(pfad)
            self.bild.setze_kreise(None, 0)
        t = f"Bild {i + 1}/{len(self.paare)}"
        if erg:
            z = td.zaehle(erg)
            n = z["n"]
            if n:
                t += (f" · {n} Köpfe: klar {100 * z['klar'] / n:.0f} % · milchig {100 * z['milchig'] / n:.0f} %"
                      f" · bernstein {100 * z['bernstein'] / n:.0f} %")
        elif self.m.get("typ") != "foto":
            t += " · keine gespeicherte Erkennung (am Handy einmal öffnen, dann abgleichen)"
        if offen:
            t += " · ✎ am PC bearbeitet"
        if not pfad:
            t += " · Bild fehlt (noch nicht abgeglichen?)"
        self.text.setText(t)

    def _starte_bearbeiten(self):
        erg = self._ergebnis(self.index)
        q = self._quelle(self.index)
        if not erg or not q:
            return
        self._vorher = json.loads(json.dumps(erg["koepfe"]))
        self._roh_vorher = json.loads(json.dumps(
            self.fenster.roh.get("ergebnisse", {}).get(self._erg_name(self.index, roh=True), erg)["koepfe"]))
        self._erg_rahmen = {k: erg.get(k) for k in ("b", "h", "scharf")}
        self.bild.zeige(q)
        self.bild.setze_kreise(json.loads(json.dumps(erg["koepfe"])), erg.get("b"))
        self._modus(True)
        self._zaehle()

    def _abbrechen(self):
        if self.bild.koepfe != self._vorher and QMessageBox.question(
                self, "Abbrechen", "Änderungen an diesem Bild verwerfen?") != QMessageBox.Yes:
            return
        self._modus(False)
        self.zeige(self.index)

    def _speichern(self):
        neu = self.bild.koepfe
        if neu == self._vorher:
            self._modus(False)
            self.zeige(self.index)
            return
        text = zusammenfassung(self._roh_vorher, neu) or "geändert"
        ergebnis = dict(self._erg_rahmen)
        ergebnis["koepfe"] = neu
        ab.aenderung_merken(self.fenster.roh, self.m["id"], self.index, ergebnis, text)
        self.fenster.neu_anzeigen()
        self._modus(False)
        self.zeige(self.index)

    def _verwerfen(self):
        if QMessageBox.question(self, "Verwerfen", "Die am PC gemachten Änderungen an diesem Bild verwerfen?") == QMessageBox.Yes:
            ab.aenderung_verwerfen(self.m["id"], self.index)
            self.fenster.neu_anzeigen()
            self.zeige(self.index)

    def closeEvent(self, e):
        if self.im_bearbeiten and self.bild.koepfe != self._vorher and QMessageBox.question(
                self, "Schließen", "Ungespeicherte Änderungen verwerfen?") != QMessageBox.Yes:
            e.ignore()
            return
        super().closeEvent(e)

    def reject(self):
        if self.im_bearbeiten:
            self._abbrechen()
            return
        super().reject()


class AuswertungSeite(QWidget):
    def __init__(self):
        super().__init__()
        self.stand = None
        self.ms = []
        v = QVBoxLayout(self)
        z = QHBoxLayout()
        z.addWidget(QLabel("Pflanze:"))
        self.wahl = QComboBox()
        self.wahl.currentIndexChanged.connect(lambda _: self.zeige())
        z.addWidget(self.wahl)
        z.addStretch(1)
        lg = QLabel(f"<span style='color:{td.KLAR}'>■</span> klar &nbsp; <span style='color:{td.MILCHIG}'>■</span> milchig"
                    f" &nbsp; <span style='color:{td.BERNSTEIN}'>■</span> bernstein")
        lg.setTextFormat(Qt.RichText)
        z.addWidget(lg)
        v.addLayout(z)
        self.diagramm = VerlaufDiagramm()
        sc = QScrollArea()
        sc.setWidget(self.diagramm)
        sc.setWidgetResizable(True)
        sc.setFixedHeight(290)
        sc.setFrameShape(QFrame.NoFrame)
        self.scroll = sc
        v.addWidget(sc)
        self.diagramm.gewaehlt.connect(lambda i: self.oeffne(self.balken[i]))
        self.liste = QListWidget()
        self.liste.setIconSize(QSize(72, 72))
        self.liste.itemActivated.connect(lambda it: self.oeffne(it.data(Qt.UserRole)))
        v.addWidget(zweit("Doppelklick auf eine Messung öffnet alle Bilder."))
        v.addWidget(self.liste, 1)
        self.balken = []

    def setze(self, stand):
        self.stand = stand
        alt = self.wahl.currentText()
        self.wahl.blockSignals(True)
        self.wahl.clear()
        namen = [p["name"] for p in (stand or {}).get("pflanzen", [])]
        for m in (stand or {}).get("messungen", []):
            if m["pflanze"] not in namen:
                namen.append(m["pflanze"])
        self.wahl.addItem("Alle Pflanzen")
        self.wahl.addItems(namen)
        if alt in namen:
            self.wahl.setCurrentText(alt)
        self.wahl.blockSignals(False)
        self.zeige()

    def zeige(self):
        alle = sorted((self.stand or {}).get("messungen", []), key=lambda m: m["zeit"])
        p = self.wahl.currentText()
        if self.wahl.currentIndex() > 0:
            alle = [m for m in alle if m["pflanze"] == p]
        self.balken = [m for m in alle if m.get("typ") != "foto" and m.get("n", 0) > 0]
        self.diagramm.setze(self.balken)
        QTimer.singleShot(0, lambda: self.scroll.horizontalScrollBar().setValue(self.scroll.horizontalScrollBar().maximum()))
        self.liste.clear()
        pfl = {x["name"]: x for x in (self.stand or {}).get("pflanzen", [])}
        for m in reversed(alle):
            z = td.zeit(m["zeit"])
            ph = td.phase_am(pfl[m["pflanze"]], z.date()) if m["pflanze"] in pfl else None
            kopf = f"{z.strftime('%d.%m.%Y %H:%M')}  ·  {m['pflanze']}" + (f"  ({td.phasen_woche(ph[2], ph[4])})" if ph else "")
            if m.get("typ") == "foto":
                zeile = "📷 Foto"
            else:
                n_bilder = len(td.bild_paare(m))
                zeile = (f"{m['n']} Köpfe · klar {td.prozent(m, 'klar'):.0f} % · milchig {td.prozent(m, 'milchig'):.0f} %"
                         f" · bernstein {td.prozent(m, 'bernstein'):.0f} %" + (f" · {n_bilder} Bilder" if n_bilder > 1 else ""))
                if m.get("dichte", -1) > 0:
                    zeile += f" · {m['dichte']:.0f}/mm²"
                if m.get("_offen"):
                    zeile += f"  ✎ {m['_offen']} am PC bearbeitet"
            it = QListWidgetItem(f"{kopf}\n{zeile}")
            it.setData(Qt.UserRole, m)
            px = vorschau(ab.bildpfad(self.stand, m.get("bild")) or ab.bildpfad(self.stand, m.get("original")), 72)
            if px:
                it.setIcon(QIcon(px))
            self.liste.addItem(it)

    def oeffne(self, m):
        MessungDialog(self.window(), m).exec()


# ---------------------------------------------------------------- Überwachung
class TempDiagramm(QWidget):
    def __init__(self):
        super().__init__()
        self.werte = []
        self.tage = 7
        self.setMinimumHeight(240)

    def setze(self, werte, tage):
        self.werte = werte
        self.tage = tage
        self.update()

    def paintEvent(self, _e):
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        ende = dt.datetime.now().timestamp() * 1000
        start = ende - self.tage * 86_400_000
        raum = [w for w in self.werte if w[0] >= start and w[2] == "govee"]
        sicht = raum or [w for w in self.werte if w[0] >= start]
        feuchte = any(w[3] is not None for w in raum)
        l, r, o, u = 40, self.width() - (40 if feuchte else 8), 10, self.height() - 22
        klein = QFont(self.font())
        klein.setPointSizeF(8)
        p.setFont(klein)
        if not sicht:
            p.setPen(QColor(td.TEXT2))
            p.drawText(self.rect(), Qt.AlignCenter, "Noch keine Temperaturen")
            return
        lo = int(min(w[1] for w in sicht)) - 1
        hi = int(max(w[1] for w in sicht)) + 2
        if hi - lo < 6:
            mi = (hi + lo) / 2
            lo, hi = mi - 3, mi + 3

        def x(t):
            return l + (r - l) * (t - start) / (ende - start)

        def y(v):
            return u - (u - o) * (v - lo) / (hi - lo)

        schritt = 4 if hi - lo > 12 else 2
        g = (int(lo) // schritt) * schritt
        while g <= hi:
            if g >= lo:
                p.setPen(QColor(255, 255, 255, 40))
                p.drawLine(QPointF(l, y(g)), QPointF(r, y(g)))
                p.setPen(QColor(td.TEXT2))
                p.drawText(QRectF(0, y(g) - 8, l - 4, 16), Qt.AlignRight | Qt.AlignVCenter, f"{g:.0f}°")
            g += schritt
        tag = dt.datetime.fromtimestamp(start / 1000).replace(hour=0, minute=0, second=0, microsecond=0) + dt.timedelta(days=1)
        while tag.timestamp() * 1000 < ende:
            xx = x(tag.timestamp() * 1000)
            p.setPen(QColor(255, 255, 255, 40))
            p.drawLine(QPointF(xx, o), QPointF(xx, u))
            if self.tage <= 14:
                p.setPen(QColor(td.TEXT2))
                p.drawText(QPointF(xx + 3, self.height() - 6), ["Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"][tag.weekday()] + tag.strftime(" %d."))
            tag += dt.timedelta(days=1)

        def linie(punkte, farbe, breite):
            pfad = QPainterPath()
            vor = None
            for t, v in punkte:
                if vor is None or t - vor > 2 * 3_600_000:
                    pfad.moveTo(x(t), v)
                else:
                    pfad.lineTo(x(t), v)
                vor = t
            p.setPen(QPen(QColor(farbe), breite))
            p.setBrush(Qt.NoBrush)
            p.drawPath(pfad)

        linie([(w[0], y(w[1])) for w in sicht], "#FF9800", 2.2)
        if feuchte:
            def yf(v):
                return u - (u - o) * v / 100

            p.setPen(QColor("#4FC3F7"))
            for g2 in (20, 40, 60, 80):
                p.drawText(QRectF(r + 4, yf(g2) - 8, 36, 16), Qt.AlignLeft | Qt.AlignVCenter, f"{g2}%")
            linie([(w[0], yf(w[3])) for w in raum if w[3] is not None], "#4FC3F7", 2)
        p.end()


class UeberwachungSeite(QWidget):
    def __init__(self):
        super().__init__()
        self.stand = None
        self.tage = 7
        v = QVBoxLayout(self)
        self.werte = QLabel()
        self.werte.setStyleSheet("font-size: 14pt;")
        self.werte.setTextFormat(Qt.RichText)
        v.addWidget(self.werte)
        z = QHBoxLayout()
        self.tagknoepfe = []
        for t, n in ((1, "24 h"), (7, "7 Tage"), (30, "30 Tage")):
            b = QPushButton(n)
            b.setCheckable(True)
            b.setChecked(t == self.tage)
            b.clicked.connect(lambda _=False, t=t: self._tage(t))
            self.tagknoepfe.append((t, b))
            z.addWidget(b)
        z.addStretch(1)
        lg = QLabel("<span style='color:#FF9800'>━</span> Temperatur &nbsp; <span style='color:#4FC3F7'>━</span> Luftfeuchte")
        lg.setTextFormat(Qt.RichText)
        z.addWidget(lg)
        v.addLayout(z)
        self.diagramm = TempDiagramm()
        v.addWidget(self.diagramm)
        sp = QSplitter(Qt.Vertical)
        self.bild = ZoomBild()
        sp.addWidget(self.bild)
        self.leiste = QListWidget()
        self.leiste.setViewMode(QListWidget.IconMode)
        self.leiste.setFlow(QListWidget.LeftToRight)
        self.leiste.setWrapping(False)
        self.leiste.setIconSize(QSize(120, 90))
        self.leiste.setFixedHeight(130)
        self.leiste.currentItemChanged.connect(lambda it, _: self._foto(it))
        sp.addWidget(self.leiste)
        v.addWidget(sp, 1)
        self.bildtext = zweit()
        v.addWidget(self.bildtext)

    def _tage(self, t):
        self.tage = t
        for tt, b in self.tagknoepfe:
            b.setChecked(tt == t)
        self.diagramm.setze(td.temperaturen(self.stand), t)

    def setze(self, stand):
        self.stand = stand
        temps = td.temperaturen(stand)
        raum = [w for w in temps if w[2] == "govee"]
        basis = raum or temps
        if basis:
            t, temp, q, fe = basis[-1]
            s = f"🌡 <b>{temp:.1f} °C</b>"
            if fe is not None:
                s += f" &nbsp; 💧 <b>{fe:.0f} %</b> &nbsp; VPD <b>{td.vpd(temp, fe):.2f} kPa</b>"
            if not raum:
                s += " <span style='color:#9DB09A'>(Akku)</span>"
            heute = dt.datetime.combine(dt.date.today(), dt.time()).timestamp() * 1000
            tw = [w for w in basis if w[0] >= heute]
            s += f"<br><span style='font-size:10pt;color:{td.TEXT2}'>{td.zeit(t).strftime('%d.%m. %H:%M')}"
            if tw:
                s += f" · heute {min(w[1] for w in tw):.1f}–{max(w[1] for w in tw):.1f} °C"
                fw = [w[3] for w in tw if w[3] is not None]
                if fw:
                    s += f" · {min(fw):.0f}–{max(fw):.0f} %"
            s += "</span>"
            self.werte.setText(s)
        else:
            self.werte.setText("Noch keine Messwerte vom Growroom.")
        self.diagramm.setze(temps, self.tage)
        self.leiste.clear()
        fotos = sorted((stand or {}).get("growroom", {}).get("fotos", []), key=lambda f: f["zeit"], reverse=True)
        for f in fotos:
            it = QListWidgetItem(td.zeit(f["zeit"]).strftime("%d.%m. %H:%M"))
            it.setData(Qt.UserRole, f)
            px = vorschau(ab.bildpfad(stand, f.get("datei")), 120)
            if px:
                it.setIcon(QIcon(px))
            self.leiste.addItem(it)
        if fotos:
            self.leiste.setCurrentRow(0)
        else:
            self.bild.zeige(None)
            self.bildtext.setText("Noch keine Growroom-Fotos.")

    def _foto(self, it):
        if not it:
            return
        f = it.data(Qt.UserRole)
        self.bild.zeige(ab.bildpfad(self.stand, f.get("datei")))
        self.bildtext.setText(td.zeit(f["zeit"]).strftime("Foto vom %d.%m.%Y %H:%M") + "   ·   Mausrad = Zoom, Doppelklick = einpassen")


# ---------------------------------------------------------------- Hauptfenster
class Hauptfenster(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle("TrichomScope")
        ic = HIER / "app_symbol.png"
        if ic.exists():
            self.setWindowIcon(QIcon(str(ic)))
        self.resize(1200, 860)
        w = QWidget()
        v = QVBoxLayout(w)
        kopf = QHBoxLayout()
        t = QLabel("TrichomScope")
        t.setStyleSheet(f"color: {td.AKZENT}; font-size: 17pt; font-weight: bold;")
        kopf.addWidget(t)
        self.status = zweit()
        kopf.addWidget(self.status, 1)
        self.abgleich = QPushButton("⟳ Abgleichen")
        self.abgleich.setObjectName("haupt")
        self.abgleich.clicked.connect(self.abgleichen)
        kopf.addWidget(self.abgleich)
        menu = QToolButton()
        menu.setText("☰")
        menu.setPopupMode(QToolButton.InstantPopup)
        m = QMenu(menu)
        m.addAction("🔗 Mit Handy koppeln …", self.koppeln)
        m.addAction("📂 Bilderordner öffnen", lambda: self._oeffne_ordner(ab.DATEN / "Bilder"))
        m.addSeparator()
        m.addAction("Kopplung entfernen", self.entkoppeln)
        m.addAction("Über TrichomScope", self.ueber)
        menu.setMenu(m)
        kopf.addWidget(menu)
        v.addLayout(kopf)
        self.tabs = QTabWidget()
        self.kalender = KalenderSeite()
        self.pflanzen = PflanzenSeite()
        self.auswertung = AuswertungSeite()
        self.ueberwachung = UeberwachungSeite()
        self.tabs.addTab(self.kalender, "📅 Kalender")
        self.tabs.addTab(self.pflanzen, "🌿 Pflanzen")
        self.tabs.addTab(self.auswertung, "📊 Auswertung")
        self.tabs.addTab(self.ueberwachung, "🌡 Überwachung")
        v.addWidget(self.tabs, 1)
        self.setCentralWidget(w)
        self.roh = ab.stand_laden()
        self.stand = td.mit_aenderungen(self.roh, ab.aenderungen_laden())
        self.zeige()

    def roh_messung(self, mid):
        return next((x for x in (self.roh or {}).get("messungen", []) if x["id"] == mid), None)

    def neu_anzeigen(self):
        self.stand = td.mit_aenderungen(self.roh, ab.aenderungen_laden())
        self.zeige()

    def zeige(self):
        s = self.stand
        for seite in (self.kalender, self.pflanzen, self.auswertung, self.ueberwachung):
            seite.setze(s)
        k = ab.kopplung_laden()
        if not k:
            self.status.setText("Noch nicht gekoppelt – ☰ → „Mit Handy koppeln“")
        elif not s:
            self.status.setText("Gekoppelt. Am Handy „PC-Abgleich“ öffnen und „Abgleichen“ drücken.")
        else:
            z = dt.datetime.fromtimestamp(s.get("_abgleich", 0))
            t = f"Stand vom {z.strftime('%d.%m.%Y %H:%M')} · {s.get('geraet', '')}"
            n = len(ab.aenderungen_laden())
            if n:
                t += f" · ✎ {bilder_text(n)} – noch nicht abgeglichen"
            self.status.setText(t)

    def koppeln(self):
        d = KoppelDialog(self)
        if d.exec() and d.ergebnis:
            self.zeige()
            self.abgleichen()

    def entkoppeln(self):
        if QMessageBox.question(self, "Kopplung entfernen", "Kopplung mit dem Handy entfernen? Die abgeglichenen Daten bleiben erhalten.") \
                == QMessageBox.Yes:
            ab.kopplung_loeschen()
            self.zeige()

    def ueber(self):
        QMessageBox.about(self, "TrichomScope", f"TrichomScope für Linux {VERSION}\n\nDaten: {ab.DATEN}\n"
                                                "Abgleich verschlüsselt (TLS, Zertifikat bei der Kopplung festgelegt), nur lesend.")

    def _oeffne_ordner(self, p):
        p.mkdir(parents=True, exist_ok=True)
        subprocess.Popen(["xdg-open", str(p)])

    def abgleichen(self):
        k = ab.kopplung_laden()
        if not k:
            self.koppeln()
            return
        self.abgleich.setEnabled(False)
        self.status.setText("Verbinde …")

        def arbeit(melde):
            try:
                return ab.abgleichen(k, fortschritt=melde)
            except ab.AbgleichFehler as e:
                if "nicht erreichbar" not in str(e):
                    raise
                # Adresse kann sich geändert haben: im WLAN neu suchen
                melde("Suche Handy im WLAN …")
                for _name, a in ab.suche(3.0):
                    if a != k.get("adresse"):
                        try:
                            return ab.abgleichen(k, adresse=a, fortschritt=melde)
                        except ab.AbgleichFehler as e2:
                            if "nicht erreichbar" not in str(e2):
                                raise
                raise

        im_hintergrund(self, arbeit, self._fertig, self._fehler, self.status.setText)

    def _fertig(self, r):
        neu, stand, bericht = r
        self.roh = stand
        _vorschau.clear()
        self.abgleich.setEnabled(True)
        self.neu_anzeigen()
        self.status.setText(self.status.text() + f" · {neu} neue/geänderte Bilder")
        if bericht:
            namen = {"uebernommen": "übernommen", "abgelehnt": "am Handy abgelehnt",
                     "konflikt": "nicht übernommen (am Handy inzwischen geändert)", "ungueltig": "ungültig",
                     "fehler": "fehlgeschlagen – wird beim nächsten Abgleich erneut gesendet"}
            QMessageBox.information(self, "Bearbeitete Bilder",
                                    "\n".join(f"{n} {namen.get(k, k)}" for k, n in bericht.items()))

    def _fehler(self, e):
        self.abgleich.setEnabled(True)
        self.status.setText("⚠ " + e)


def main():
    os.environ.setdefault("QT_ENABLE_HIGHDPI_SCALING", "1")
    app = QApplication(sys.argv)
    app.setApplicationName("TrichomScope")
    app.setDesktopFileName("trichomscope")
    app.setStyleSheet(STIL)
    f = Hauptfenster()
    f.show()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
