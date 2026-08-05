$ErrorActionPreference = "Stop"

$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$jdk = Get-ChildItem -LiteralPath (Join-Path $projectRoot ".toolchain\jdk") -Directory |
    Select-Object -First 1
$gradle = Get-ChildItem -LiteralPath (Join-Path $projectRoot ".toolchain\gradle") -Directory |
    Select-Object -First 1

if ($null -eq $jdk -or $null -eq $gradle) {
    throw "Portable JDK or Gradle was not found in .toolchain."
}

$env:JAVA_HOME = $jdk.FullName
Remove-Item Env:ANDROID_SDK_HOME -ErrorAction SilentlyContinue
$env:ANDROID_USER_HOME = Join-Path $projectRoot ".toolchain\android-user"

& (Join-Path $gradle.FullName "bin\gradle.bat") `
    --no-daemon `
    --no-problems-report `
    :app:lintDebug `
    :app:assembleDebug

if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

Write-Host "APK: $projectRoot\app\build\outputs\apk\debug\app-debug.apk"
