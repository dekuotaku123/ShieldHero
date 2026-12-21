# Installs (or updates) ShieldHero PC. Run as administrator, e.g. via "Install ShieldHero PC.cmd".
#Requires -RunAsAdministrator
$ErrorActionPreference = 'Stop'
$src = $PSScriptRoot
$dest = Join-Path $env:ProgramFiles 'ShieldHero PC'
$svc = 'ShieldHeroPC'
$task = 'ShieldHero PC Watchdog'

$existing = Get-Service $svc -ErrorAction SilentlyContinue
if ($existing) {
    Write-Host 'ShieldHero PC is already installed; updating it.'
    sc.exe stop $svc | Out-Null
    Start-Sleep -Seconds 3
    if ((Get-Service $svc).Status -ne 'Stopped') {
        Write-Host 'Protection is on, so the files are locked. Turn protection off in the ShieldHero PC app (typed challenge), then run this again.' -ForegroundColor Yellow
        exit 2
    }
}

New-Item -ItemType Directory -Force $dest, (Join-Path $dest 'ui') | Out-Null
# An open dashboard window keeps its files in use, so close it before copying.
Get-Process ShieldHeroPC-Launcher -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Copy-Item (Join-Path $src 'ShieldHeroPC.exe'), (Join-Path $src 'ShieldHeroPC-Launcher.exe'), (Join-Path $src 'adult-domains.txt'), (Join-Path $src 'uninstall.ps1') $dest -Force
Copy-Item (Join-Path $src 'ui\index.html') (Join-Path $dest 'ui\index.html') -Force
Copy-Item (Join-Path $src 'adult-keywords.txt') $dest -Force
# The dashboard app's WebView2 files (Microsoft-signed).
Copy-Item (Join-Path $src '*.dll') $dest -Force
if (Test-Path (Join-Path $dest 'extension')) { Remove-Item -Recurse -Force (Join-Path $dest 'extension') }
Copy-Item (Join-Path $src 'extension') (Join-Path $dest 'extension') -Recurse -Force

if (-not $existing) {
    sc.exe create $svc binPath= "`"$dest\ShieldHeroPC.exe`"" start= auto DisplayName= "ShieldHero PC" | Out-Null
}
sc.exe description $svc "Keeps family DNS filtering, SafeSearch and browser rules on for every browser and app." | Out-Null
sc.exe failure $svc reset= 86400 actions= restart/2000/restart/2000/restart/5000 | Out-Null
sc.exe failureflag $svc 1 | Out-Null

# Watchdog: starts the service again within a minute if it is ever stopped.
schtasks.exe /Create /TN $task /SC MINUTE /MO 1 /RU SYSTEM /RL HIGHEST /TR "sc.exe start $svc" /F | Out-Null

# Start menu shortcut for everyone.
$lnk = Join-Path $env:ProgramData 'Microsoft\Windows\Start Menu\Programs\ShieldHero PC.lnk'
$sh = New-Object -ComObject WScript.Shell
$s = $sh.CreateShortcut($lnk)
$s.TargetPath = Join-Path $dest 'ShieldHeroPC-Launcher.exe'
$s.Description = 'ShieldHero PC'
$s.Save()

sc.exe start $svc | Out-Null
Write-Host 'Waiting for the service...'
for ($i = 0; $i -lt 20; $i++) {
    Start-Sleep -Milliseconds 500
    if (Test-Path (Join-Path $env:ProgramData 'ShieldHeroPC\ui-token.txt')) { break }
}
Write-Host 'ShieldHero PC is installed and protecting this PC.' -ForegroundColor Green
Start-Process (Join-Path $dest 'ShieldHeroPC-Launcher.exe')
