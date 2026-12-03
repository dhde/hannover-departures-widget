#!/bin/bash
set -e

# Konfiguration
TAG="v1.12.0"                   # Release-Tag (z. B. v1.0.0)
ASSET_FILE="./app/build/outputs/apk/release/app-release.apk"  # Pfad zur Asset-Datei
RELEASE_TITLE="Üstra Widget 1.12.0" # Optional: Release-Titel
RELEASE_NOTES=$(cat <<'NOTES'
## Üstra Widget 1.12.0

### 📍 Station in der Nähe wählen

- Die Stationsauswahl per GPS zeigt jetzt immer alle Halte in der Nähe, Bus und Bahn. Bisher galt dort der Bus/Bahn-Filter der aktuellen Station. Mit „Nur Bahn“ fehlten so z.B. in Garbsen alle reinen Bushalte.
- War ein Filter aktiv, steht unter „Station wählen“ ein Hinweis wie *„Filter „Bahn“ aufgehoben – tippen für nur Bahn“*. Ein Tipp darauf schaltet den Filter wieder ein.
- Der Filter einer gewählten Station wird nur noch zurückgesetzt, wenn die Station damit leer bliebe.

### ℹ️ Meldungen

- Das graue (i) öffnet jetzt denselben Meldungsdialog wie das gelbe (i). Er zeigt die ausgeblendeten Meldungen der sichtbaren Linien. Häkchen entfernen blendet eine Meldung wieder ein.
- Gibt es keine, steht dort „Keine Meldungen für diese Linien“.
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
