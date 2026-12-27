# DualSim Monitor - build script (Windows / PowerShell)
# Usage:
#   $env:JAVA_HOME    = "C:\path\to\jdk17"
#   $env:ANDROID_HOME = "C:\path\to\android-sdk"
#   powershell -ExecutionPolicy Bypass -File .\build.ps1
# Requires: JDK 17, Android SDK (platform android-36 + build-tools 36.0.0), Python 3
# ASCII-only on purpose: Windows PowerShell 5.1 reads BOM-less files as ANSI,
# so any non-ASCII literal (including a Chinese folder name) would break.

$ErrorActionPreference = 'Stop'

$SRC = Split-Path -Parent $MyInvocation.MyCommand.Path

function Find-Toolchain {
    # Search likely roots for a folder literally named "_toolchain" that holds both a jdk and an sdk
    $roots = @('D:\deepseek', (Split-Path -Parent (Split-Path -Parent $SRC)))
    $cands = @()
    foreach ($r in $roots) {
        if (-not (Test-Path $r)) { continue }
        $cands += Get-ChildItem $r -Directory -Recurse -Depth 2 -Filter '_toolchain' -ErrorAction SilentlyContinue
    }
    foreach ($c in $cands) {
        $sdk = Join-Path $c.FullName 'sdk'
        $jdk = Get-ChildItem $c.FullName -Directory -Filter 'jdk*' -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
        if ($jdk -and (Test-Path $sdk)) { return @{ Jdk = $jdk.FullName; Sdk = $sdk } }
    }
    return $null
}

$TOOLCHAIN = Find-Toolchain
$JAVA_HOME    = $env:JAVA_HOME
$ANDROID_HOME = $env:ANDROID_HOME
if (-not $JAVA_HOME -and $TOOLCHAIN)    { $JAVA_HOME = $TOOLCHAIN.Jdk }
if (-not $ANDROID_HOME -and $TOOLCHAIN) { $ANDROID_HOME = $TOOLCHAIN.Sdk }
if (-not $JAVA_HOME)    { throw 'JDK not found - set JAVA_HOME' }
if (-not $ANDROID_HOME) { throw 'Android SDK not found - set ANDROID_HOME' }

$JAVA = Join-Path $JAVA_HOME 'bin'
$PYTHON = if ($env:PYTHON) { $env:PYTHON } else { 'python' }
$BUILD = Join-Path $SRC 'build'

# Tools living under a non-ASCII (e.g. Chinese) path fail on Windows: the JVM
# reports AccessDeniedException on writes and aapt2 fails with "invalid data".
foreach ($p in @($JAVA_HOME, $ANDROID_HOME)) {
    if ($p -match '[^\x00-\x7F]') {
        throw "Tool path contains non-ASCII characters and will not work on Windows:`n  $p`nMove the JDK / Android SDK to an ASCII-only path (e.g. C:\jdk17, C:\android-sdk) and set JAVA_HOME / ANDROID_HOME."
    }
}

# pick newest platform + build-tools available
$PLATFORMS = Get-ChildItem (Join-Path $ANDROID_HOME 'platforms') -Directory -Filter 'android-*' | Sort-Object Name -Descending
$PLATFORM = $PLATFORMS | Where-Object { $_.Name -eq 'android-36' } | Select-Object -First 1
if (-not $PLATFORM) { $PLATFORM = $PLATFORMS | Select-Object -First 1 }
$ANDROID_JAR = Join-Path $PLATFORM.FullName 'android.jar'
$BT = Get-ChildItem (Join-Path $ANDROID_HOME 'build-tools') -Directory | Sort-Object Name -Descending | Select-Object -First 1
$BT = $BT.FullName
if (-not (Test-Path $ANDROID_JAR)) { throw "Missing $ANDROID_JAR" }

$env:JAVA_HOME = $JAVA_HOME
$env:PATH = "$JAVA;$BT;$env:PATH"

if (Test-Path $BUILD) { Remove-Item $BUILD -Recurse -Force }
New-Item -ItemType Directory -Path "$BUILD\stub", "$BUILD\classes", "$BUILD\dex" -Force | Out-Null

Write-Host '--- 1. compile Xposed API stubs (compile-time only, never in dex) ---'
$stubSrc = Get-ChildItem "$SRC\stubs" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& "$JAVA\javac.exe" -encoding UTF-8 -nowarn -source 8 -target 8 -d "$BUILD\stub" $stubSrc
if ($LASTEXITCODE -ne 0) { throw 'stub compile failed' }

Write-Host '--- 2. compile module sources ---'
$srcFiles = Get-ChildItem "$SRC\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& "$JAVA\javac.exe" -encoding UTF-8 -nowarn -source 8 -target 8 -bootclasspath $ANDROID_JAR -classpath "$BUILD\stub" -d "$BUILD\classes" $srcFiles
if ($LASTEXITCODE -ne 0) { throw 'source compile failed' }

Write-Host '--- 3. dex ---'
& "$JAVA\jar.exe" cf "$BUILD\classes.jar" -C "$BUILD\classes" .
& "$BT\d8.bat" --release --min-api 31 --lib $ANDROID_JAR --output "$BUILD\dex" "$BUILD\classes.jar"
if ($LASTEXITCODE -ne 0) { throw 'dex failed' }

Write-Host '--- 4. compile resources and link base APK ---'
& "$BT\aapt2.exe" compile --dir "$SRC\res" -o "$BUILD\res.zip"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }
& "$BT\aapt2.exe" link -o "$BUILD\base.apk" --manifest "$SRC\AndroidManifest.xml" -I $ANDROID_JAR --min-sdk-version 31 --target-sdk-version 37 -R "$BUILD\res.zip" --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '--- 5. pack (inject classes.dex + assets/xposed_init) ---'
& $PYTHON "$SRC\packapk.py" "$BUILD\base.apk" "$BUILD\unsigned.apk" "$BUILD\dex\classes.dex" "$SRC\assets\xposed_init"
if ($LASTEXITCODE -ne 0) { throw 'packapk failed' }

Write-Host '--- 6. sign ---'
$KS = "$BUILD\debug.keystore"
if (-not (Test-Path $KS)) {
    # keytool writes progress to stderr, which PowerShell 5.1 + EAP=Stop treats as fatal
    $ktCmd = '"' + (Join-Path $JAVA 'keytool.exe') + '" -genkeypair -keystore "' + $KS + '" -alias androiddebugkey -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >NUL 2>NUL'
    & cmd.exe /c $ktCmd
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}
& "$BT\zipalign.exe" -f -p 4 "$BUILD\unsigned.apk" "$BUILD\aligned.apk"
$OUT = "$SRC\dualsim-release.apk"
& "$BT\apksigner.bat" sign --ks $KS --ks-pass pass:android --key-pass pass:android --out $OUT "$BUILD\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'sign failed' }

Write-Host "done -> $OUT"
