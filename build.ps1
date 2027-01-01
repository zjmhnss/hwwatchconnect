param(
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$SdkDir = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }),
    [string]$Platform = "android-35",
    [string]$BuildToolsVersion = "35.0.0",
    [string]$PythonExe = "python"
)

$ErrorActionPreference = "Stop"

$ProjectDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$BuildDir = Join-Path $ProjectDir "build"
$DepsCache = Join-Path $ProjectDir "deps-cache"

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
$env:JAVA_HOME = $JdkHome
$env:PATH = "$JdkBin;$env:PATH"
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

# Ensure WearEngine SDK dependencies are cached locally
New-Item -ItemType Directory -Force -Path $DepsCache | Out-Null
$WearEngineAar = Join-Path $DepsCache "wearengine-5.0.3.301.aar"
$WearEngineJar = Join-Path $DepsCache "wearengine-5.0.3.301-classes.jar"
$TasksJar = Join-Path $DepsCache "tasks-1.5.2.301.jar"

if (-not (Test-Path $WearEngineAar)) {
    Write-Host "[0/8] Downloading wearengine-5.0.3.301.aar..."
    Invoke-WebRequest -Uri "https://developer.huawei.com/repo/com/huawei/hms/wearengine/5.0.3.301/wearengine-5.0.3.301.aar" -OutFile $WearEngineAar -UseBasicParsing
}
if (-not (Test-Path $TasksJar)) {
    Write-Host "[0/8] Downloading tasks-1.5.2.301.jar..."
    Invoke-WebRequest -Uri "https://developer.huawei.com/repo/com/huawei/hmf/tasks/1.5.2.301/tasks-1.5.2.301.jar" -OutFile $TasksJar -UseBasicParsing
}
if (-not (Test-Path $WearEngineJar)) {
    $PyExtract = @"
import zipfile
with zipfile.ZipFile(r'$WearEngineAar', 'r') as zf:
    with open(r'$WearEngineJar', 'wb') as f:
        f.write(zf.read('classes.jar'))
"@
    $PyExtract | & $PythonExe -
    if ($LASTEXITCODE -ne 0) { throw "Failed extracting classes.jar from $WearEngineAar" }
}

if (Test-Path $BuildDir) {
    Remove-Item -Recurse -Force $BuildDir
}
New-Item -ItemType Directory -Force -Path `
    "$BuildDir\stub-classes", `
    "$BuildDir\amap-stub-classes", `
    "$BuildDir\bridge-classes", `
    "$BuildDir\bridge-dex", `
    "$BuildDir\gen", `
    "$BuildDir\classes", `
    "$BuildDir\dex", `
    "$BuildDir\compiled-res" | Out-Null

Write-Host "[1/8] Compiling Xposed API stubs (compile-time only)..."
$stubFiles = Get-ChildItem -Recurse -Filter "*.java" (Join-Path $ProjectDir "compile-stubs") | Select-Object -ExpandProperty FullName
& $Javac -source 11 -target 11 -encoding UTF-8 -cp $AndroidJar -d "$BuildDir\stub-classes" $stubFiles
if ($LASTEXITCODE -ne 0) { throw "Stub javac failed" }
& $Jar cf "$BuildDir\compile-stubs.jar" -C "$BuildDir\stub-classes" .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }

Write-Host "[2/8] Compiling Amap wearable stubs (compile-time only)..."
$amapStubFiles = Get-ChildItem -Recurse -Filter "*.java" (Join-Path $ProjectDir "amap-stubs") | Select-Object -ExpandProperty FullName
& $Javac -source 11 -target 11 -encoding UTF-8 -cp $AndroidJar -d "$BuildDir\amap-stub-classes" $amapStubFiles
if ($LASTEXITCODE -ne 0) { throw "Amap stub javac failed" }
& $Jar cf "$BuildDir\amap-stubs.jar" -C "$BuildDir\amap-stub-classes" .
if ($LASTEXITCODE -ne 0) { throw "Amap stub jar failed" }

Write-Host "[3/8] Compiling Amap WearEngine bridge sources..."
$bridgeFiles = Get-ChildItem -Recurse -Filter "*.java" (Join-Path $ProjectDir "bridge-src") | Select-Object -ExpandProperty FullName
& $Javac -source 11 -target 11 -encoding UTF-8 -cp "$AndroidJar;$BuildDir\amap-stubs.jar;$WearEngineJar;$TasksJar" -d "$BuildDir\bridge-classes" $bridgeFiles
if ($LASTEXITCODE -ne 0) { throw "Bridge javac failed" }

