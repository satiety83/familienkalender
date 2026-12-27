# Familienkalender

Selbst gehosteter Familienkalender für Android-Tablet (Wandanzeige) und Handys,
mit beidseitigem Abgleich zu Microsoft 365 / Outlook.

![Tablet, Wochenansicht](docs/screenshots/tablet-woche.png)

## Aufbau

```
 Tablet / Handys (Android-App)
          │  HTTPS + Zugangsschlüssel
          ▼
 Synology: Reverse Proxy ──► familienkalender-api (Ktor) ──► PostgreSQL
                                     │
                                     │  Microsoft Graph (App-Anmeldung)
                                     ▼
                          Outlook-Kalender der Familie
```

| Ordner | Inhalt |
|---|---|
| `backend/` | Server (Kotlin, Ktor, PostgreSQL), Dockerfile |
| `android/` | Android-App (Kotlin, Jetpack Compose), Tablet- und Handy-Ansicht |
| `deploy/` | Stack für Dockhand, Skripte (Image bauen, Signierschlüssel der App) |
| `docs/` | Anleitungen |

## Einrichtung

Das Server-Image wird von GitHub Actions gebaut und liegt als
[`satiety83/familienkalender-api`](https://hub.docker.com/r/satiety83/familienkalender-api) auf Docker Hub.

1. [Microsoft 365 anbinden](docs/01-entra-app-registrierung.md)
2. [Server auf der Synology (Dockhand)](docs/02-synology-dockhand.md)
3. [App installieren](docs/03-app-installieren.md)

## Lokal testen

```powershell
Copy-Item .env.example .env   # Werte anpassen
docker compose up -d --build
```

Der Server läuft dann auf `http://localhost:8095`. Im Android-Emulator erreichst du ihn nach
`adb reverse tcp:8095 tcp:8095` unter `http://127.0.0.1:8095`.

## Stand

- Personen mit Farbe, optional mit Microsoft-365-Adresse
- Termine anlegen, ändern, löschen, ganztägig oder über mehrere Tage
- Beidseitiger Abgleich mit dem Outlook-Standardkalender jeder Person (Delta-Abfragen)
- Termine für mehrere Personen oder „Alle“: jede Person bekommt eine eigene Kopie in ihrem Outlook-Kalender; Ändern und Löschen in der App wirkt auf alle Kopien. Wer nur informiert werden soll („nur zur Info“), sieht in Outlook davor, wessen Termin es ist („Papa: Squash“)
- Tablet: Wochenansicht, Tagesansicht mit einer Spalte pro Person, Liste, große Uhr, Wandmodus
- Handy: Liste und Tagesansicht
- Andere Kalender des Geräts (z. B. Dienstkalender) mit anzeigen: nur lesen, nur auf diesem Gerät, nichts davon geht an den Server
- Updates ohne Play Store: GitHub baut die signierte APK, der Server bietet sie unter `/app/` an,
  die App aktualisiert sich selbst (siehe [App installieren](docs/03-app-installieren.md))

## Essen: Choosy

Essensplan, Rezepte und Einkaufsliste bleiben in [Choosy](https://choosy.de). Choosy hat keine
Schnittstelle. Der Knopf **🍽 Essen** öffnet die Choosy-App direkt, bei fehlender App den Play Store.

## Nächste Etappen

2. Allgemeine Listen (z. B. Drogerie, Baumarkt, Urlaub), keine Lebensmittel
3. Aufgaben, Routinen und Punkte mit Belohnungen
4. Bilderrahmen-Modus (z. B. Fotos aus OneDrive)

## API

Alle Endpunkte außer `/api/health` brauchen `Authorization: Bearer <FAMILY_TOKEN>`.

| Methode | Pfad | |
|---|---|---|
| GET | `/api/health` | Lebenszeichen |
| GET | `/api/status` | Version, Microsoft-365-Status, Abgleich je Person |
| GET | `/api/revision` | Änderungszähler (für günstiges Nachfragen) |
| POST | `/api/sync` | Abgleich sofort anstoßen |
| GET/POST | `/api/persons` | Personen lesen / anlegen |
| PUT/DELETE | `/api/persons/{id}` | Person ändern / löschen |
| GET | `/api/events?from=…&to=…` | Termine im Zeitraum (ISO-8601) |
| POST | `/api/events` | Termin anlegen |
| PUT/DELETE | `/api/events/{id}` | Termin ändern / löschen |

Ohne Zugangsschlüssel (die APK enthält keine Geheimnisse):

| Methode | Pfad | |
|---|---|---|
| GET | `/app/` | Download-Seite für die Erstinstallation |
| GET | `/app/version.json` | Aktuelle App-Version (fragt die App für Updates ab) |
| GET | `/app/familienkalender.apk` | Die APK |
