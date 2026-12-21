# Draws the ShieldHero logo (same artwork as the Android launcher icon, android/app/src/main/res/drawable/
# ic_launcher_*.xml) and writes pc\data\shieldhero.ico with 16-256 px images. Run again only if the logo changes.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$root = Split-Path $PSScriptRoot -Parent
$out = Join-Path $root 'data\shieldhero.ico'

function P([double]$x, [double]$y) { New-Object System.Drawing.PointF ([single]$x), ([single]$y) }
function Q($path, $p0, $q, $p3) {   # quadratic curve as a cubic one
    $c1 = P ($p0.X + 2.0 / 3 * ($q.X - $p0.X)) ($p0.Y + 2.0 / 3 * ($q.Y - $p0.Y))
    $c2 = P ($p3.X + 2.0 / 3 * ($q.X - $p3.X)) ($p3.Y + 2.0 / 3 * ($q.Y - $p3.Y))
    $path.AddBezier($p0, $c1, $c2, $p3)
}

function Draw-Logo([int]$size) {
    $bmp = New-Object System.Drawing.Bitmap $size, $size, ([System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = 'AntiAlias'; $g.PixelOffsetMode = 'HighQuality'; $g.Clear([System.Drawing.Color]::Transparent)
    # Android shows the 108-unit canvas through a mask around its middle; use the 18..90 square as the tile.
    $s = $size / 72.0
    $g.ScaleTransform($s, $s); $g.TranslateTransform(-18, -18)

    # Tile: rounded square with the violet gradient.
    $r = 15.0; $tile = New-Object System.Drawing.Drawing2D.GraphicsPath
    $tile.AddArc(18, 18, 2 * $r, 2 * $r, 180, 90); $tile.AddArc(90 - 2 * $r, 18, 2 * $r, 2 * $r, 270, 90)
    $tile.AddArc(90 - 2 * $r, 90 - 2 * $r, 2 * $r, 2 * $r, 0, 90); $tile.AddArc(18, 90 - 2 * $r, 2 * $r, 2 * $r, 90, 90)
    $tile.CloseFigure()
    $grad = New-Object System.Drawing.Drawing2D.LinearGradientBrush (P 54 17), (P 54 91), ([System.Drawing.Color]::White), ([System.Drawing.Color]::White)
    $blend = New-Object System.Drawing.Drawing2D.ColorBlend 3
    $blend.Colors = @([System.Drawing.ColorTranslator]::FromHtml('#DCD0FF'), [System.Drawing.ColorTranslator]::FromHtml('#B19BFA'), [System.Drawing.ColorTranslator]::FromHtml('#7C5CFA'))
    $blend.Positions = @([single]0, [single]0.55, [single]1)
    $grad.InterpolationColors = $blend
    $g.FillPath($grad, $tile)

    # Shield body.
    $ink = New-Object System.Drawing.SolidBrush ([System.Drawing.ColorTranslator]::FromHtml('#111114'))
    $sh = New-Object System.Drawing.Drawing2D.GraphicsPath
    $sh.AddBezier((P 54 29), (P 62 33.5), (P 69.5 35.5), (P 76.5 35.5))
    $sh.AddBezier((P 76.5 35.5), (P 77.6 35.5), (P 78 36.2), (P 78 37.3))
    $sh.AddLine((P 78 37.3), (P 78 53))
    $sh.AddBezier((P 78 53), (P 78 67.5), (P 67.5 77), (P 54 82))
    $sh.AddBezier((P 54 82), (P 40.5 77), (P 30 67.5), (P 30 53))
    $sh.AddLine((P 30 53), (P 30 37.3))
    $sh.AddBezier((P 30 37.3), (P 30 36.2), (P 30.4 35.5), (P 31.5 35.5))
    $sh.AddBezier((P 31.5 35.5), (P 38.5 35.5), (P 46 33.5), (P 54 29))
    $sh.CloseFigure()
    $g.FillPath($ink, $sh)

    # Eyes and pupils.
    $g.FillEllipse([System.Drawing.Brushes]::White, 42.6, 44.8, 8.8, 14.4)
    $g.FillEllipse([System.Drawing.Brushes]::White, 57.6, 44.8, 8.8, 14.4)
    $g.FillEllipse($ink, 46.4, 46.6, 4.0, 5.2)
    $g.FillEllipse($ink, 61.4, 46.6, 4.0, 5.2)

    # Orange spark.
    $sp = New-Object System.Drawing.Drawing2D.GraphicsPath
    Q $sp (P 74 24.5) (P 75.2 30.8) (P 81.5 32)
    Q $sp (P 81.5 32) (P 75.2 33.2) (P 74 39.5)
    Q $sp (P 74 39.5) (P 72.8 33.2) (P 66.5 32)
    Q $sp (P 66.5 32) (P 72.8 30.8) (P 74 24.5)
    $sp.CloseFigure()
    $g.FillPath((New-Object System.Drawing.SolidBrush ([System.Drawing.ColorTranslator]::FromHtml('#FDB45C'))), $sp)
    $g.Dispose()
    return $bmp
}

# Classic DIB entry (32-bit BGRA plus an AND mask) for small sizes; PNG for 256 px. Both load everywhere.
function Dib-Bytes($bmp) {
    $w = $bmp.Width; $h = $bmp.Height
    $ms = New-Object System.IO.MemoryStream; $bw = New-Object System.IO.BinaryWriter $ms
    $bw.Write([int]40); $bw.Write([int]$w); $bw.Write([int]($h * 2)); $bw.Write([int16]1); $bw.Write([int16]32)
    $bw.Write([int]0); $bw.Write([int]0); $bw.Write([int]0); $bw.Write([int]0); $bw.Write([int]0); $bw.Write([int]0)
    for ($y = $h - 1; $y -ge 0; $y--) {
        for ($x = 0; $x -lt $w; $x++) { $c = $bmp.GetPixel($x, $y); $bw.Write([byte]$c.B); $bw.Write([byte]$c.G); $bw.Write([byte]$c.R); $bw.Write([byte]$c.A) }
    }
    $stride = [int]([math]::Ceiling($w / 32.0) * 4)
    for ($y = $h - 1; $y -ge 0; $y--) {
        $row = New-Object byte[] $stride
        for ($x = 0; $x -lt $w; $x++) { if ($bmp.GetPixel($x, $y).A -eq 0) { $row[[int][math]::Floor($x / 8)] = $row[[int][math]::Floor($x / 8)] -bor (0x80 -shr ($x % 8)) } }
        $bw.Write($row)
    }
    $bw.Flush(); return ,$ms.ToArray()
}

$sizes = 16, 20, 24, 32, 40, 48, 64, 128, 256
$images = @()
foreach ($n in $sizes) {
    $bmp = Draw-Logo $n
    if ($n -eq 256) { $ms = New-Object System.IO.MemoryStream; $bmp.Save($ms, [System.Drawing.Imaging.ImageFormat]::Png); $data = $ms.ToArray() }
    else { $data = Dib-Bytes $bmp }
    if ($n -eq 256) { $bmp.Save((Join-Path $root 'data\shieldhero-256.png'), [System.Drawing.Imaging.ImageFormat]::Png) }
    $images += ,@($n, $data)
    $bmp.Dispose()
}
$fs = [System.IO.File]::Create($out); $bw = New-Object System.IO.BinaryWriter $fs
$bw.Write([int16]0); $bw.Write([int16]1); $bw.Write([int16]$images.Count)
$offset = 6 + 16 * $images.Count
foreach ($im in $images) {
    $n = $im[0]; $len = $im[1].Length
    $b = if ($n -ge 256) { 0 } else { $n }
    $bw.Write([byte]$b); $bw.Write([byte]$b); $bw.Write([byte]0); $bw.Write([byte]0)
    $bw.Write([int16]1); $bw.Write([int16]32); $bw.Write([int]$len); $bw.Write([int]$offset)
    $offset += $len
}
foreach ($im in $images) { $bw.Write([byte[]]$im[1]) }
$bw.Close()
Write-Host "Wrote $out ($((Get-Item $out).Length) bytes)"
