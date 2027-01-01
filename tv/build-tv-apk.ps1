# Generic Android TV Leanback viewer APK build script (no Gradle / Android Studio required).
# Produces a tiny (~17 KB) universal APK compatible with 32-bit armeabi-v7a and 64-bit Android TVs.

param(
    [string]$SdkRoot = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path (Split-Path $PSScriptRoot -Parent) "android\sdk" }),
    [string]$KeystorePath = $(Join-Path (Split-Path $PSScriptRoot -Parent) "android\homecam.jks"),
    [string]$KeyAlias = "homecam",
    [string]$KeystorePass = $env:KEYSTORE_PASS
)

$ErrorActionPreference = "Stop"

$bt  = Join-Path $SdkRoot "build-tools\34.0.0"
$aj  = Join-Path $SdkRoot "platforms\android-34\android.jar"
$d8  = Join-Path $SdkRoot "cmdline-tools\latest\bin\d8.bat"
if (-not (Test-Path $d8)) { $d8 = Join-Path $bt "d8.bat" }

$app = $PSScriptRoot
$out = Join-Path $PSScriptRoot "out"
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$out\compiled", "$out\gen", "$out\classes", "$out\dex" | Out-Null

& "$bt\aapt2.exe" compile --dir "$app\res" -o "$out\compiled\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

& "$bt\aapt2.exe" link -I $aj --manifest "$app\AndroidManifest.xml" --java "$out\gen" -o "$out\base.apk" "$out\compiled\res.zip" --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

$javaFiles = @(Get-ChildItem "$app\src", "$out\gen" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName })
& javac --release 8 -encoding UTF-8 -classpath $aj -d "$out\classes" $javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

$classFiles = @(Get-ChildItem "$out\classes" -Recurse -Filter "*.class" | ForEach-Object { $_.FullName })
& $d8 --release --min-api 24 --lib $aj --output "$out\dex" $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
Copy-Item "$out\base.apk" "$out\unsigned.apk" -Force
$zip = [System.IO.Compression.ZipFile]::Open("$out\unsigned.apk", [System.IO.Compression.ZipArchiveMode]::Update)
try {
    [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$out\dex\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal)
} finally {
    $zip.Dispose()
}

& "$bt\zipalign.exe" -f -p 4 "$out\unsigned.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

if (-not $KeystorePass) {
    $KeystorePass = Read-Host "Enter keystore password"
}

$finalApk = "$out\HomeCamTV.apk"
& "$bt\apksigner.bat" sign --ks $KeystorePath --ks-key-alias $KeyAlias --ks-pass "pass:$KeystorePass" --key-pass "pass:$KeystorePass" `
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
    --out $finalApk "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& "$bt\apksigner.bat" verify $finalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Output "=== SUCCESS: $finalApk ==="
