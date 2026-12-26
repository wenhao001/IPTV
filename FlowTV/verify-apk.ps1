param([string]$Apk = "$PSScriptRoot/app/build/outputs/apk/debug/app-debug.apk")
$ErrorActionPreference = 'Stop'
if (!$env:ANDROID_HOME) { throw 'Set ANDROID_HOME to the Android SDK directory' }
$tools = Join-Path $env:ANDROID_HOME 'build-tools/35.0.0'
$apkPath = (Resolve-Path -LiteralPath $Apk).Path
& "$tools/apksigner.bat" verify --verbose $apkPath
if ($LASTEXITCODE) { throw 'Invalid APK signature' }
$info = & "$tools/aapt.exe" dump badging $apkPath
if ($LASTEXITCODE) { throw 'Invalid Android package' }
$info | Select-String "package:|sdkVersion|targetSdkVersion|leanback|touchscreen|launchable-activity"
if (!($info -match "package: name='tv.flowlight.android'")) { throw 'Wrong package' }
$manifest = & "$tools/aapt.exe" dump xmltree $apkPath AndroidManifest.xml
if (!($manifest -match 'android.intent.category.LEANBACK_LAUNCHER')) { throw 'No TV launcher' }
if (!($info -match "uses-feature-not-required: name='android.hardware.touchscreen'")) { throw 'TV requires touchscreen' }
$zip = [System.IO.Compression.ZipFile]::OpenRead($apkPath)
try {
    $index = $zip.GetEntry('assets/tv/index.html')
    $reader = [System.IO.StreamReader]::new($index.Open())
    try { $html = $reader.ReadToEnd() } finally { $reader.Dispose() }
    if ($html -notmatch 'src="\./(assets/[^"]+\.js)"') { throw 'No web bundle' }
    $script = $Matches[1]
    if (!$zip.GetEntry('assets/tv/' + $script)) { throw 'Missing web bundle' }
    if ($zip.GetEntry('assets/test.webm').Length -lt 1000) { throw 'Missing test clip' }
    if ($zip.GetEntry('assets/tv/appinfo.json')) { throw 'Unexpected webOS manifest' }
} finally { $zip.Dispose() }
Get-FileHash -Algorithm SHA256 -LiteralPath $apkPath | Format-List

