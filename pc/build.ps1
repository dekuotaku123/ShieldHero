# Builds ShieldHero PC with the C# compiler that ships with Windows (.NET Framework 4.x). No downloads.
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$fw = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$csc = Join-Path $fw 'csc.exe'
$dist = Join-Path $root 'dist'
New-Item -ItemType Directory -Force $dist, (Join-Path $dist 'ui') | Out-Null

$refs = @('System.dll','System.Core.dll','System.Management.dll','System.ServiceProcess.dll','System.Web.Extensions.dll','System.Configuration.Install.dll','System.IO.Compression.dll') |
    ForEach-Object { "/r:" + (Join-Path $fw $_) }
& $csc /nologo /target:exe /platform:anycpu /optimize+ /out:"$dist\ShieldHeroPC.exe" $refs (Get-ChildItem "$root\src\Service\*.cs").FullName
if ($LASTEXITCODE) { throw "Service build failed" }
& $csc /nologo /target:winexe /optimize+ /out:"$dist\ShieldHeroPC-Launcher.exe" "/r:$fw\System.Windows.Forms.dll" "$root\src\Launcher\Launcher.cs"
if ($LASTEXITCODE) { throw "Launcher build failed" }

Copy-Item "$root\ui\index.html" "$dist\ui\index.html" -Force
Copy-Item "$root\data\adult-domains.txt" "$dist\adult-domains.txt" -Force
# The browser extension and its keyword list are shared with ShieldHero Linux.
Copy-Item "$root\..\linux\data\adult-keywords.txt" "$dist\adult-keywords.txt" -Force
if (Test-Path "$dist\extension") { Remove-Item -Recurse -Force "$dist\extension" }
Copy-Item "$root\..\linux\extension" "$dist\extension" -Recurse -Force
Copy-Item "$root\install.ps1", "$root\uninstall.ps1", "$root\Install ShieldHero PC.cmd" $dist -Force -ErrorAction SilentlyContinue
Write-Host "Built to $dist"
