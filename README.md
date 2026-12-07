# TrichomScope

Android-App, die mit einem USB-Mikroskop (UVC, z. B. Anesok per USB-C) Trichomköpfe live erkennt,
zählt und nach Reifegrad einstuft: **klar**, **milchig**, **bernstein**.

## Installieren
Unter **Releases → apk-latest** die Datei `TrichomScope.apk` aufs Handy laden und öffnen
(einmalig „Installation aus dieser Quelle erlauben“ bestätigen). Jeder Push auf `main` baut automatisch neu.

## Aufbau
Untere Leiste wie bei bTUNES: **📅 Kalender** (Monat, Pflanzenbalken, Notizen) · **🔬 Mikroskop** (Live-Bild,
Messen, Papier-Messung, Auto-Serie) · **📊 Auswertung** (Balkendiagramm, Messungen, CSV) · **🌡 Überwachung** (Growroom). Zurück-Taste führt zum Mikroskop.

## Überwachung (TrichomScope Mini)
Ein altes Handy (z. B. Galaxy A6+, Android 10) steht im Growroom am Ladekabel und läuft mit **TrichomScope Mini**
(Ordner `mini/`, Download unter **Releases → mini-latest**):
- Fotos zu einstellbaren Uhrzeiten (Standard 8:00 und 20:00), Temperatur im Intervall (vorerst Akkutemperatur)
- Dauerdienst mit Benachrichtigung, Neustart nach dem Hochfahren, Akku-Optimierung ausschaltbar
- stellt Fotos und Messwerte **nur im Heim-WLAN** bereit (kleiner HTTP-Server, Port 8765, Anmeldung per NSD)

In der Hauptapp zeigt der Reiter **Überwachung** Temperaturverlauf (24 h / 7 / 30 Tage), Tages-Min/Max und die
Foto-Zeitleiste. „↻ Abgleichen“ findet das Mini-Handy im WLAN automatisch (oder Adresse unter ⚙) und legt die
Originale im Ordner `TrichomScope/Growroom/` bzw. im Ordner einer gewählten Pflanze ab.

## Benutzung
1. Mikroskop per USB-C anschließen und einschalten → App öffnet sich bzw. fragt nach USB-Zugriff.
2. Oben die **Pflanze** antippen.
3. Live-Bild scharf stellen (unscharfe Bereiche werden abgedunkelt und nicht gezählt).
4. **MESSEN** → Auswertung in voller Auflösung → mit Notiz **Speichern**.
5. **📊 Auswertung** (untere Leiste): gestapeltes Balkendiagramm (ein Balken je Messung, Prozent auf den Balken, Datum + Phasenwoche), Liste mit Vorschaubildern, Einträge anderer Pflanze zuordnen, CSV-Export.
6. **📷 Foto**: Foto mit der normalen Handykamera, wird der gewählten Pflanze zugeordnet.

**Pflanzen**: im 📅 Kalender verwalten – Pflanzenzeile unter dem Monat (antippen = Pflanzenmenü mit Phasen,
Notizen, Kürzel, Umbenennen, Löschen) und „＋ Neue Pflanze“ (Name, Wachstum Tag 1, allgemeine Notiz wie Züchter/Samen/Steckling). Im Mikroskop-Bereich wählt die
Leiste oben nur die aktive Pflanze (lange drücken = Pflanzenmenü).
**Ablage**: Mit der Berechtigung „Zugriff auf alle Dateien“ liegen alle Bilder (Mikroskop, Fotos, Growroom) unter
**Eigene Dateien → Interner Speicher → TrichomScope → <Pflanze>** (auch in der Galerie sichtbar); ohne sie unter
`Bilder/TrichomScope/<Pflanze>/`. Vorhandene Bilder lassen sich unter ⚙ → Speicherort umziehen.
Löschen: in der Messungsübersicht Bild lange drücken (Werte werden neu berechnet) oder „Ganze Messung löschen“;
Growroom-Fotos in der Überwachung lange drücken (auch auf dem Mini-Handy gelöscht).
`<Pflanze>_<Phase>_Messung_…jpg` (ausgewertet), `…_original.jpg` (Mikroskopbild), `<Pflanze>_<Phase>_Foto_…jpg`
(Handykamera), z. B. `Gorilla_BW3_Messung_2026-12-06_07-41-00.jpg` (BW3 = Blüte Woche 3).
7. **Bild laden**: wertet ein vorhandenes Foto aus (z. B. aus der Anesok-App, falls USB nicht klappt).

