# Baut das Server-Image und speichert es als Datei für die Synology.
# Aufruf:  .\deploy\build-image.ps1            (Intel/AMD-Synology, z. B. alle "+"-Modelle)
#          .\deploy\build-image.ps1 -Arch arm64 (ARM-Synology, z. B. "j"- und Value-Modelle)
param(
    [ValidateSet("amd64", "arm64")]
    [string]$Arch = "amd64"
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$tar = Join-Path $PSScriptRoot "familienkalender-api.tar"

docker buildx build --platform "linux/$Arch" -t familienkalender-api:latest --load (Join-Path $root "backend")
if ($LASTEXITCODE -ne 0) { throw "Build fehlgeschlagen" }

docker save -o $tar familienkalender-api:latest
if ($LASTEXITCODE -ne 0) { throw "Speichern fehlgeschlagen" }

Write-Host ""
Write-Host "Fertig: $tar"
Write-Host "Diese Datei auf die Synology kopieren und dort laden (siehe docs\02-synology-dockhand.md)."
