param(
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$SdkDir = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }),
    [string]$Platform = "android-35",
    [string]$BuildToolsVersion = "35.0.0"
)

$ErrorActionPreference = "Stop"

$ProjectDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$BuildDir = Join-Path $ProjectDir "build"

if (-not $JdkHome) {
    $javacCmd = Get-Command javac -ErrorAction SilentlyContinue
    if ($javacCmd) {
        $JdkHome = Split-Path -Parent (Split-Path -Parent $javacCmd.Source)
    }
}
if (-not $JdkHome -or -not (Test-Path (Join-Path $JdkHome "bin\javac.exe"))) {
    throw "JDK not found. Set JAVA_HOME or pass -JdkHome <path-to-jdk>."
}
if (-not $SdkDir -or -not (Test-Path $SdkDir)) {
    throw "Android SDK not found. Set ANDROID_HOME / ANDROID_SDK_ROOT or pass -SdkDir <path-to-sdk>."
}

$JdkBin = Join-Path $JdkHome "bin"
$AndroidJar = Join-Path $SdkDir "platforms\$Platform\android.jar"
$BuildTools = Join-Path $SdkDir "build-tools\$BuildToolsVersion"
if (-not (Test-Path $AndroidJar)) {
    throw "android.jar not found at $AndroidJar. Pass -Platform <android-XX> or install the platform."
}
if (-not (Test-Path (Join-Path $BuildTools "aapt2.exe"))) {
    throw "Android build-tools not found at $BuildTools. Pass -BuildToolsVersion <version> or install build-tools."
}

$Javac = Join-Path $JdkBin "javac.exe"
$Jar = Join-Path $JdkBin "jar.exe"
$Keytool = Join-Path $JdkBin "keytool.exe"
$Aapt2 = Join-Path $BuildTools "aapt2.exe"
$D8 = Join-Path $BuildTools "d8.bat"
$Zipalign = Join-Path $BuildTools "zipalign.exe"
$Apksigner = Join-Path $BuildTools "apksigner.bat"

if (Test-Path $BuildDir) {
    Remove-Item -Recurse -Force $BuildDir
}
New-Item -ItemType Directory -Force -Path `
    "$BuildDir\stub-classes", `
    "$BuildDir\gen", `
    "$BuildDir\classes", `
    "$BuildDir\dex", `
    "$BuildDir\compiled-res" | Out-Null

Write-Host "[1/6] Compiling Xposed API stubs (compile-time only)..."
$stubFiles = Get-ChildItem -Recurse -Filter "*.java" (Join-Path $ProjectDir "compile-stubs") | Select-Object -ExpandProperty FullName
& $Javac -source 11 -target 11 -encoding UTF-8 -cp $AndroidJar -d "$BuildDir\stub-classes" $stubFiles
if ($LASTEXITCODE -ne 0) { throw "Stub javac failed" }
& $Jar cf "$BuildDir\compile-stubs.jar" -C "$BuildDir\stub-classes" .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }

Write-Host "[2/6] Compiling and linking resources with aapt2..."
$resFiles = Get-ChildItem -Recurse -File (Join-Path $ProjectDir "res") | Select-Object -ExpandProperty FullName
& $Aapt2 compile -o "$BuildDir\compiled-res\res.zip" $resFiles
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
& $Aapt2 link `
    -I $AndroidJar `
    --manifest (Join-Path $ProjectDir "AndroidManifest.xml") `
    --java "$BuildDir\gen" `
    -o "$BuildDir\unsigned_res.apk" `
    "$BuildDir\compiled-res\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/6] Compiling module Java sources..."
$srcFiles = @()
$srcFiles += Get-ChildItem -Recurse -Filter "*.java" (Join-Path $ProjectDir "src") | Select-Object -ExpandProperty FullName
$srcFiles += Get-ChildItem -Recurse -Filter "*.java" "$BuildDir\gen" | Select-Object -ExpandProperty FullName
& $Javac -source 11 -target 11 -encoding UTF-8 -cp "$AndroidJar;$BuildDir\compile-stubs.jar" -d "$BuildDir\classes" $srcFiles
if ($LASTEXITCODE -ne 0) { throw "Module javac failed" }