**Zoom**: In der Ergebnis- und Bildansicht mit zwei Fingern zoomen, mit einem verschieben, Doppeltipp = 3×/zurück.

**Köpfe pro mm²**: Einmal einen Maßstab festlegen – Lineal oder Millimeterpapier mit gleichem Abstand/Zoom
wie bei den Blüten aufnehmen (MESSEN), in der Ergebnisansicht 📏 tippen, zwei Striche mit bekanntem Abstand
antippen und den Abstand in mm eingeben. Danach zeigt die App Köpfe/mm² (bezogen auf die scharfe, ausgewertete
Fläche) und den mittleren Kopfdurchmesser in µm. Bei geändertem Abstand neu kalibrieren.

**Zoomerkennung**: Das Mikroskop meldet seine Zoomstufe nicht. Die App vergleicht deshalb die mittlere Kopfgröße
mit einer Referenz (erste gespeicherte Messung nach dem Kalibrieren). Weicht sie um mehr als 25 % ab, warnt sie.
Optional (⚙) passt sie den Maßstab automatisch an – das ist eine Schätzung, da Kopfgrößen auch je Sorte und Reife
schwanken. Am genauesten: Fokus-/Zoomrad markieren und immer gleich einstellen.

**Schärfe**: Die App bewertet jedes Kamerabild (Balken unter der Statuszeile: grün = scharf).
MESSEN und der Knopf am Mikroskop nehmen automatisch das **schärfste Bild der letzten 3 Sekunden**.

**🎯 Auto-Serie**: Mikroskop an die Blüte halten – die App löst selbst aus, sobald ein scharfes Bild mit
genug Köpfen kommt (vibriert), sammelt 8 Bilder (einstellbar) und fasst sie zu einer Messung zusammen. Alle Bilder
landen im Ordner der Pflanze (`Serie_…_1.jpg` usw.).

**📄 Papier-Messung**: Proben (z. B. Blütenstücke) auf Millimeterpapier legen, 📄 Papier antippen, Pflanze und
Anzahl Proben wählen. Je Probe: scharf stellen, AUFNEHMEN (oder Knopf am Mikroskop; schärfstes Bild der letzten 2 s)
oder „Bild laden“ (Foto aus der Galerie) → Foto prüfen (Zoom) → **Auswerten**: Erkennung auf dem ganzen Foto,
ohne Schärfemaske (die Rasterlinien würden sie sonst verfälschen) → übernehmen oder neues Foto. Am Ende
Zusammenfassung mit Streuung, gespeichert als eine Messung (`Papier_…`). Für Köpfe/mm² einmal mit dem Papier
den Maßstab (📏) festlegen.

**📅 Kalender & Pflanzenmenü**: Jede Pflanze hat Phasen mit eigenem „Tag 1“ (Wachstum → Blüte →
Trocknung → Lagerung) und Notizen (💧 gegossen, 🧪 gedüngt, ✂️ beschnitten, 📝 frei). Pflanze in der Leiste
lange drücken → „Phasen & Notizen“. Der Kalender zeigt den Monat (◀ ▶ blättern); jede Pflanze läuft als Balken durch die Wochen (Farbe = Phase,
Kürzel + Phasenwoche am Balkenanfang, z. B. „GOR BW3“ = Blüte Woche 3; Balken laufen bis heute), darunter je Tag die Symbole (Notizen, 🔬 Messungen, 📷 Fotos).
Balken antippen öffnet das Pflanzenmenü (dort auch das Kürzel änderbar), lange drücken = Notiz für den Tag. Ab Lagerung erscheint die Pflanze nicht mehr im Kalender.