Write-Host "[4/8] Running d8 for assets/amap_wear_bridge.dex..."
$bridgeClassFiles = Get-ChildItem -Recurse -Filter "*.class" "$BuildDir\bridge-classes" | Select-Object -ExpandProperty FullName
& $D8 --min-api 26 --lib $AndroidJar --classpath "$BuildDir\amap-stubs.jar" --output "$BuildDir\bridge-dex" $bridgeClassFiles $WearEngineJar $TasksJar
if ($LASTEXITCODE -ne 0) { throw "Bridge d8 failed" }

Write-Host "[5/8] Compiling and linking resources with aapt2..."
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

Write-Host "[6/8] Compiling module Java sources and running d8..."
$srcFiles = @()
$srcFiles += Get-ChildItem -Recurse -Filter "*.java" (Join-Path $ProjectDir "src") | Select-Object -ExpandProperty FullName
$srcFiles += Get-ChildItem -Recurse -Filter "*.java" "$BuildDir\gen" | Select-Object -ExpandProperty FullName
& $Javac -source 11 -target 11 -encoding UTF-8 -cp "$AndroidJar;$BuildDir\compile-stubs.jar" -d "$BuildDir\classes" $srcFiles
if ($LASTEXITCODE -ne 0) { throw "Module javac failed" }
$classFiles = Get-ChildItem -Recurse -Filter "*.class" "$BuildDir\classes" | Select-Object -ExpandProperty FullName
& $D8 --min-api 26 --lib $AndroidJar --output "$BuildDir\dex" $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[7/8] Packaging classes.dex, assets/xposed_init, and assets/amap_wear_bridge.dex..."
$UnsignedApk = "$BuildDir\unsigned.apk"
$PyPack = @"
import zipfile, shutil
shutil.copyfile(r'$BuildDir\unsigned_res.apk', r'$UnsignedApk')
with zipfile.ZipFile(r'$UnsignedApk', 'a', compression=zipfile.ZIP_DEFLATED) as zf:
    zf.write(r'$BuildDir\dex\classes.dex', 'classes.dex')
    zf.write(r'$ProjectDir\assets\xposed_init', 'assets/xposed_init')
    zf.write(r'$BuildDir\bridge-dex\classes.dex', 'assets/amap_wear_bridge.dex')
with zipfile.ZipFile(r'$UnsignedApk', 'r') as zf:
    names = zf.namelist()
    print('APK entries:', names)
    assert 'classes.dex' in names
    assert 'assets/xposed_init' in names
    assert 'assets/amap_wear_bridge.dex' in names
    print('xposed_init:', repr(zf.read('assets/xposed_init')))
    print('classes.dex size:', len(zf.read('classes.dex')))
    print('assets/amap_wear_bridge.dex size:', len(zf.read('assets/amap_wear_bridge.dex')))
"@
$PyPack | & $PythonExe -
if ($LASTEXITCODE -ne 0) { throw "Packaging failed" }

# Sanity check: ensure compile-only stubs did NOT leak into either DEX
$PyCheck = @"
import struct, zipfile
def read_defined_classes(b):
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
    return [types[struct.unpack_from('<I', b, cls_off + i*32)[0]] for i in range(cls_sz)]

with zipfile.ZipFile(r'$UnsignedApk', 'r') as zf:
    main_defs = read_defined_classes(zf.read('classes.dex'))
    bridge_defs = read_defined_classes(zf.read('assets/amap_wear_bridge.dex'))

print('main classes.dex defined count:', len(main_defs), main_defs)
print('bridge dex defined count:', len(bridge_defs))

bad_main = [c for c in main_defs if c.startswith('Lde/robv/android/xposed/') or c.startswith('Lcom/amap/')]
if bad_main:
    raise SystemExit(f'FATAL: stubs leaked into classes.dex: {bad_main}')

bad_bridge = [c for c in bridge_defs if c.startswith('Lde/robv/android/xposed/') or c.startswith('Lcom/amap/')]
if bad_bridge:
    raise SystemExit(f'FATAL: stubs leaked into assets/amap_wear_bridge.dex: {bad_bridge}')

required_bridge = [
    'Lio/github/gt4voicebridge/amapbridge/HuaweiWatchBridgeDevice;',
    'Lcom/huawei/wearengine/HiWear;',
    'Lcom/huawei/hmf/tasks/Tasks;',
]
missing = [c for c in required_bridge if c not in bridge_defs]
if missing:
    raise SystemExit(f'FATAL: missing classes in bridge dex: {missing}')
print('DEX verification passed!')
"@
$PyCheck | & $PythonExe -
if ($LASTEXITCODE -ne 0) { throw "DEX verification failed" }

Write-Host "[8/8] Aligning and signing APK..."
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
