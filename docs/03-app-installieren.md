# 3. App auf Tablet und Handys installieren

Die App kommt nicht aus dem Play Store, sondern von eurem eigenen Server:
**`https://<eure-adresse>/app/`**. Von dort holt sie sich später auch ihre Updates.

## So kommt eine neue Version auf den Server

```
Tag app-vX.Y.Z pushen → GitHub baut und signiert die APK (Release)
                      → der Server holt sie ab, sobald jemand /app/ öffnet (spätestens nach 5 Minuten)
                      → die App meldet „Neue App-Version verfügbar“
```

### Einmalig: Signierschlüssel anlegen

Alle Versionen müssen mit demselben Schlüssel signiert sein, sonst lehnt Android das Update ab.
Das Skript legt ihn an und hinterlegt ihn verschlüsselt in GitHub (ihr seht das Passwort nicht im Terminal):

```powershell
.\deploy\create-signing-key.ps1
```

Danach liegt in `Dokumente\Familienkalender-Signierschluessel` der Schlüssel samt `PASSWORT.txt`.
**Diesen Ordner sichern** (Passwortmanager oder verschlüsseltes Backup) und `PASSWORT.txt` danach löschen.
Geht der Schlüssel verloren, lässt sich die App nur noch deinstallieren und neu installieren.

### Version veröffentlichen

```powershell
git tag -a app-v0.2.0 -m "Was ist neu (erscheint in der App)"
git push origin app-v0.2.0
```

Den Fortschritt siehst du unter **Actions → App-Release** im GitHub-Repository. Der Server prüft alle
5 Minuten (`APP_RELEASE_CHECK_MINUTES`) und zusätzlich sofort, wenn jemand `/app/` öffnet oder die App nach Updates fragt.

## Erstinstallation

1. Auf dem Gerät im Browser **`https://<eure-adresse>/app/`** öffnen → **App herunterladen**.
2. Die Datei öffnen → **Installieren**. Android fragt einmalig, ob der Browser Apps installieren darf: erlauben.
3. **Google Play Protect** meldet beim ersten Mal „App blockiert“, weil es den Schlüssel nicht kennt:
   **Weitere Details → Trotzdem installieren**.

## Updates

Die App prüft beim Start und dann alle 6 Stunden. Gibt es eine neue Version, erscheint oben
**„Neue App-Version … verfügbar“** → **Installieren**.

- Beim ersten Update fragt Android, ob der Familienkalender Apps installieren darf:
  **Aus dieser Quelle zulassen** einschalten, zurück und erneut **Installieren** tippen.
- Ab Android 12 laufen weitere Updates meist ohne Rückfrage durch, sobald die App einmal selbst aktualisiert hat.
- Von Hand: **⚙ → App → Nach Updates suchen**.
- Einstellungen und Verbindung bleiben bei Updates erhalten.

## APK selbst bauen (nur zum Testen)

Im Ordner `android`: `.\gradlew.bat assembleRelease`. Ohne den Signierschlüssel wird mit dem Debug-Schlüssel
signiert. So eine APK lässt sich **nicht** über eine echte Version installieren (andere Signatur).

## Erster Start

Die Server-Adresse ist in der App eingebaut, wenn im GitHub-Repository die Variable `APP_SERVER_URL`
gesetzt ist (Einstellungen → Secrets and variables → Actions → Variables), z. B. `https://familie.deine-domain.de`.
Die Adresse steckt dann in der APK; wer die APK herunterlädt, kann sie auslesen.

**Erstes Gerät:** den **Familien-Code** eingeben → **Verbinden**. Das ist der Wert von `FAMILY_TOKEN`
aus der Dockhand-Umgebung des Stacks.

**Alle weiteren Geräte:** Auf einem eingerichteten Gerät **⚙ → Verbindung → Weiteres Gerät verbinden** antippen.
Auf dem neuen Gerät **QR-Code scannen** und den angezeigten Code scannen. Fertig, ohne Abtippen.

Danach einmalig auf einem Gerät unter **⚙ → Personen** die Familie anlegen: Name, Farbe und die
Microsoft-365-Adresse, falls vorhanden.

Ohne eingebaute Adresse (oder für einen anderen Server) gibt es auf dem Einrichtungsbildschirm
**Anderen Server verwenden**, z. B. `http://<IP der Synology>:8095` im Heimnetz.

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
