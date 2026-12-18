<#
.SYNOPSIS
  Installs the real Windows .msi for the current user (no administrator), checks it, upgrades it with a NEWER .msi while
  the gateway is running, uninstalls it, and checks that everything is gone except the user's pairing. Run by CI and
  runnable on any Windows PC. It cleans up after itself and refuses to run if iDocs Gateway is already installed.

.PARAMETER Msi         the installer under test
.PARAMETER UpgradeMsi  a newer build of the same product (same upgrade code, higher version)
#>
param(
    [Parameter(Mandatory)] [string] $Msi,
    [Parameter(Mandatory)] [string] $UpgradeMsi
)
$ErrorActionPreference = "Stop"
$Msi = (Resolve-Path $Msi).Path; $UpgradeMsi = (Resolve-Path $UpgradeMsi).Path
$install = Join-Path $env:LOCALAPPDATA "iDocs Gateway"
$exe = Join-Path $install "iDocs Gateway.exe"
$data = Join-Path $env:LOCALAPPDATA "DMS-Gateway-Data"          # the pairing lives here, apart from the program
$runKey = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Run"
$runName = "DMS Scan Gateway"
$work = Join-Path ([IO.Path]::GetTempPath()) ("gwsmoke-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
$dataExisted = Test-Path $data
$started = @()
$failures = @()

function Check($name, $ok, $detail = "") {
    if ($ok) { Write-Host "PASS  $name" } else { Write-Host "FAIL  $name  $detail"; $script:failures += $name }
}
function Msiexec($args2) {
    $p = Start-Process msiexec -ArgumentList $args2 -Wait -PassThru
    return $p.ExitCode
}
# What Settings > Apps lists is the Uninstall registry keys (per-user installs live under HKCU). Get-Package does not see a per-user
# MSI on every machine (it found nothing on the CI runner), so read the keys themselves.
$uninstallKeys = @("HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*",
    "HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*",
    "HKLM:\Software\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*")
function AppsEntries { @(Get-ItemProperty $uninstallKeys -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -eq "iDocs Gateway" }) }
function AppsNames { (Get-ItemProperty $uninstallKeys -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like "*Gateway*" -or $_.DisplayName -like "*DMS*" } | ForEach-Object { $_.DisplayName }) -join ", " }
function Shortcuts {
    @(Get-ChildItem (Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs\iDocs") -Filter "iDocs Gateway.lnk" -ErrorAction SilentlyContinue) +
    @(Get-ChildItem ([Environment]::GetFolderPath("Desktop")) -Filter "iDocs Gateway.lnk" -ErrorAction SilentlyContinue)
}
function RunEntry { (Get-ItemProperty $runKey -Name $runName -ErrorAction SilentlyContinue).$runName }

if ((AppsEntries).Count -gt 0 -or (Test-Path $install)) { throw "iDocs Gateway is already installed on this PC; not touching it." }
if (RunEntry) { throw "A '$runName' start-at-sign-in entry already exists; not touching it." }
New-Item -ItemType Directory $work | Out-Null

try {
    # ---- install --------------------------------------------------------------------------------------------------------
    $code = Msiexec "/i `"$Msi`" /qn /l*v `"$work\install.log`""
    Check "install: msiexec exit code 0 (as an ordinary user)" ($code -eq 0) "exit $code"
    Check "install: iDocs Gateway.exe is in %LOCALAPPDATA%\iDocs Gateway" (Test-Path $exe)
    Check "install: a Java runtime is bundled, so no Java is needed" ((Test-Path (Join-Path $install "runtime\bin\server\jvm.dll")) -and (Test-Path (Join-Path $install "app\scan-gateway.jar")))
    Check "install: Start menu and desktop shortcuts" ((Shortcuts).Count -eq 2) "found $((Shortcuts).Count)"
    Check "install: exactly one entry in Apps" ((AppsEntries).Count -eq 1) "found $((AppsEntries).Count); names like DMS/Gateway: [$(AppsNames)]"

    # ---- an unusable pairing code is refused cleanly -------------------------------------------------------------------
    $bad = Start-Process $exe -ArgumentList "--pair", "BADCODE", "--url", "http://127.0.0.1:9" -Wait -PassThru -WorkingDirectory $work
    Check "pairing: an unusable code is refused with exit code 2" ($bad.ExitCode -eq 2) "exit $($bad.ExitCode)"

    # ---- a gateway that is RUNNING while we upgrade, with the sign-in entry the gateway would have registered -------------
    $cfg = Join-Path $work "gateway.properties"
    Set-Content $cfg @("dms.url=http://127.0.0.1:9", "dms.allow.insecure=true", "dms.gateway.key=smoke-test-not-a-real-key",
        "spool.dir=$($work -replace '\\','/')/spool", "heartbeat.interval.seconds=30")
    $env:GATEWAY_CONFIG = $cfg
    $gw = Start-Process $exe -WorkingDirectory $work -PassThru -RedirectStandardOutput (Join-Path $work "gw1.out") -RedirectStandardError (Join-Path $work "gw1.err"); $started += $gw
    Start-Sleep 8
    Check "running: the installed gateway keeps running" (-not $gw.HasExited)
    New-ItemProperty $runKey -Name $runName -Value "`"$exe`"" -PropertyType String -Force | Out-Null
    New-Item -ItemType Directory -Force $data | Out-Null
    Set-Content (Join-Path $data "keep-me.txt") "paired"
    Set-Content (Join-Path $data "gateway.properties") "dms.url=http://127.0.0.1:9"   # the saved pairing

    # ---- upgrade over the top, gateway still running ---------------------------------------------------------------------
    $code = Msiexec "/i `"$UpgradeMsi`" /qn /l*v `"$work\upgrade.log`""
    Check "upgrade: newer .msi installs over the old one (exit 0)" ($code -eq 0) "exit $code"
    Start-Sleep 2
    $gw.Refresh()
    Check "upgrade: the installer stopped the running gateway (no locked files)" $gw.HasExited
    Check "upgrade: program is still installed, one Apps entry, shortcuts kept" ((Test-Path $exe) -and (AppsEntries).Count -eq 1 -and (Shortcuts).Count -eq 2) "apps=$((AppsEntries).Count) shortcuts=$((Shortcuts).Count)"
    Check "upgrade: the start-at-sign-in entry is kept" ([bool](RunEntry))
    Check "upgrade: the pairing folder is untouched" ((Test-Path (Join-Path $data "keep-me.txt")) -and (Test-Path (Join-Path $data "gateway.properties")))

    # ---- uninstall ---------------------------------------------------------------------------------------------------------
    $gw2 = Start-Process $exe -WorkingDirectory $work -PassThru -RedirectStandardOutput (Join-Path $work "gw2.out") -RedirectStandardError (Join-Path $work "gw2.err"); $started += $gw2   # running again when the uninstall starts
    Start-Sleep 5
    $code = Msiexec "/x `"$UpgradeMsi`" /qn /l*v `"$work\uninstall.log`""
    Check "uninstall: msiexec exit code 0" ($code -eq 0) "exit $code"
    Start-Sleep 2
    $gw2.Refresh()
    Check "uninstall: the running gateway was stopped" $gw2.HasExited
    Check "uninstall: program folder is gone" (-not (Test-Path $exe))
    Check "uninstall: the start-at-sign-in entry is removed" (-not (RunEntry))
    Check "uninstall: shortcuts and the Apps entry are gone" ((Shortcuts).Count -eq 0 -and (AppsEntries).Count -eq 0)
    Check "uninstall: the saved pairing (gateway.properties) is deleted" (-not (Test-Path (Join-Path $data "gateway.properties")))
    Check "uninstall: the rest of the data folder is kept" (Test-Path (Join-Path $data "keep-me.txt"))
}
finally {
    foreach ($p in $started) { try { if (-not $p.HasExited) { Stop-Process -Id $p.Id -Force } } catch { } }
    if ((AppsEntries).Count -gt 0) { [void](Msiexec "/x `"$UpgradeMsi`" /qn"); if ((AppsEntries).Count -gt 0) { [void](Msiexec "/x `"$Msi`" /qn") } }
    Remove-ItemProperty $runKey -Name $runName -ErrorAction SilentlyContinue
    Remove-Item Env:GATEWAY_CONFIG -ErrorAction SilentlyContinue
    if (-not $dataExisted) { Remove-Item $data -Recurse -Force -ErrorAction SilentlyContinue }
    if ($failures.Count -eq 0) { Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue } else { Write-Host "logs kept in $work" }
}
if ($failures.Count -gt 0) { Write-Host "$($failures.Count) check(s) FAILED"; exit 1 }
Write-Host "all checks passed"
