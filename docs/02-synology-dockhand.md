# 2. Server auf der Synology betreiben (Dockhand)

Der Server besteht aus zwei Containern: **PostgreSQL** (Datenbank) und **familienkalender-api**.
Das API-Image wird auf deinem PC gebaut und als Datei auf die Synology übertragen. Es liegt in keiner
öffentlichen Registry.

## Schritt 1: Prozessor der Synology prüfen

DSM → **Systemsteuerung → Infocenter → Allgemein → CPU**.
- Intel/AMD (z. B. DS920+, DS923+, DS224+): `amd64`, das ist der Standard
- ARM (z. B. DS223j, DS124, Realtek): `arm64`

## Schritt 2: Image auf dem PC bauen

Im Projektordner (Docker Desktop muss laufen):

```powershell
.\deploy\build-image.ps1
```

Bei einer ARM-Synology stattdessen `.\deploy\build-image.ps1 -Arch arm64`.
Ergebnis: `deploy\familienkalender-api.tar`, etwa 120 MB.

## Schritt 3: Image auf die Synology laden

Variante über die Oberfläche:
1. Die `.tar` in einen freigegebenen Ordner kopieren (z. B. `\\synology\docker\`)
2. DSM → **Container Manager → Image → Hinzufügen → Aus Datei hinzufügen** → Datei wählen

Variante per SSH:

```bash
sudo docker load -i /volume1/docker/familienkalender-api.tar
```

Dockhand nutzt dieselbe Docker-Installation und sieht das Image danach unter dem Namen `familienkalender-api:latest`.

## Schritt 4: Stack in Dockhand anlegen

1. Dockhand → **Stacks → Neuer Stack**, Name `familienkalender`
2. Inhalt von `deploy/docker-compose.yml` einfügen
3. Umgebungsvariablen eintragen (Vorlage: `.env.example`):

| Variable | Wert |
|---|---|
| `DB_PASSWORD` | langes Zufallspasswort |
| `FAMILY_TOKEN` | Zugangsschlüssel für die App, mindestens 16 Zeichen |
| `MS_TENANT_ID`, `MS_CLIENT_ID`, `MS_CLIENT_SECRET` | aus Anleitung 1 |
| `API_PORT` | Port auf der Synology, Standard `8095` |

Einen Zugangsschlüssel erzeugst du z. B. so:

```powershell
-join ((48..57)+(65..90)+(97..122) | Get-Random -Count 32 | % {[char]$_})
```

4. Stack starten. Im Log von `api` sollte stehen:
   `Familienkalender 0.1.0 startet auf Port 8080 (Microsoft 365: an)`
5. Test im Browser im Heimnetz: `http://<IP der Synology>:8095/api/health` liefert `{"ok":"true"}`

## Schritt 5: Erreichbar von unterwegs (Reverse Proxy + HTTPS)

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

1. Auf dem PC `.\deploy\build-image.ps1` ausführen
2. Die `.tar` wie in Schritt 3 laden
3. In Dockhand den Stack neu bereitstellen (Redeploy). Die Datenbank bleibt erhalten.
