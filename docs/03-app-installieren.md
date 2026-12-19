# 3. App auf Tablet und Handys installieren

## APK bauen

Im Ordner `android`:

```powershell
.\gradlew.bat assembleRelease
```

Ergebnis: `android\app\build\outputs\apk\release\app-release.apk`

## Installieren

**Per USB (Entwickleroptionen und USB-Debugging am Gerät aktiv):**

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r android\app\build\outputs\apk\release\app-release.apk
```

**Ohne Kabel:** Die APK z. B. über OneDrive aufs Gerät bringen, antippen und die Installation aus
unbekannten Quellen für die Dateien-App einmalig erlauben.

Spätere Updates installierst du genauso. Die Einstellungen bleiben erhalten.

## Erster Start

1. Server-Adresse eingeben, z. B. `https://kalender.deine-domain.de`
   (im Heimnetz zum Testen auch `http://<IP der Synology>:8095`)
2. Zugangsschlüssel (`FAMILY_TOKEN`) eingeben → **Verbinden**
3. Einmalig auf einem Gerät unter **⚙ → Personen** die Familie anlegen: Name, Farbe und die
   Microsoft-365-Adresse, falls vorhanden

## Tablet als Wandkalender

- **Bildschirm anlassen** ist auf dem Tablet automatisch an (⚙ → Anzeige).
- **Vollbild** blendet die Statusleiste aus.
- **Choosy installieren**, damit der Knopf **🍽 Essen** den Essensplan direkt öffnet.
  Mit der Zurück-Taste geht es von Choosy zum Kalender zurück.
- **App fixieren** (optional), damit niemand versehentlich die App verlässt:
  Android-Einstellungen → Sicherheit → **App-Fixierung** aktivieren. Danach in der Übersicht der zuletzt
  benutzten Apps auf das App-Symbol tippen → **Fixieren**.
  Achtung: Solange die App fixiert ist, lässt sich Choosy nicht öffnen. Ihr müsst euch also für eines entscheiden.
- Das Tablet dauerhaft am Ladegerät betreiben. Viele Tablets haben unter Akku eine Option wie
  „Akku schützen“ oder „Laden bis 85 %“. Die sollte für den Dauerbetrieb an sein.
- Nach Mitternacht springt die Anzeige von selbst auf den neuen Tag.

## Bedienung

| Aktion | Tablet | Handy |
|---|---|---|
| Neuer Termin | **+ Termin** oder auf freie Fläche eines Tages tippen | **+** unten rechts |
| Termin bearbeiten/löschen | Termin antippen | Termin antippen |
| Tag im Detail | Auf den Tageskopf in der Wochenansicht tippen | Umschalter **Tag** |
| Personen ein/ausblenden | Farbige Chips oben | Farbige Chips oben |
| Essensplan (Choosy) | **🍽 Essen** | **🍽** oben rechts |

Symbole auf Terminen: **↻** = Teil einer Serie, **⇅** = wird gerade mit Outlook abgeglichen.

Die App fragt alle 15 Sekunden beim Server nach Änderungen, solange sie geöffnet ist.
