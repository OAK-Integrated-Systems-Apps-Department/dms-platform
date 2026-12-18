<#
.SYNOPSIS
  Builds the Windows gateway installer with jpackage: an .msi that carries its own Java runtime, so the office PC needs
  no Java installed.

.DESCRIPTION
  -Type msi        (default)  the installer that is published. Needs the WiX Toolset 3.x on PATH (GitHub's windows
                              runners have it). Installs for the signed-in user (no administrator needed), adds Start-menu
                              and desktop shortcuts, and a newer .msi upgrades an older one in place. Uninstalling stops the gateway and removes its sign-in
                              startup entry (a custom main.wxs in packaging\windows); the pairing is kept.
  -Type app-image             a plain folder with "iDocs Gateway.exe", ONLY for trying the program on a developer PC where WiX
                              is missing. It is never published or offered to clients.
  Run from backend\scan-gateway after `mvn package`. The result is written to target\package.
  The installer is NOT code-signed: Windows SmartScreen will warn until it is signed with the organisation's certificate.
#>
param(
    [ValidateSet("app-image", "msi")] [string] $Type = "msi",
    [string] $Version = "",
    [string] $JPackage = "jpackage"
)
$ErrorActionPreference = "Stop"
$jar = Join-Path $PSScriptRoot "target\scan-gateway.jar"
if (-not (Test-Path $jar)) { throw "Build first: mvn package (expected $jar)" }
if (-not $Version) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($jar)
    try {
        $reader = New-Object IO.StreamReader($zip.GetEntry("META-INF/MANIFEST.MF").Open())
        $manifest = $reader.ReadToEnd(); $reader.Dispose()
    } finally { $zip.Dispose() }
    $Version = ([regex]::Match($manifest, "(?m)^Implementation-Version: (.+)$").Groups[1].Value).Trim()
}
# jpackage wants 1-3 numeric parts: 1.4.0-rc1 -> 1.4.0 ; 0.0.1-SNAPSHOT -> 0.0.1
$appVersion = ($Version -replace "[^0-9.].*$", "").Trim(".")
if ($appVersion -notmatch "^\d+(\.\d+){0,2}$") { $appVersion = "0.0.1" }

$in = Join-Path $PSScriptRoot "target\package-in"
$out = Join-Path $PSScriptRoot "target\package"
Remove-Item $in, $out -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory $in, $out | Out-Null
Copy-Item $jar $in

$args = @(
    "--type", $Type, "--name", "iDocs Gateway", "--app-version", $appVersion,
    "--input", $in, "--main-jar", "scan-gateway.jar", "--main-class", "com.oak.dms.gateway.GatewayMain",
    # what `jdeps` reports for the gateway, plus the TLS curves HTTPS needs
    "--add-modules", "java.base,java.desktop,java.naming,java.net.http,java.sql,jdk.crypto.ec",
    "--vendor", "OAK iDocs", "--description", "iDocs scan gateway", "--dest", $out
)
if ($Type -eq "msi") {
    # packaging\windows\main.wxs = jpackage's template + "stop the gateway and remove its start-at-sign-in entry on uninstall"
    $args += @("--resource-dir", (Join-Path $PSScriptRoot "packaging\windows"))
    $args += @("--icon", (Join-Path $PSScriptRoot "packaging\icons\DMS-Gateway.ico")) # the iDocs icon on the .exe, Start menu and desktop shortcuts
    $args += @("--license-file", (Join-Path $PSScriptRoot "packaging\windows\license.rtf")) # the "I accept the terms" page of the installer
    $args += @("--win-dir-chooser") # with the licence page this gives the usual wizard: Welcome > Licence > Folder > Install > Finish, each with Back / Next / Cancel
    $args += @("--win-per-user-install", "--win-menu", "--win-menu-group", "iDocs", "--win-shortcut",
        "--win-upgrade-uuid", "5b1f3c1e-6a3e-4a7e-9b0e-3f2f6d2a8c11") # a fixed id lets a newer MSI upgrade an older one
}
& $JPackage @args
if ($LASTEXITCODE -ne 0) { throw "jpackage failed ($LASTEXITCODE)" }
if ($Type -eq "msi") {
    $msi = Get-ChildItem $out -Filter *.msi | Select-Object -First 1
    if (-not $msi) { throw "jpackage produced no .msi" }
    $final = Join-Path $out "DMS-Gateway-$Version-windows.msi"
    Move-Item $msi.FullName $final -Force
    Write-Host "Wrote $final"
}
Get-ChildItem $out | Format-Table Name, Length
