# 1. Microsoft 365 anbinden (App-Registrierung in Entra ID)

Der Server meldet sich als **eigene App** bei Microsoft an (ohne Benutzerpasswort) und liest und schreibt
die Outlook-Kalender der Familienmitglieder. Dafür braucht es einmalig eine App-Registrierung.
Dauer: etwa 10 Minuten. Du brauchst ein Konto mit Admin-Rechten im Tenant.

## Schritt 1: App registrieren

1. Öffne <https://entra.microsoft.com> und melde dich als Admin an.
2. **Anwendungen → App-Registrierungen → Neue Registrierung**
   - Name: `Familienkalender`
   - Unterstützte Kontotypen: **Nur Konten in diesem Organisationsverzeichnis** (Single Tenant)
   - Umleitungs-URI: leer lassen
   - **Registrieren**
3. Auf der Übersichtsseite notieren:
   - **Anwendungs-ID (Client)** → `MS_CLIENT_ID`
   - **Verzeichnis-ID (Mandant)** → `MS_TENANT_ID`

## Schritt 2: Geheimen Clientschlüssel anlegen

1. **Zertifikate & Geheimnisse → Geheime Clientschlüssel → Neuer geheimer Clientschlüssel**
2. Beschreibung `Synology`, Ablauf **24 Monate**
3. Den **Wert** sofort kopieren (er wird nur einmal angezeigt) → `MS_CLIENT_SECRET`

> Trage dir das Ablaufdatum in den Kalender ein. Danach einen neuen Schlüssel anlegen und in Dockhand austauschen.

## Schritt 3: Berechtigung vergeben

Hier gibt es zwei Wege. Wenn in eurem Tenant **nur Familienkonten** sind, reicht Variante A.
Gibt es dort auch andere Postfächer (z. B. Firma), nimm Variante B.

### Variante A: Zugriff auf alle Kalender im Tenant (einfach)

1. **API-Berechtigungen → Berechtigung hinzufügen → Microsoft Graph → Anwendungsberechtigungen**
2. `Calendars.ReadWrite` auswählen → **Berechtigungen hinzufügen**
3. **Administratorzustimmung für <Tenant> erteilen** klicken → Status wird grün

### Variante B: Zugriff nur auf die Familienpostfächer (empfohlen bei gemischtem Tenant)

Hier vergibst du die Berechtigung **nicht** in Entra, sondern über Exchange Online, eingeschränkt auf die Familie
(„RBAC für Anwendungen“).

1. In Entra unter **Unternehmensanwendungen → Familienkalender** die **Objekt-ID** notieren
   (Achtung: die der *Unternehmensanwendung*, nicht die der App-Registrierung).
2. PowerShell als Admin:

```powershell
Install-Module ExchangeOnlineManagement -Scope CurrentUser
Connect-ExchangeOnline

# App in Exchange bekannt machen
New-ServicePrincipal -AppId "<MS_CLIENT_ID>" -ObjectId "<Objekt-ID der Unternehmensanwendung>" -DisplayName "Familienkalender"

# Familienpostfächer markieren (für jedes Familienmitglied)
Set-Mailbox papa@deine-domain.de -CustomAttribute10 "Familie"
Set-Mailbox mama@deine-domain.de -CustomAttribute10 "Familie"

# Bereich "nur Familie" und Rolle zuweisen
New-ManagementScope -Name "Familienkalender" -RecipientRestrictionFilter "CustomAttribute10 -eq 'Familie'"
New-ManagementRoleAssignment -App "<MS_CLIENT_ID>" -Role "Application Calendars.ReadWrite" -CustomResourceScope "Familienkalender"

# Prüfen: einmal für ein Familienpostfach (InScope = True) und eines außerhalb (False)
Test-ServicePrincipalAuthorization -Identity "<MS_CLIENT_ID>" -Resource papa@deine-domain.de
```

Änderungen an Exchange-Rollen brauchen manchmal bis zu einer Stunde, bis sie greifen.

## Schritt 4: Werte eintragen

Die drei Werte kommen in die Umgebungsvariablen des Stacks (siehe `02-synology-dockhand.md`):

```
MS_TENANT_ID=...
MS_CLIENT_ID=...
MS_CLIENT_SECRET=...
```

Danach in der App unter **Einstellungen → Personen** bei jedem Familienmitglied mit eigenem Konto die
Microsoft-365-Adresse eintragen. Kinder ohne Konto bekommen keine Adresse: ihre Termine bleiben nur in der App.

## So funktioniert der Abgleich

- Jede Minute (einstellbar mit `SYNC_INTERVAL_SECONDS`) und sofort nach jeder Änderung in der App.
- Termine aus der App landen im **Standardkalender** der Person in Outlook.
- Termine für mehrere Personen werden in den Kalender **jeder** gewählten Person eingetragen (eine Kopie pro Person). Ändert jemand seine Kopie direkt in Outlook, gilt das nur für diese Kopie; Ändern oder Löschen in der App wirkt auf alle.
- Termine aus Outlook erscheinen in der App, und zwar für 60 Tage zurück und 400 Tage voraus.
- Serientermine werden als einzelne Termine angezeigt. Eine Änderung in der App betrifft nur diesen einen Termin.
- Lange Notizen aus Outlook (z. B. Teams-Einladungen) werden als Text übernommen. Die Formatierung in Outlook
  bleibt erhalten, solange du die Notizen in der App nicht änderst.
- Wird eine Person aus der App gelöscht, bleiben ihre Outlook-Termine unberührt.
- Den Status siehst du in der App unter **Einstellungen → Personen** (letzter Abgleich, Fehler).
