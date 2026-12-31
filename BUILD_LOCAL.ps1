param([string]$OutputApk,[string]$SdkDir,[string]$SigningDir)
$ErrorActionPreference='Stop'
$projectDir=$PSScriptRoot
if(-not $SdkDir){$SdkDir=$env:ANDROID_SDK_ROOT}
if(-not $SdkDir){$SdkDir=Join-Path $env:LOCALAPPDATA 'Android\Sdk'}
$toolsDir=Join-Path $sdkDir 'build-tools\35.0.0'
$androidJar=Join-Path $sdkDir 'platforms\android-35\android.jar'
$buildDir=Join-Path $projectDir 'build-manual'
$generatedDir=Join-Path $buildDir 'generated'
$classesDir=Join-Path $buildDir 'classes'
$dexDir=Join-Path $buildDir 'dex'
New-Item -ItemType Directory -Force -Path $buildDir,$generatedDir,$classesDir,$dexDir | Out-Null
if (-not $OutputApk) { $OutputApk=Join-Path $projectDir 'SGuard-v0.8.0.apk' }
$bridgeBuild=Join-Path $buildDir 'bridge'
New-Item -ItemType Directory -Force -Path "$bridgeBuild\classes","$bridgeBuild\dex" | Out-Null
& javac -encoding UTF-8 -source 11 -target 11 -classpath $androidJar -d "$bridgeBuild\classes" (Join-Path $projectDir 'app\src\main\java\local\sguard\bridge\BridgeAuth.java') @(Get-ChildItem -LiteralPath (Join-Path $projectDir 'tools') -Filter '*.java' | ForEach-Object { $_.FullName })
if($LASTEXITCODE){throw 'Shell bridge compile failed'}
& jar cf "$bridgeBuild\bridge-classes.jar" -C "$bridgeBuild\classes" .
if($LASTEXITCODE){throw 'Shell bridge packaging failed'}
& (Join-Path $toolsDir 'd8.bat') --lib $androidJar --min-api 30 --output "$bridgeBuild\dex" "$bridgeBuild\bridge-classes.jar"
if($LASTEXITCODE){throw 'Shell bridge DEX failed'}
& jar cf (Join-Path $projectDir 'app\src\main\assets\sguard-bridge.jar') -C "$bridgeBuild\dex" classes.dex
if($LASTEXITCODE){throw 'Shell bridge asset failed'}
& (Join-Path $toolsDir 'aapt2.exe') compile --dir (Join-Path $projectDir 'app\src\main\res') -o (Join-Path $buildDir 'compiled-res.zip')
if($LASTEXITCODE){throw 'Resource compile failed'}
& (Join-Path $toolsDir 'aapt2.exe') link -o (Join-Path $buildDir 'resources.apk') -I $androidJar -A (Join-Path $projectDir 'app\src\main\assets') --manifest (Join-Path $projectDir 'app\src\main\AndroidManifest.xml') --java $generatedDir --min-sdk-version 30 --target-sdk-version 35 --version-code 26 --version-name 0.8.0 (Join-Path $buildDir 'compiled-res.zip')
if($LASTEXITCODE){throw 'Resource link failed'}
$sourceFiles=@(Get-ChildItem -LiteralPath (Join-Path $projectDir 'app\src\main\java') -Filter '*.java' -Recurse)+@(Get-ChildItem -LiteralPath $generatedDir -Filter '*.java' -Recurse)
$sourceList=Join-Path $buildDir 'sources.txt'
$sourceFiles | ForEach-Object { '"'+($_.FullName -replace '\\','/')+'"' } | Set-Content -LiteralPath $sourceList -Encoding ascii
& javac -encoding UTF-8 -source 11 -target 11 -classpath $androidJar -d $classesDir ('@'+$sourceList)
if($LASTEXITCODE){throw 'Java compile failed'}
& jar cf (Join-Path $buildDir 'classes.jar') -C $classesDir .
if($LASTEXITCODE){throw 'Class packaging failed'}
& (Join-Path $toolsDir 'd8.bat') --lib $androidJar --min-api 30 --output $dexDir (Join-Path $buildDir 'classes.jar')
if($LASTEXITCODE){throw 'DEX compile failed'}
$unsigned=Join-Path $buildDir 'unsigned.apk'
Copy-Item -LiteralPath (Join-Path $buildDir 'resources.apk') -Destination $unsigned -Force
& jar uf $unsigned -C $dexDir classes.dex
if($LASTEXITCODE){throw 'APK packaging failed'}
$aligned=Join-Path $buildDir 'aligned.apk'
& (Join-Path $toolsDir 'zipalign.exe') -p -f 4 $unsigned $aligned
if($LASTEXITCODE){throw 'Alignment failed'}
if(-not $SigningDir){$SigningDir=Join-Path (Split-Path -Parent $projectDir) 'sguard-signing'}
New-Item -ItemType Directory -Force -Path $signingDir | Out-Null
$configPath=Join-Path $signingDir 'signing.json'
$keyPath=Join-Path $signingDir 'sguard.p12'
if(-not (Test-Path -LiteralPath $configPath)) {
    @{password=[guid]::NewGuid().ToString('N')} | ConvertTo-Json | Set-Content -LiteralPath $configPath
}
$signingConfig=Get-Content -LiteralPath $configPath -Raw | ConvertFrom-Json
if(-not (Test-Path -LiteralPath $keyPath)) {
    & keytool -genkeypair -keystore $keyPath -storetype PKCS12 -storepass $signingConfig.password -keypass $signingConfig.password -alias sguard -dname 'CN=S-Guard' -keyalg RSA -keysize 2048 -validity 10000 -noprompt
    if($LASTEXITCODE){throw 'Signing key generation failed'}
}
& (Join-Path $toolsDir 'apksigner.bat') sign --ks $keyPath --ks-key-alias sguard --ks-pass ('pass:'+$signingConfig.password) --out $OutputApk $aligned
if($LASTEXITCODE){throw 'APK signing failed'}
& (Join-Path $toolsDir 'apksigner.bat') verify --print-certs $OutputApk
if($LASTEXITCODE){throw 'APK verification failed'}
Get-Item -LiteralPath $OutputApk | Select-Object Length,FullName


