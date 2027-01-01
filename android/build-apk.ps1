# Generic standalone Android Hub APK build script (no Gradle / Android Studio required).
# Requires: JDK 11+, Android SDK (ANDROID_HOME), platforms;android-34, build-tools;34.0.0
# Place go2rtc_linux_arm64 at android/app/lib/arm64-v8a/libgo2rtc.so before running.

param(
    [string]$SdkRoot = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $PSScriptRoot "sdk" }),
    [string]$KeystorePath = $(Join-Path $PSScriptRoot "homecam.jks"),
    [string]$KeyAlias = "homecam",
    [string]$KeystorePass = $env:KEYSTORE_PASS
)

$ErrorActionPreference = "Stop"

$bt  = Join-Path $SdkRoot "build-tools\34.0.0"
$aj  = Join-Path $SdkRoot "platforms\android-34\android.jar"
$d8  = Join-Path $SdkRoot "cmdline-tools\latest\bin\d8.bat"
if (-not (Test-Path $d8)) { $d8 = Join-Path $bt "d8.bat" }

$app = Join-Path $PSScriptRoot "app"
if (-not (Test-Path $app)) {
    # Support running directly inside repo layout (android/)
    $app = $PSScriptRoot
}
$assetsWww = Join-Path $app "assets\www"
$repoWww = Join-Path (Split-Path $PSScriptRoot -Parent) "dashboard"
if (-not (Test-Path $assetsWww) -and (Test-Path $repoWww)) {
    New-Item -ItemType Directory -Force -Path $assetsWww | Out-Null
    Copy-Item "$repoWww\*" $assetsWww -Force
}

$soPath = Join-Path $app "lib\arm64-v8a\libgo2rtc.so"
if (-not (Test-Path $soPath)) {
    throw "Missing $soPath. Download go2rtc_linux_arm64 from https://github.com/AlexxIT/go2rtc/releases/latest and place it there."
}

$out = Join-Path $PSScriptRoot "out"
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$out\compiled", "$out\gen", "$out\classes", "$out\dex" | Out-Null

& "$bt\aapt2.exe" compile --dir "$app\res" -o "$out\compiled\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

& "$bt\aapt2.exe" link -I $aj --manifest "$app\AndroidManifest.xml" --java "$out\gen" -A "$app\assets" -o "$out\base.apk" "$out\compiled\res.zip" --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

$javaFiles = @(Get-ChildItem "$app\src", "$out\gen" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName })
& javac --release 8 -encoding UTF-8 -classpath $aj -d "$out\classes" $javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

$classFiles = @(Get-ChildItem "$out\classes" -Recurse -Filter "*.class" | ForEach-Object { $_.FullName })
& $d8 --release --min-api 24 --lib $aj --output "$out\dex" $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

& javac --release 11 -d $out (Join-Path $PSScriptRoot "RepackApk.java")
if ($LASTEXITCODE -ne 0) { throw "javac RepackApk failed" }
& java -cp $out RepackApk "$out\base.apk" "$out\dex\classes.dex" $soPath "$out\unsigned.apk"
if ($LASTEXITCODE -ne 0) { throw "RepackApk failed" }

& "$bt\zipalign.exe" -f -p 4 "$out\unsigned.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

if (-not $KeystorePass) {
    $KeystorePass = Read-Host "Enter keystore password"
}

if (-not (Test-Path $KeystorePath)) {
    $keytool = (Get-Command keytool -ErrorAction SilentlyContinue).Source
    if (-not $keytool) {
        $keytool = (Get-ChildItem "C:\Program Files\Java" -Recurse -Filter "keytool.exe" -ErrorAction SilentlyContinue | Select-Object -First 1).FullName
    }
    if (-not $keytool) { throw "keytool not found" }
    & $keytool -genkeypair -v -keystore $KeystorePath -alias $KeyAlias -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass $KeystorePass -keypass $KeystorePass `
        -dname "CN=Home Hub, OU=Personal, O=Self, L=City, S=State, C=US"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

$finalApk = "$out\HomeHub.apk"
& "$bt\apksigner.bat" sign --ks $KeystorePath --ks-key-alias $KeyAlias --ks-pass "pass:$KeystorePass" --key-pass "pass:$KeystorePass" `
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
    --out $finalApk "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& "$bt\apksigner.bat" verify --verbose $finalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Output "=== SUCCESS: $finalApk ==="
