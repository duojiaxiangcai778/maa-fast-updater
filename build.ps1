$ErrorActionPreference = 'Continue'
# 仅在本项目内部构建。aapt2 的源路径使用相对路径，兼容中文项目目录。
$srcRoot = $PSScriptRoot
$root = Join-Path $srcRoot ('work\maa-' + [guid]::NewGuid().ToString('N'))

$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$bt      = Join-Path $sdk 'build-tools\34.0.0'
$androidJar = Join-Path $sdk 'platforms\android-34\android.jar'
$build   = Join-Path $root 'build'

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
Push-Location -LiteralPath $root
try {
& (Join-Path $bt 'aapt2.exe') compile --dir 'res' -o 'build\res.zip'
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }
Write-Host '[1/6] resources compiled'

# ---------- 2. link ----------
& (Join-Path $bt 'aapt2.exe') link `
    -o 'build\base.apk' `
    -I $androidJar `
    --manifest 'AndroidManifest.xml' `
    --min-sdk-version 28 --target-sdk-version 34 `
    --version-code 10 --version-name 1.4.3 `
    --auto-add-overlay `
    'build\res.zip'
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }
Write-Host '[2/6] manifest linked'
} finally { Pop-Location }

# Official Shizuku libraries from Maven Central, pinned to the verified release.
$shizuku = @{
    api = '4def9bde498ef8626614c2fc5db9af4749c86f16f6c33e3f5658d35e70bab59b'
    provider = 'b0f18cd9812464ec171c53cac93a819fe411718a3965c311f01eb4de265381b3'
    aidl = '33fe7191cdd69fcb66d649264f3b0c47acb2f3d6343afc05b98dbbff6f221963'
    shared = '4659642c9339be0a26e9c65bb8648f7ad6d8f4a465f557993ccbc78802381635'
}
$libDir=Join-Path $srcRoot 'work'
$depJars=@()
Add-Type -AssemblyName System.IO.Compression.FileSystem
foreach($id in $shizuku.Keys) {
    $aar=Join-Path $libDir ($id+'.aar')
    if(-not (Test-Path -LiteralPath $aar)){
        Invoke-WebRequest -UseBasicParsing -Uri "https://repo.maven.apache.org/maven2/dev/rikka/shizuku/$id/13.1.5/$id-13.1.5.aar" -OutFile $aar -ErrorAction Stop
    }
    if((Get-FileHash -LiteralPath $aar -Algorithm SHA256).Hash -ne $shizuku[$id]){throw "Invalid dependency digest: $id"}
    $dest=Join-Path $build ($id+'.jar')
    $archive=[IO.Compression.ZipFile]::OpenRead($aar)
    try{[IO.Compression.ZipFileExtensions]::ExtractToFile($archive.GetEntry('classes.jar'),$dest,$true)}finally{$archive.Dispose()}
    $depJars+=$dest
}
$javaCp=(@($androidJar)+$depJars) -join ';'
# ---------- 3. javac ----------
$classes = Join-Path $build 'classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$srcs = Get-ChildItem (Join-Path $root 'src') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& javac --release 8 -classpath $javaCp -encoding UTF-8 -nowarn -d $classes @srcs 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
Write-Host "[3/6] java compiled ($($srcs.Count) files)"

# ---------- 4. dex ----------
$jar = Join-Path $build 'classes.jar'
& jar cf $jar -C $classes .
$dexOut = Join-Path $build 'dex'
New-Item -ItemType Directory -Force -Path $dexOut | Out-Null
$d8jar = Join-Path $sdk 'build-tools\35.0.0\lib\d8.jar'
& java -cp $d8jar com.android.tools.r8.D8 --release --min-api 28 --lib $androidJar --output $dexOut $jar @depJars 2>&1 | ForEach-Object { Write-Host $_ }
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
$release = Join-Path $srcRoot 'dist'
[void][IO.Directory]::CreateDirectory($release)
$out = Join-Path $release 'MAA-fast-updater-1.4.3.apk'
$env:MAAFAST_SIGNING_PASS=$ksPass
& (Join-Path $bt 'apksigner.bat') sign `
    --ks $ks --ks-pass env:MAAFAST_SIGNING_PASS --key-pass env:MAAFAST_SIGNING_PASS `
    --min-sdk-version 28 --v1-signing-enabled true --v2-signing-enabled true `
    --out $out (Join-Path $build 'aligned.apk') 2>&1 | ForEach-Object { Write-Host $_ }
$signExit=$LASTEXITCODE
$env:MAAFAST_SIGNING_PASS=$null
if ($signExit -ne 0) { throw 'apksigner failed' }

& (Join-Path $bt 'apksigner.bat') verify --print-certs $out 2>&1 | Select-Object -First 4 | ForEach-Object { Write-Host $_ }
$size = [math]::Round((Get-Item $out).Length / 1KB, 1)
Write-Host "[6/6] signed -> $out ($size KB)"
