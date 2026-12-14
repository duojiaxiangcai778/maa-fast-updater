$ErrorActionPreference = 'Continue'
# 源目录含中文，aapt2 对非 ASCII 路径不稳，统一切到 ASCII 工作目录构建
$srcRoot = 'F:\【AI项目】\MAA秒更'
$root    = 'F:\_maabuild'
$sdk     = 'F:\android-sdk'
$bt      = Join-Path $sdk 'build-tools\34.0.0'
$androidJar = Join-Path $sdk 'platforms\android-34\android.jar'
$build   = Join-Path $root 'build'

Remove-Item $root -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $build | Out-Null
Copy-Item (Join-Path $srcRoot 'src') $root -Recurse -Force
Copy-Item (Join-Path $srcRoot 'res') $root -Recurse -Force
Copy-Item (Join-Path $srcRoot 'AndroidManifest.xml') $root -Force

# ---------- 0. icon ----------
$iconPath = Join-Path $root 'res\mipmap-xxhdpi\ic_launcher.png'
if (-not (Test-Path $iconPath)) {
    Add-Type -AssemblyName System.Drawing
    $size = 192
    $bmp = New-Object System.Drawing.Bitmap($size, $size)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = 'AntiAlias'
    $g.Clear([System.Drawing.Color]::Transparent)
    $path = New-Object System.Drawing.Drawing2D.GraphicsPath
    $r = 46
    $path.AddArc(0, 0, $r, $r, 180, 90)
    $path.AddArc($size - $r, 0, $r, $r, 270, 90)
    $path.AddArc($size - $r, $size - $r, $r, $r, 0, 90)
    $path.AddArc(0, $size - $r, $r, $r, 90, 90)
    $path.CloseFigure()
    $brush = New-Object System.Drawing.Drawing2D.LinearGradientBrush(
        (New-Object System.Drawing.Point(0, 0)),
        (New-Object System.Drawing.Point($size, $size)),
        [System.Drawing.Color]::FromArgb(255, 56, 189, 248),
        [System.Drawing.Color]::FromArgb(255, 45, 212, 191))
    $g.FillPath($brush, $path)
    $font = New-Object System.Drawing.Font('Segoe UI', 84, [System.Drawing.FontStyle]::Bold, [System.Drawing.GraphicsUnit]::Pixel)
    $fmt = New-Object System.Drawing.StringFormat
    $fmt.Alignment = 'Center'
    $fmt.LineAlignment = 'Center'
    $dark = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 8, 20, 28))
    $g.DrawString('M', $font, $dark, (New-Object System.Drawing.RectangleF(0, -6, $size, $size)), $fmt)
    $bmp.Save($iconPath, [System.Drawing.Imaging.ImageFormat]::Png)
    $g.Dispose(); $bmp.Dispose()
    Copy-Item $iconPath (Join-Path $srcRoot 'res\mipmap-xxhdpi\ic_launcher.png') -Force
    Write-Host '[0/6] icon generated'
} else { Write-Host '[0/6] icon reused' }

# ---------- 1. compile resources ----------
& (Join-Path $bt 'aapt2.exe') compile --dir (Join-Path $root 'res') -o (Join-Path $build 'res.zip')
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }
Write-Host '[1/6] resources compiled'

# ---------- 2. link ----------
& (Join-Path $bt 'aapt2.exe') link `
    -o (Join-Path $build 'base.apk') `
    -I $androidJar `
    --manifest (Join-Path $root 'AndroidManifest.xml') `
    --min-sdk-version 28 --target-sdk-version 34 `
    --version-code 5 --version-name 1.2.1 `
    --auto-add-overlay `
    (Join-Path $build 'res.zip')
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }
Write-Host '[2/6] manifest linked'

# ---------- 3. javac ----------
$classes = Join-Path $build 'classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$srcs = Get-ChildItem (Join-Path $root 'src') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& javac --release 8 -classpath $androidJar -encoding UTF-8 -nowarn -d $classes @srcs 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
Write-Host "[3/6] java compiled ($($srcs.Count) files)"

# ---------- 4. dex ----------
$jar = Join-Path $build 'classes.jar'
& jar cf $jar -C $classes .
$dexOut = Join-Path $build 'dex'
New-Item -ItemType Directory -Force -Path $dexOut | Out-Null
$d8jar = Join-Path $sdk 'build-tools\35.0.0\lib\d8.jar'
& java -cp $d8jar com.android.tools.r8.D8 --release --min-api 28 --lib $androidJar --output $dexOut $jar 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }
if (-not (Test-Path (Join-Path $dexOut 'classes.dex'))) { throw 'd8 produced no classes.dex' }
Write-Host '[4/6] dex built'

# ---------- 5. package ----------
$work = Join-Path $build 'work.apk'
Copy-Item (Join-Path $build 'base.apk') $work -Force
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($work, 'Update')
try {
    $dexFile = Join-Path $dexOut 'classes.dex'
    $existing = $zip.Entries | Where-Object { $_.FullName -eq 'classes.dex' }
    if ($existing) { $existing.Delete() }
    [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $dexFile, 'classes.dex', [System.IO.Compression.CompressionLevel]::Optimal)
} finally { $zip.Dispose() }

& (Join-Path $bt 'zipalign.exe') -f 4 $work (Join-Path $build 'aligned.apk')
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }
Write-Host '[5/6] packaged'

# ---------- 6. sign ----------
# 签名口令从本机 maafast.keystore.properties 或环境变量读，避免把口令写进仓库
$ksPass = $env:MAAFAST_KS_PASS
$ksProps = Join-Path $srcRoot 'maafast.keystore.properties'
if (-not $ksPass -and (Test-Path $ksProps)) {
    Get-Content $ksProps | ForEach-Object {
        if ($_ -match '^\s*pass\s*=\s*(.+)$') { $ksPass = $Matches[1].Trim() }
    }
}
if (-not $ksPass) { throw '缺少签名口令：在 maafast.keystore.properties 写 pass=... 或设置环境变量 MAAFAST_KS_PASS' }
$ks = Join-Path $srcRoot 'maafast.jks'
if (-not (Test-Path $ks)) {
    & keytool -genkeypair -keystore $ks -alias maafast -keyalg RSA -keysize 2048 `
        -validity 10000 -storepass $ksPass -keypass $ksPass `
        -dname 'CN=MAA Fast, OU=jinjin, O=jinjin, C=CN' 2>&1 | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
    Write-Host '      keystore created'
}
$out = Join-Path $srcRoot 'MAA秒更-1.2.1.apk'
& (Join-Path $bt 'apksigner.bat') sign `
    --ks $ks --ks-pass "pass:$ksPass" --key-pass "pass:$ksPass" `
    --min-sdk-version 28 --v1-signing-enabled true --v2-signing-enabled true `
    --out $out (Join-Path $build 'aligned.apk') 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

& (Join-Path $bt 'apksigner.bat') verify --print-certs $out 2>&1 | Select-Object -First 4 | ForEach-Object { Write-Host $_ }
$size = [math]::Round((Get-Item $out).Length / 1KB, 1)
Write-Host "[6/6] signed -> $out ($size KB)"
