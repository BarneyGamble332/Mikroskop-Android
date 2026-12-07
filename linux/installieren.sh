#!/bin/sh
# TrichomScope für Linux im Benutzerkonto installieren (ohne root): Programm, Symbol, Startmenü-Eintrag
set -e
cd "$(dirname "$0")"
mkdir -p "$HOME/.local/bin" "$HOME/.local/share/applications" "$HOME/.local/share/icons/hicolor/256x256/apps"
install -m 755 TrichomScope "$HOME/.local/bin/trichomscope"
install -m 644 trichomscope.png "$HOME/.local/share/icons/hicolor/256x256/apps/trichomscope.png"
cat > "$HOME/.local/share/applications/trichomscope.desktop" <<EOD
[Desktop Entry]
Type=Application
Name=TrichomScope
Comment=Trichom-Messungen, Pflanzen und Growroom vom Handy
Exec=$HOME/.local/bin/trichomscope
Icon=trichomscope
Categories=Science;Utility;
Terminal=false
StartupWMClass=trichomscope
EOD
update-desktop-database "$HOME/.local/share/applications" 2>/dev/null || true
echo "Fertig – TrichomScope ist jetzt im Startmenü."
