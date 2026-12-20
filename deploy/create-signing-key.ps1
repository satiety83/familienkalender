# Legt EINMALIG den Signierschlüssel für die Android-App an und hinterlegt ihn als GitHub Secret.
#
# Alle App-Updates müssen mit diesem Schlüssel signiert sein. Geht er verloren, lassen sich
# installierte Apps nicht mehr aktualisieren (nur noch deinstallieren und neu installieren).
# Deshalb: den Ordner mit Schlüssel und Passwort sicher aufbewahren (z. B. im Passwortmanager).
#
# Aufruf im Projektordner:   .\deploy\create-signing-key.ps1
# Voraussetzungen: Android Studio (für keytool) und GitHub CLI (gh auth login).

param(
    [string]$Repo = "satiety83/familienkalender",
    [string]$Folder = (Join-Path ([Environment]::GetFolderPath("MyDocuments")) "Familienkalender-Signierschluessel")
)

$ErrorActionPreference = "Stop"

$keytool = @(
    "$env:JAVA_HOME\bin\keytool.exe",
    "C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe"
) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $keytool) { throw "keytool nicht gefunden. Ist Android Studio installiert?" }

$keystore = Join-Path $Folder "familienkalender-release.jks"
if (Test-Path $keystore) {
    throw "Es gibt schon einen Schlüssel: $keystore`nNicht überschreiben, sonst lassen sich installierte Apps nicht mehr aktualisieren."
}
New-Item -ItemType Directory -Force -Path $Folder | Out-Null

# Zufälliges Passwort (wird nirgends angezeigt)
$bytes = New-Object byte[] 30
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$password = [Convert]::ToBase64String($bytes).Replace('+', 'x').Replace('/', 'y').TrimEnd('=')

$env:FK_KS_PASS = $password
& $keytool -genkeypair -v -storetype PKCS12 -keystore $keystore -alias familienkalender `
    -keyalg RSA -keysize 4096 -validity 10000 `
    -dname "CN=Familienkalender" `
    -storepass:env FK_KS_PASS -keypass:env FK_KS_PASS | Out-Null
Remove-Item Env:FK_KS_PASS
if (-not (Test-Path $keystore)) { throw "Schlüssel konnte nicht angelegt werden" }

$passFile = Join-Path $Folder "PASSWORT.txt"
@"
Familienkalender – Signierschlüssel der Android-App
Schlüsseldatei: familienkalender-release.jks
Alias:          familienkalender
Passwort:       $password

Diesen Ordner sicher aufbewahren (Passwortmanager oder verschlüsseltes Backup).
Ohne Schlüssel und Passwort lassen sich installierte Apps nicht mehr aktualisieren.
"@ | Set-Content -Path $passFile -Encoding UTF8

Write-Host "Schlüssel angelegt in $Folder"

# In GitHub hinterlegen (verschlüsselt, nur für den Release-Workflow lesbar)
$base64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($keystore))
$base64 | gh secret set ANDROID_KEYSTORE_BASE64 --repo $Repo
if ($LASTEXITCODE -ne 0) { throw "gh secret set ANDROID_KEYSTORE_BASE64 fehlgeschlagen" }
$password | gh secret set ANDROID_KEYSTORE_PASSWORD --repo $Repo
if ($LASTEXITCODE -ne 0) { throw "gh secret set ANDROID_KEYSTORE_PASSWORD fehlgeschlagen" }

Write-Host ""
Write-Host "Fertig. GitHub-Secrets ANDROID_KEYSTORE_BASE64 und ANDROID_KEYSTORE_PASSWORD sind gesetzt."
Write-Host "WICHTIG: Ordner $Folder sichern (Passwortmanager/Backup)."
