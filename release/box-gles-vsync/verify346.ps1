param([Parameter(Mandatory)][string]$Apk, [Parameter(Mandatory)][string]$BuildTools)
$ErrorActionPreference = 'Stop'
$info = & (Join-Path $BuildTools 'aapt.exe') dump badging $Apk
if ($LASTEXITCODE -ne 0) { throw 'Unable to inspect APK' }
if ($info -notcontains "application-label:'MiWire'" -or
    ($info | Where-Object { $_ -match "^application-label-.*:" -and $_ -notmatch ":'MiWire'$" })) { throw 'Expected MiWire in every locale' }
if (-not ($info -match "^package: name='com\.miwire\.teste\.gles\.pulsefree' versionCode='346' ")) { throw 'Unexpected package or version' }
if ($info -notcontains "native-code: 'armeabi-v7a'") { throw 'Expected ARMv7' }
& (Join-Path $BuildTools 'apksigner.bat') verify --print-certs $Apk
if ($LASTEXITCODE -ne 0) { throw 'Signature verification failed' }
