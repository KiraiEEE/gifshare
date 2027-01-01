# Gifshare build script (Windows) - compiles, dexes, links, signs.
# Output: dist\gifshare.apk (pure-Java, runs on arm64-v8a and all other ABIs)
$ErrorActionPreference = "Stop"
$Sdk = "$env:LOCALAPPDATA\Android\Sdk"
$Bt = Join-Path $Sdk "build-tools\34.0.0"
$Jar = Join-Path $Sdk "platforms\android-34\android.jar"
Set-Location $PSScriptRoot
$Out = "build"
$Dist = "dist"
$Ks = Join-Path $PSScriptRoot "debug.keystore"
if (Test-Path $Out) { Remove-Item -Recurse -Force $Out }
New-Item -ItemType Directory -Force "$Out\classes", "$Out\gen", $Dist | Out-Null

Write-Host "[1/6] javac..."
javac -source 8 -target 8 -encoding UTF-8 -nowarn -classpath $Jar -d "$Out\classes" src\*.java
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[2/6] d8 dex..."
& jar cf "$Out\app.jar" -C "$Out\classes" .
& "$Bt\d8.bat" --release --min-api 24 --output $Out "$Out\app.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }
& jar cf "$Out\dex.zip" -C $Out classes.dex

Write-Host "[3/6] aapt2 resources..."
& "$Bt\aapt2.exe" compile --dir res -o "$Out\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[4/6] aapt2 link + add dex..."
& "$Bt\aapt2.exe" link -o "$Out\app-unaligned.apk" --manifest AndroidManifest.xml `
    -I $Jar --java "$Out\gen" "$Out\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }
& jar uf "$Out\app-unaligned.apk" -C $Out classes.dex
if ($LASTEXITCODE -ne 0) { throw "dex inject failed" }

Write-Host "[5/6] zipalign..."
& "$Bt\zipalign.exe" -f -p 4 "$Out\app-unaligned.apk" "$Out\app-aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[6/6] sign..."
$ks = $Ks
if (-not (Test-Path $ks)) {
  keytool -genkeypair -keystore $ks -alias androiddebugkey -keyalg RSA -keysize 2048 `
    -validity 10000 -storepass android -keypass android `
    -dname "CN=Gifshare,O=Gifshare,C=US" | Out-Null
}
& "$Bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android `
    --out "$Dist\gifshare.apk" "$Out\app-aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "sign failed" }

& "$Bt\apksigner.bat" verify --verbose "$Dist\gifshare.apk" | Select-Object -First 6
& "$Bt\aapt2.exe" dump badging "$Dist\gifshare.apk" | Select-String `
    "package:|application-label:|sdkVersion:|targetSdkVersion:|native-code" | ForEach-Object { $_.Line }
Write-Host "BUILD OK: $Dist\gifshare.apk  ($([math]::Round((Get-Item "$Dist\gifshare.apk").Length/1KB,1)) KB)"
