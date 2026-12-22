# Builds ShieldHero PC with the C# compiler that ships with Windows (.NET Framework 4.x). No downloads.
# Output: dist\ (the app's files) and out\ShieldHeroPC-Setup-<version>.exe (one installer with everything inside).
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$fw = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$csc = Join-Path $fw 'csc.exe'
$dist = Join-Path $root 'dist'
$out = Join-Path $root 'out'
$common = Join-Path $root 'src\Common\AppInfo.cs'
$manifest = Join-Path $root 'src\Common\admin.manifest'
$icon = Join-Path $root 'data\shieldhero.ico'          # same logo as the Android app (tools\make-icon.ps1)
$logo = Join-Path $root 'data\shieldhero-256.png'
$version = [regex]::Match((Get-Content $common -Raw), 'Version = "([^"]+)"').Groups[1].Value

# Start from an empty dist so nothing stale ends up inside the installer.
if (Test-Path $dist) { Remove-Item -Recurse -Force $dist }
New-Item -ItemType Directory -Force $dist, (Join-Path $dist 'ui'), $out | Out-Null
function Ref($names) { $names | ForEach-Object { "/r:" + (Join-Path $fw $_) } }

# 1. The service (runs as SYSTEM).
$refs = Ref 'System.dll','System.Core.dll','System.Management.dll','System.ServiceProcess.dll','System.Web.Extensions.dll','System.Configuration.Install.dll','System.IO.Compression.dll','System.Drawing.dll'
& $csc /nologo /target:exe /platform:anycpu /optimize+ "/win32icon:$icon" /out:"$dist\ShieldHeroPC.exe" $refs (Get-ChildItem "$root\src\Service\*.cs").FullName $common
if ($LASTEXITCODE) { throw "Service build failed" }

# 2. The dashboard app. It draws the page with Windows' built-in WebView2; its three small Microsoft DLLs live in
#    lib\webview2 (copied from another app on this PC, no download). The loader is the x64 one.
$wv = Join-Path $root 'lib\webview2'
& $csc /nologo /target:winexe /platform:x64 /optimize+ "/win32icon:$icon" /out:"$dist\ShieldHeroPC-Launcher.exe" (Ref 'System.Windows.Forms.dll','System.Drawing.dll') "/r:$wv\Microsoft.Web.WebView2.Core.dll" "/r:$wv\Microsoft.Web.WebView2.WinForms.dll" "$root\src\Launcher\Launcher.cs" $common
if ($LASTEXITCODE) { throw "Launcher build failed" }
Copy-Item "$wv\*.dll" $dist -Force

# 3. The uninstaller (Settings > Apps > Uninstall runs it; it refuses while protection is on).
$uiRefs = Ref 'System.Windows.Forms.dll','System.Drawing.dll','System.ServiceProcess.dll'
& $csc /nologo /target:winexe /platform:anycpu /optimize+ "/win32icon:$icon" "/win32manifest:$manifest" $uiRefs "/resource:$logo,logo.png" "/out:$dist\Uninstall ShieldHero PC.exe" (Get-ChildItem "$root\src\Uninstall\*.cs").FullName $common
if ($LASTEXITCODE) { throw "Uninstaller build failed" }

# 4. Data files.
Copy-Item "$root\ui\index.html" "$dist\ui\index.html" -Force
Copy-Item "$root\data\adult-domains.txt" "$dist\adult-domains.txt" -Force
# The 187 subreddits whitelisted from the start (the same file as lists/whitelist.txt in this repo).
Copy-Item "$root\data\whitelist-builtin.txt" "$dist\whitelist-builtin.txt" -Force
# The ShieldHero browser extension (repo root, based on BlockNSFW, MIT) and the keyword list shared with ShieldHero Linux.
Copy-Item "$root\..\linux\data\adult-keywords.txt" "$dist\adult-keywords.txt" -Force
Copy-Item "$root\..\extension" "$dist\extension" -Recurse -Force

# 5. The installer: every file of dist\ embedded as a resource named payload/<path>.
# Hundreds of files: they go in a response file, the command line would be too long.
$payload = Get-ChildItem $dist -Recurse -File | ForEach-Object {
    '"/resource:' + $_.FullName + ',payload/' + $_.FullName.Substring($dist.Length + 1).Replace('\', '/') + '"'
}
$rsp = Join-Path $out 'setup-payload.rsp'
[IO.File]::WriteAllLines($rsp, [string[]]$payload)
$setup = Join-Path $out "ShieldHeroPC-Setup-$version.exe"
& $csc /nologo /target:winexe /platform:anycpu /optimize+ "/win32icon:$icon" "/win32manifest:$manifest" $uiRefs "/resource:$logo,logo.png" "@$rsp" "/out:$setup" (Get-ChildItem "$root\src\Setup\*.cs").FullName $common
if ($LASTEXITCODE) { throw "Setup build failed" }
Write-Host "Built $dist and $setup"
