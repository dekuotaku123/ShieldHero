# Removes ShieldHero PC. Only works after protection was turned off in the app (typed challenge).
#Requires -RunAsAdministrator
$ErrorActionPreference = 'Continue'
$dest = Join-Path $env:ProgramFiles 'ShieldHero PC'
$data = Join-Path $env:ProgramData 'ShieldHeroPC'
$svc = 'ShieldHeroPC'

& (Join-Path $dest 'ShieldHeroPC.exe') --cleanup
if ($LASTEXITCODE -eq 2) { exit 2 }

schtasks.exe /Delete /TN 'ShieldHero PC Watchdog' /F | Out-Null
sc.exe stop $svc | Out-Null
Start-Sleep -Seconds 3
sc.exe delete $svc | Out-Null
Remove-Item (Join-Path $env:ProgramData 'Microsoft\Windows\Start Menu\Programs\ShieldHero PC.lnk') -Force -ErrorAction SilentlyContinue
foreach ($d in $dest, $data) {
    if (Test-Path $d) {
        icacls.exe $d /grant:r '*S-1-5-32-544:(OI)(CI)F' /T /C /Q | Out-Null
        Remove-Item $d -Recurse -Force -ErrorAction SilentlyContinue
    }
}
ipconfig.exe /flushdns | Out-Null
Write-Host 'ShieldHero PC has been removed.' -ForegroundColor Green
