param([string]$SigningKeystore = (Join-Path $PSScriptRoot 'debug.keystore'))

$ErrorActionPreference = 'Continue'
$ROOT = $PSScriptRoot
$SDK = $env:ANDROID_HOME
if (-not $SDK) { $SDK = Join-Path (Split-Path $ROOT) 'analysis\tools\android-sdk' }
$BT = Join-Path $SDK 'build-tools\36.0.0'
$AJ = Join-Path $SDK 'platforms\android-34\android.jar'
$BUILD = Join-Path $ROOT 'build'
$OUT = Join-Path $ROOT 'OHealthBridge-v2.100.26.apk'
$KotlinLib = $env:KOTLIN_LIB
if (-not $KotlinLib) {
    $compiler = Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists" -Filter 'kotlin-compiler-embeddable-1.9.23.jar' -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($compiler) { $KotlinLib = $compiler.DirectoryName }
}
if (-not (Test-Path "$KotlinLib\kotlin-stdlib-1.9.23.jar")) { throw 'Set KOTLIN_LIB to the Gradle 8.9 lib directory (Kotlin 1.9.23).' }
$stdlib = "$KotlinLib\kotlin-stdlib-1.9.23.jar"
@('apistub','obj','dex','unsigned','aidl') | ForEach-Object {
    $directory = Join-Path $BUILD $_
    if (Test-Path $directory) { Remove-Item -LiteralPath $directory -Recurse -Force }
    New-Item -ItemType Directory -Force $directory | Out-Null
}

$deps = Join-Path $BUILD 'music-deps'
New-Item -ItemType Directory -Force $deps | Out-Null
$artifacts = @(
    @{ Name = 'dexkit.aar'; Url = 'https://repo.maven.apache.org/maven2/org/luckypray/dexkit/2.3.1/dexkit-2.3.1.aar'; Hash = 'DA4448017A2A66DD299DA2A300DB05987E253AA6E865AD7A7879A7A48906B373' },
    @{ Name = 'flatbuffers.jar'; Url = 'https://repo.maven.apache.org/maven2/com/google/flatbuffers/flatbuffers-java/23.5.26/flatbuffers-java-23.5.26.jar'; Hash = '8D10CAC2EA9878896077BA437D76FDB1B9A07F55A863C560BB8A024B04103F8B' },
    @{ Name = 'service.aar'; Url = 'https://repo.maven.apache.org/maven2/io/github/libxposed/service/102.0.0/service-102.0.0.aar'; Hash = 'A665E4AF4638924047F5D5CB610553E15BC2C0EA2CE64A27AFB6DEE257FF014C' },
    @{ Name = 'interface.aar'; Url = 'https://repo.maven.apache.org/maven2/io/github/libxposed/interface/102.0.0/interface-102.0.0.aar'; Hash = '4E0B76D6050BE1D3DC0D35525180AD7D9B60A47FD8D8FE1D18C2BDC840BE9DDB' }
)
foreach ($artifact in $artifacts) {
    $path = Join-Path $deps $artifact.Name
    if (-not (Test-Path $path)) { Invoke-WebRequest -Uri $artifact.Url -OutFile $path }
    if ((Get-FileHash -Algorithm SHA256 $path).Hash -ne $artifact.Hash) { throw "Dependency checksum mismatch: $path" }
}
Push-Location $deps
tar -xf dexkit.aar classes.jar jni
if ($LASTEXITCODE -ne 0) { throw 'DexKit extraction failed' }
Pop-Location
$dexkit = Join-Path $deps 'classes.jar'
$flatbuffers = Join-Path $deps 'flatbuffers.jar'
$serviceJars = foreach ($artifact in @('service', 'interface')) {
    $directory = New-Item -ItemType Directory -Force (Join-Path $deps $artifact)
    tar -xf (Join-Path $deps "$artifact.aar") -C $directory.FullName classes.jar
    if ($LASTEXITCODE -ne 0) { throw "libxposed $artifact extraction failed" }
    Join-Path $directory.FullName 'classes.jar'
}

# 1. api stub (jar 形式提供, 规避沙箱目录枚举限制)
$apiSources = Get-ChildItem -Recurse (Join-Path $ROOT 'apistub') -Filter *.java | ForEach-Object { $_.FullName }
[System.IO.File]::WriteAllLines("$BUILD\api_sources.txt", $apiSources)
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $AJ -d "$BUILD\apistub" "@$BUILD\api_sources.txt" > "$BUILD\log1.txt" 2>&1
Write-Output "1 apistub=$LASTEXITCODE"
if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log1.txt"; exit 1 }
jar cf "$BUILD\apistub.jar" -C "$BUILD\apistub" .