**🧠 Korrigieren & Lernen**: Im Ergebnisbild (auch bei Papier-Proben) einen Kreis antippen schaltet die Einstufung
weiter: klar → milchig → bernstein → kein Kopf (grau, zählt nicht). **Neben** einen Kreis tippen trägt einen
übersehenen Kopf nach (wird gemessen und eingestuft; weiteres Antippen korrigiert ihn). Knopf **„✥ Kreise bearbeiten“**
unter dem Bild: Kreis antippen = auswählen (gelb), im Kreis ziehen = verschieben, am gelben Punkt ziehen = Durchmesser,
freie Stelle = abwählen bzw. neuen Kopf setzen; „✓ Fertig“ beendet den Modus. Die Farbe wird an der neuen Stelle neu
gemessen, die Einstufung bleibt. Zoom und Ausschnitt bleiben beim Bearbeiten erhalten. Beim Speichern merkt sich die App die korrigierten
Köpfe als Beispiele. Ab je 5 klaren und milchigen Beispielen stuft sie nach deinen Beispielen ein (k-nächste
Nachbarn auf den Farbmerkmalen); Bernstein ab 5 Beispielen, vorher per Regel. ⚙ zeigt den Stand, Löschen möglich.

**Nachbearbeiten**: In der Auswertung eine Messung antippen → alle Bilder (bei Serie/Papier z. B. 8) mit Werten je
Bild. Bild antippen → Korrekturmodus (umschalten, nachtragen, „kein Kopf“) → Speichern: markiertes Bild im Ordner
wird erneuert, die Gesamtwerte der Messung neu berechnet. Die Erkennung je Bild liegt dafür als JSON in den
App-Daten (`ergebnisse/`); ältere Messungen werden beim ersten Bearbeiten neu erkannt.

Kreisfarben: blau = klar · weiß = milchig · orange = bernstein.

## Wie die Erkennung arbeitet
1. Schärfemaske (lokale Laplace-Energie) – nur scharfe Bereiche zählen.
2. White-Top-Hat auf der Helligkeit → helle, kleine Strukturen; Distanztransformation trennt sich berührende Köpfe.
3. Formprüfung (Rundheit, Achsenverhältnis) verwirft Blütenhaare, Stiele, Härchen.
4. Farbe im Lab-Raum (Glanzpunkte ausgeblendet): warmer Farbton → bernstein; hell, opak, farbarm → milchig; sonst klar.

Die Schwellen sind Startwerte und lassen sich unter ⚙ einstellen. Für vergleichbare Messreihen: gleiche
Vergrößerung, gleiches neutralweißes Licht, Blütenkelche statt Blätter messen, mehrere Stellen pro Pflanze.

`werkzeuge/` enthält die Python-Referenz (`proto_cv.py` = gleicher Algorithmus wie die App,
`trichom_zaehler.py` = Desktop-Auswertung von Bildern).

## Technik
Kotlin, Android 8+ · eigener Treiber für „Geek szitman supercamera“-Mikroskope (Anesok u. a., nach [hbens/geek-szitman-supercamera](https://github.com/hbens/geek-szitman-supercamera), CC0) · [UVCAndroid](https://github.com/shiyinghan/UVCAndroid) für USB-Kameras · OpenCV 4.10.

**Raumthermometer (Govee)**: TrichomScope Mini liest ein Govee-Thermo-Hygrometer (z. B. H5075) passiv per Bluetooth
im Temperatur-Intervall mit (ohne Kopplung/Govee-Konto). Auf dem Mini „🌡 Govee-Thermometer suchen / wählen“;
Standort und Bluetooth müssen eingeschaltet sein. Die Hauptapp zeigt Temperatur, Luftfeuchte und VPD samt Verlauf.

**Linux-Version** (`linux/`): zeigt alle Daten der App am PC. Abgleich per Knopf, verschlüsselt (TLS mit bei der
Kopplung festgelegtem Zertifikat, Kopplung per 6-stelligem Code), nur solange am Handy ⚙ → „💻 PC-Abgleich“ offen ist.
Download: Release `linux-latest` → `TrichomScope-Linux.tar.gz`, entpacken, `./installieren.sh`.