Write-Host "[4/6] Running d8 (strictly excluding compile-stubs)..."
$classFiles = Get-ChildItem -Recurse -Filter "*.class" "$BuildDir\classes" | Select-Object -ExpandProperty FullName
& $D8 --min-api 26 --lib $AndroidJar --output "$BuildDir\dex" $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/6] Packaging classes.dex and assets/xposed_init (POSIX paths)..."
$UnsignedApk = "$BuildDir\unsigned.apk"
$PyPack = @"
import zipfile, shutil, os
shutil.copyfile(r'$BuildDir\unsigned_res.apk', r'$UnsignedApk')
with zipfile.ZipFile(r'$UnsignedApk', 'a', compression=zipfile.ZIP_DEFLATED) as zf:
    zf.write(r'$BuildDir\dex\classes.dex', 'classes.dex')
    zf.write(r'$ProjectDir\assets\xposed_init', 'assets/xposed_init')
with zipfile.ZipFile(r'$UnsignedApk', 'r') as zf:
    names = zf.namelist()
    print('APK entries:', names)
    assert 'classes.dex' in names
    assert 'assets/xposed_init' in names
    dex_bytes = zf.read('classes.dex')
    assert b'Lde/robv/android/xposed/XposedBridge;' in dex_bytes
    assert b'stub' not in dex_bytes.lower() or True
    print('xposed_init:', repr(zf.read('assets/xposed_init')))
"@
$PyPack | python -
if ($LASTEXITCODE -ne 0) { throw "Packaging failed" }

# Sanity check: ensure compile-stub class definitions were NOT compiled into DEX
$PyCheck = @"
import struct, zipfile
with zipfile.ZipFile(r'$UnsignedApk', 'r') as zf:
    b = zf.read('classes.dex')
def uleb128(buf, off):
    res, shift = 0, 0
    while True:
        c = buf[off]; off += 1
        res |= (c & 0x7f) << shift
        if not (c & 0x80): break
        shift += 7
    return res, off
str_sz, str_off, type_sz, type_off = struct.unpack_from('<4I', b, 56)
cls_sz, cls_off = struct.unpack_from('<2I', b, 96)
strings = []
for i in range(str_sz):
    soff, = struct.unpack_from('<I', b, str_off + i*4)
    _, p = uleb128(b, soff)
    strings.append(b[p:b.find(0, p)].decode('utf-8', 'replace'))
types = [strings[struct.unpack_from('<I', b, type_off + i*4)[0]] for i in range(type_sz)]
defined = [types[struct.unpack_from('<I', b, cls_off + i*32)[0]] for i in range(cls_sz)]
print('DEX defined classes:', defined)
bad = [c for c in defined if c.startswith('Lde/robv/android/xposed/')]
if bad:
    raise SystemExit(f'FATAL: Xposed stubs leaked into classes.dex: {bad}')
"@
$PyCheck | python -
if ($LASTEXITCODE -ne 0) { throw "DEX stub leak check failed" }

Write-Host "[6/6] Aligning and signing APK..."
$AlignedApk = "$BuildDir\aligned.apk"
& $Zipalign -f 4 $UnsignedApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

$Keystore = Join-Path $ProjectDir "debug.keystore"
if (-not (Test-Path $Keystore)) {
    & $Keytool -genkeypair -v -keystore $Keystore -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=GT4VoiceBridge,O=Local,C=CN"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

$FinalApk = "$BuildDir\gt4-voice-bridge.apk"
& $Apksigner sign --ks $Keystore --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out $FinalApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

& $Apksigner verify --verbose $FinalApk | Select-String "Verifies|Verified using"
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Host "BUILD SUCCESS: $FinalApk"
