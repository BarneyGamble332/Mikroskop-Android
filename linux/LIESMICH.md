# TrichomScope für Linux

Zeigt die Daten der Handy-App: Kalender, Pflanzen mit Notizen, Auswertung (Verlauf + alle Messbilder)
und Überwachung (Temperatur, Luftfeuchte, VPD, Growroom-Fotos).

## Installieren (Fedora u. a.)
1. `TrichomScope-Linux.tar.gz` von der Release-Seite `linux-latest` laden und entpacken.
2. `./installieren.sh` ausführen → TrichomScope erscheint im Startmenü.

Ohne Installation aus dem Quellcode: `pip install --user -r anforderungen.txt && python3 trichomscope.py`

## Abgleich
- Am Handy: ⚙ Einstellungen → **💻 PC-Abgleich** öffnen (der Abgleich-Server läuft nur, solange dieser Bildschirm offen ist).
- Am PC beim ersten Mal ☰ → **Mit Handy koppeln**: beide Geräte zeigen einen 6-stelligen Code, am Handy bestätigen.
- Danach genügt **⟳ Abgleichen**. Es werden nur neue Bilder geholt.

Sicherheit: TLS-verschlüsselt; das Zertifikat des Handys wird bei der Kopplung festgehalten und bei jedem Abgleich geprüft;
Zugriff nur mit dem bei der Kopplung vereinbarten Schlüssel; der Abgleich ist nur lesend.

Ablage: `~/TrichomScope/Bilder/<Pflanze>/`, Daten in `~/TrichomScope/.daten/`, Kopplung in `~/.config/trichomscope/`.
