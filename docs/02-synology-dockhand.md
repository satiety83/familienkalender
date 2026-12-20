# 2. Server auf der Synology betreiben (Dockhand)

Der Server besteht aus zwei Containern: **PostgreSQL** (Datenbank) und **familienkalender-api**.
Das API-Image baut GitHub Actions bei jedem Push auf `main` und lädt es als
`satiety83/familienkalender-api` zu Docker Hub hoch, für Intel/AMD und ARM. Dockhand lädt es von dort.

## Schritt 1: Automatischen Image-Build einrichten (einmalig)

1. **Docker-Hub-Token anlegen:** <https://app.docker.com/settings/personal-access-tokens> →
   **Generate new token**, Beschreibung `GitHub familienkalender`, Berechtigung **Read & Write**.
   Den Token kopieren.
2. **Token in GitHub hinterlegen**, im Projektordner:

   ```powershell
   gh secret set DOCKERHUB_TOKEN --repo satiety83/familienkalender
   ```

   Den Token einfügen, wenn danach gefragt wird. Er landet verschlüsselt in GitHub, nicht im Code.
3. **Docker-Hub-Benutzernamen setzen und ersten Build starten:**

   ```powershell
   gh variable set DOCKERHUB_USERNAME --body satiety83 --repo satiety83/familienkalender
   gh workflow run docker.yml --repo satiety83/familienkalender
   ```

   Solange `DOCKERHUB_USERNAME` fehlt, überspringt GitHub den Build, statt mit Fehler abzubrechen.

   Fortschritt: <https://github.com/satiety83/familienkalender/actions>. Nach ein paar Minuten liegt das Image
   unter <https://hub.docker.com/r/satiety83/familienkalender-api>.

Ab dann baut jeder Push, der den Ordner `backend/` ändert, ein neues Image.
Ein Tag wie `v0.2.0` erzeugt zusätzlich die Image-Version `0.2.0`.

> Ohne GitHub geht es auch: `.\deploy\build-image.ps1` baut das Image lokal als `.tar`-Datei. Diese lädst du in
> DSM → **Container Manager → Image → Hinzufügen → Aus Datei hinzufügen** und setzt in Dockhand
> `API_IMAGE=familienkalender-api:latest`.

## Schritt 2: Stack in Dockhand anlegen

1. Dockhand → **Stacks → Neuer Stack**, Name `familienkalender`
2. Inhalt von `deploy/docker-compose.yml` einfügen
3. Umgebungsvariablen eintragen (Vorlage: `.env.example`):

| Variable | Wert |
|---|---|
| `DB_PASSWORD` | langes Zufallspasswort |
| `FAMILY_TOKEN` | Zugangsschlüssel für die App, mindestens 16 Zeichen |
| `MS_TENANT_ID`, `MS_CLIENT_ID`, `MS_CLIENT_SECRET` | aus Anleitung 1 |
| `API_PORT` | Port auf der Synology, Standard `8095` |
| `API_IMAGE` | optional, Standard `satiety83/familienkalender-api:latest` |
| `APP_RELEASE_CHECK_MINUTES` | optional: wie oft der Server nach neuen App-Versionen auf GitHub schaut, Standard `30` |

Einen Zugangsschlüssel erzeugst du z. B. so:

```powershell
-join ((48..57)+(65..90)+(97..122) | Get-Random -Count 32 | % {[char]$_})
```

4. Stack starten. Im Log von `api` sollte stehen:
   `Familienkalender 0.1.0 startet auf Port 8080 (Microsoft 365: an)`
5. Test im Browser im Heimnetz: `http://<IP der Synology>:8095/api/health` liefert `{"ok":"true"}`

## Schritt 3: Erreichbar von unterwegs (Reverse Proxy + HTTPS)

1. **DNS:** Eine Subdomain, z. B. `kalender.deine-domain.de`, muss auf deine öffentliche IP zeigen
   (A-Record oder CNAME auf deine Synology-DDNS-Adresse).
2. **Router:** Port **443** (TCP) an die Synology weiterleiten. Port 80 nur kurz für Let's Encrypt, falls nötig.
3. **Zertifikat:** DSM → **Systemsteuerung → Sicherheit → Zertifikat → Hinzufügen → Let's Encrypt**
   für `kalender.deine-domain.de`.
4. **Reverse Proxy:** DSM → **Systemsteuerung → Anmeldeportal → Erweitert → Reverse Proxy → Erstellen**
   - Quelle: Protokoll `HTTPS`, Hostname `kalender.deine-domain.de`, Port `443`
   - Ziel: Protokoll `HTTP`, Hostname `localhost`, Port `8095`
5. **Zertifikat zuordnen:** Sicherheit → Zertifikat → **Einstellungen** → beim Dienst
   `kalender.deine-domain.de` das neue Zertifikat wählen.
6. Test von außen (z. B. Handy im Mobilfunk): `https://kalender.deine-domain.de/api/health`

> Ohne gültigen Zugangsschlüssel liefert jede Anfrage außer `/api/health` den Fehler 401.
> Halte den Schlüssel geheim. Er gilt für die ganze Familie.

## Datensicherung

Die Daten liegen im Docker-Volume `familienkalender_pgdata`. Sicherung als SQL-Datei, z. B. als
geplante Aufgabe in DSM (**Systemsteuerung → Aufgabenplaner → Benutzerdefiniertes Skript**, als root, täglich):

```bash
docker exec familienkalender-db-1 pg_dump -U familienkalender familienkalender \
  > /volume1/backup/familienkalender-$(date +%F).sql
```

Termine von Personen mit Microsoft-365-Konto liegen zusätzlich in Outlook.

## Update auf eine neue Version

1. Änderungen auf GitHub pushen. Der Workflow baut das neue Image (etwa 3–5 Minuten).
2. In Dockhand beim Stack **Pull** bzw. **Redeploy mit neuem Image** wählen. Die Datenbank bleibt erhalten.

Neue **App**-Versionen brauchen keinen Redeploy: Der Server holt sie selbst von GitHub
(siehe `03-app-installieren.md`) und speichert sie im Volume `appdata`.
