#!/bin/bash
set -e

# Konfiguration
TAG="v1.12.1"                   # Release-Tag (z. B. v1.0.0)
ASSET_FILE="./app/build/outputs/apk/release/app-release.apk"  # Pfad zur Asset-Datei
RELEASE_TITLE="Üstra Widget 1.12.1" # Optional: Release-Titel
RELEASE_NOTES=$(cat <<'NOTES'
## Üstra Widget 1.12.1

### ⚡ Schnelleres Widget

- Klicks im Widget reagieren spürbar schneller. Nach einer Pause dauerte z.B. das Umschalten zwischen Minuten und Uhrzeit bisher rund 1,4 Sekunden, jetzt etwa 0,8 Sekunden. Das Widget wird pro Klick nur noch einmal statt zweimal neu gezeichnet.
- Beim Antippen hellt die Schaltfläche sofort auf, statt erst eine Animation abzuspielen.

### 🔄 Aktualisieren

- Ein hängender Refresh lässt sich jetzt abbrechen: Ein Tipp auf das Aktualisieren-Symbol startet sofort einen neuen Abruf. Bisher wurde der Tipp bis zu 15 Sekunden lang ignoriert.
- Nach einem Wechsel von Station oder Steig werden die neuen Abfahrten sofort geladen, auch wenn gerade noch ein Abruf lief.
- Der Kopfbereich springt beim Aktualisieren nicht mehr.

### 🧹 Unter der Haube

- Zwischengespeicherte Abfahrten von Stationen, die länger als 6 Stunden nicht aktualisiert wurden, werden aufgeräumt.
NOTES
)  # Optional: Release-Notizen

# Sicherstellen, dass wir auf dem main Branch sind
CURRENT_BRANCH=$(git branch --show-current)
if [ "$CURRENT_BRANCH" != "main" ]; then
    echo "Fehler: Nicht auf dem main Branch (aktuell: $CURRENT_BRANCH)"
    exit 1
fi

# Prüfen, ob der Tag existiert, und ggf. erstellen
if ! git rev-parse "$TAG" >/dev/null 2>&1; then
    echo "Tag $TAG existiert nicht. Erstelle annotated tag..."
    git tag -a "$TAG" -m "Release $TAG"
    git push origin "$TAG"
else
    echo "Tag $TAG existiert bereits"
fi

# Release erstellen und Asset hochladen
echo "Erstelle Release $TAG und lade Asset hoch..."
gh release create "$TAG" \
    --title "$RELEASE_TITLE" \
    --notes "$RELEASE_NOTES" \
    "$ASSET_FILE"

echo "Release $TAG erfolgreich erstellt mit Asset: $ASSET_FILE"
