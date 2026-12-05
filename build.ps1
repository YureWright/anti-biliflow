# 一键构建 BiliFence（不依赖 Android Studio / Gradle）
# 用法：右键「使用 PowerShell 运行」，或在终端执行  pwsh -File build.ps1

$ErrorActionPreference = 'Stop'

$sdk  = "C:\Users\86136\android-sdk"
$bt   = Join-Path $sdk "build-tools\33.0.2"
$ajar = Join-Path $sdk "platforms\android-33\android.jar"
$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$out  = Join-Path $proj "build"

$env:JAVA_HOME = "C:\Program Files\Java\jdk1.8.0_91"
$env:PATH      = "$env:JAVA_HOME\bin;$env:PATH"
$javac   = Join-Path $env:JAVA_HOME "bin\javac.exe"
$jartool = Join-Path $env:JAVA_HOME "bin\jar.exe"
$keytool = Join-Path $env:JAVA_HOME "bin\keytool.exe"

Write-Host "[1/7] 清理输出目录" -ForegroundColor Cyan
Remove-Item $out -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$out\gen","$out\classes","$out\dex" | Out-Null

Write-Host "[2/7] aapt2 compile 资源" -ForegroundColor Cyan
& "$bt\aapt2.exe" compile --dir "$proj\res" -o "$out\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }

Write-Host "[3/7] aapt2 link 生成基础 APK 与 R.java" -ForegroundColor Cyan
& "$bt\aapt2.exe" link `
    -o "$out\base.apk" `
    -I $ajar `
    --manifest "$proj\AndroidManifest.xml" `
    -R "$out\res.zip" `
    --java "$out\gen" `
    --min-sdk-version 26 `
    --target-sdk-version 33 `
    --version-code 2 `
    --version-name "1.4.1" `
    --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

Write-Host "[4/7] javac 编译 Java 源码" -ForegroundColor Cyan
$srcs = @(Get-ChildItem "$proj\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$gen  = @(Get-ChildItem "$out\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$javacArgs = @("-encoding", "UTF-8", "-source", "8", "-target", "8",
               "-bootclasspath", $ajar, "-classpath", $ajar,
               "-nowarn", "-d", "$out\classes") + $srcs + $gen
& $javac @javacArgs
if ($LASTEXITCODE -ne 0) { throw "javac 编译失败" }

& $jartool cf "$out\classes.jar" -C "$out\classes" .
if ($LASTEXITCODE -ne 0) { throw "打包 classes.jar 失败" }

Write-Host "[5/7] d8 转 dex" -ForegroundColor Cyan
& "$bt\d8.bat" --release --min-api 26 --lib $ajar --output "$out\dex" "$out\classes.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

Write-Host "[6/7] 组装 + 对齐 + 签名" -ForegroundColor Cyan
Copy-Item "$out\base.apk" "$out\unsigned.apk" -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$out\unsigned.apk", 'Update')
[void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
    $zip, "$out\dex\classes.dex", "classes.dex",
    [System.IO.Compression.CompressionLevel]::Optimal)
$zip.Dispose()

& "$bt\zipalign.exe" -p -f 4 "$out\unsigned.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

if (-not (Test-Path "$proj\debug.keystore")) {
    & $keytool -genkeypair -keystore "$proj\debug.keystore" -storepass android -keypass android `
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=Android Debug,O=Android,C=US"
}

$apk = Join-Path $proj "BiliFence-v1.4.1.apk"
& "$bt\apksigner.bat" sign --ks "$proj\debug.keystore" --ks-pass pass:android `
    --key-pass pass:android --ks-key-alias androiddebugkey `
    --min-sdk-version 26 --out $apk "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner 签名失败" }

Write-Host "[7/7] 校验签名" -ForegroundColor Cyan
& "$bt\apksigner.bat" verify --print-certs $apk

Write-Host ""
Write-Host "构建完成 -> $apk" -ForegroundColor Green
Write-Host ("大小: " + [math]::Round((Get-Item $apk).Length / 1KB, 1) + " KB") -ForegroundColor Green