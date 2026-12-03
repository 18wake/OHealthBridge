$ErrorActionPreference = 'Continue'
$ROOT = Join-Path $PWD 'OHealthBridge'
$T = Join-Path $PWD 'analysis\tools'
$BT = Join-Path $T 'android-sdk\build-tools\34.0.0'
$AJ = Join-Path $T 'android-sdk\platforms\android-34\android.jar'
$BUILD = Join-Path $ROOT 'build'
$OUT = Join-Path $ROOT 'OHealthBridge-v2.70.apk'

# 1. api stub (jar 形式提供, 规避沙箱目录枚举限制)
$apiSources = Get-ChildItem -Recurse (Join-Path $ROOT 'apistub') -Filter *.java | ForEach-Object { $_.FullName }
[System.IO.File]::WriteAllLines("$BUILD\api_sources.txt", $apiSources)
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $AJ -d "$BUILD\apistub" "@$BUILD\api_sources.txt" > "$BUILD\log1.txt" 2>&1
Write-Output "1 apistub=$LASTEXITCODE"
jar cf "$BUILD\apistub.jar" -C "$BUILD\apistub" .

# 2. module
$modSources = Get-ChildItem -Recurse (Join-Path $ROOT 'src') -Filter *.java | ForEach-Object { $_.FullName }
[System.IO.File]::WriteAllLines("$BUILD\module_sources.txt", $modSources)
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $AJ -classpath "$BUILD\apistub.jar" -d "$BUILD\obj" -nowarn "@$BUILD\module_sources.txt" > "$BUILD\log2.txt" 2>&1
Write-Output "2 module=$LASTEXITCODE"
if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log2.txt"; exit 1 }

# 3. dex
[System.IO.File]::WriteAllLines("$BUILD\dex_inputs.txt", (Get-ChildItem -Recurse "$BUILD\obj" -Filter *.class | ForEach-Object { $_.FullName }))
java -cp "$BT\lib\d8.jar" com.android.tools.r8.D8 --release --lib $AJ --output "$BUILD\dex" "@$BUILD\dex_inputs.txt" > "$BUILD\log3.txt" 2>&1
Write-Output "3 dex=$LASTEXITCODE"

# 4. package
& "$BT\aapt.exe" package -f -M "$ROOT\AndroidManifest.xml" -S "$ROOT\res" -I $AJ -F "$BUILD\unsigned\base.apk" > "$BUILD\log4.txt" 2>&1
Write-Output "4 aapt=$LASTEXITCODE"
Push-Location "$BUILD\dex"; & "$BT\aapt.exe" add "$BUILD\unsigned\base.apk" classes.dex > $null 2>&1; Pop-Location
Push-Location $ROOT; & "$BT\aapt.exe" add "$BUILD\unsigned\base.apk" META-INF/xposed/java_init.list META-INF/xposed/module.prop META-INF/xposed/scope.list META-INF/OHealthFluidUnlock-LICENSE.txt > $null 2>&1; Pop-Location

# 5. align + sign
& "$BT\zipalign.exe" -f 4 "$BUILD\unsigned\base.apk" "$BUILD\unsigned\aligned.apk" | Out-Null
Write-Output "5 zipalign=$LASTEXITCODE"
if (Test-Path $OUT) { Remove-Item -Force $OUT }
java -cp "$BT\lib\apksigner.jar" com.android.apksigner.ApkSignerTool sign --ks "$ROOT\debug.keystore" --ks-pass pass:android --ks-key-alias androiddebugkey --out $OUT "$BUILD\unsigned\aligned.apk" > "$BUILD\log6.txt" 2>&1
Write-Output "6 sign=$LASTEXITCODE"
java -cp "$BT\lib\apksigner.jar" com.android.apksigner.ApkSignerTool verify $OUT 2>&1 | Select-Object -First 2
Get-Item $OUT | Select-Object Name, Length