# 2. Generate and compile Xiaomi camera Binder interfaces.
$aidlDir = Join-Path $ROOT 'camera\aidl'
Get-ChildItem -Recurse $aidlDir -Filter *.aidl | ForEach-Object {
    & "$BT\aidl.exe" "-p$SDK\platforms\android-34\framework.aidl" "-I$aidlDir" "-o$BUILD\aidl" $_.FullName
    if ($LASTEXITCODE -ne 0) { throw 'AIDL generation failed' }
}
$aidlSources = Get-ChildItem -Recurse "$BUILD\aidl" -Filter *.java | ForEach-Object { $_.FullName }
[System.IO.File]::WriteAllLines("$BUILD\aidl_sources.txt", $aidlSources)
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $AJ -d "$BUILD\obj" "@$BUILD\aidl_sources.txt"
if ($LASTEXITCODE -ne 0) { throw 'AIDL compilation failed' }

# 3. Compile upstream camera bridge Kotlin; the libxposed stub is compile-only.
$kotlinSources = Get-ChildItem -Recurse "$ROOT\camera\src" -Filter *.kt | ForEach-Object { $_.FullName }
[System.IO.File]::WriteAllLines("$BUILD\kotlin_sources.txt", $kotlinSources)
java -cp "$KotlinLib\*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 11 -classpath "$AJ;$BUILD\apistub.jar;$BUILD\obj;$stdlib;$dexkit;$flatbuffers" -d "$BUILD\obj" "@$BUILD\kotlin_sources.txt"
if ($LASTEXITCODE -ne 0) { throw 'Kotlin compilation failed' }

# 4. module
$modSources = Get-ChildItem -Recurse (Join-Path $ROOT 'src') -Filter *.java | ForEach-Object { $_.FullName }
[System.IO.File]::WriteAllLines("$BUILD\module_sources.txt", $modSources)
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $AJ -classpath "$BUILD\apistub.jar;$BUILD\obj;$stdlib;$dexkit;$flatbuffers;$($serviceJars -join ';')" -d "$BUILD\obj" -nowarn "@$BUILD\module_sources.txt" > "$BUILD\log2.txt" 2>&1
Write-Output "2 module=$LASTEXITCODE"
if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log2.txt"; exit 1 }

# 3. dex
[System.IO.File]::WriteAllLines("$BUILD\dex_inputs.txt", (Get-ChildItem -Recurse "$BUILD\obj" -Filter *.class | ForEach-Object { $_.FullName }))
java -cp "$BT\lib\d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib $AJ --classpath "$BUILD\apistub.jar" --output "$BUILD\dex" "@$BUILD\dex_inputs.txt" "$stdlib" "$dexkit" "$flatbuffers" @serviceJars > "$BUILD\log3.txt" 2>&1
Write-Output "3 dex=$LASTEXITCODE"
if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log3.txt"; exit 1 }

# 4. package
& "$BT\aapt.exe" package -f -M "$ROOT\AndroidManifest.xml" -A "$ROOT\assets" -S "$ROOT\res" -I $AJ -F "$BUILD\unsigned\base.apk" > "$BUILD\log4.txt" 2>&1
Write-Output "4 aapt=$LASTEXITCODE"
Push-Location "$BUILD\dex"; & "$BT\aapt.exe" add "$BUILD\unsigned\base.apk" classes.dex > $null 2>&1; Pop-Location
Push-Location $ROOT; & "$BT\aapt.exe" add "$BUILD\unsigned\base.apk" META-INF/xposed/java_init.list META-INF/xposed/module.prop META-INF/xposed/scope.list META-INF/OHealthFluidUnlock-LICENSE.txt META-INF/DexKit-LICENSE.txt META-INF/FlatBuffers-LICENSE.txt META-INF/libxposed-service-LICENSE.txt > $null 2>&1; Pop-Location

# Include DexKit native libraries for all supported architectures.
foreach ($abi in @('arm64-v8a','armeabi-v7a','x86','x86_64')) {
    $lib = Join-Path $BUILD "native\lib\$abi"
    New-Item -ItemType Directory -Force $lib | Out-Null
    Copy-Item -LiteralPath (Join-Path $deps "jni\$abi\libdexkit.so") -Destination $lib
    Push-Location (Join-Path $BUILD 'native')
    & "$BT\aapt.exe" add "$BUILD\unsigned\base.apk" "lib/$abi/libdexkit.so"
    if ($LASTEXITCODE -ne 0) { throw 'DexKit packaging failed' }
    Pop-Location
}

# 5. align + sign
& "$BT\zipalign.exe" -f 4 "$BUILD\unsigned\base.apk" "$BUILD\unsigned\aligned.apk" | Out-Null
Write-Output "5 zipalign=$LASTEXITCODE"
if (Test-Path $OUT) { Remove-Item -Force $OUT }
java -cp "$BT\lib\apksigner.jar" com.android.apksigner.ApkSignerTool sign --ks $SigningKeystore --ks-pass pass:android --ks-key-alias androiddebugkey --out $OUT "$BUILD\unsigned\aligned.apk" > "$BUILD\log6.txt" 2>&1
Write-Output "6 sign=$LASTEXITCODE"
java -cp "$BT\lib\apksigner.jar" com.android.apksigner.ApkSignerTool verify $OUT 2>&1 | Select-Object -First 2
Get-Item $OUT | Select-Object Name, Length
