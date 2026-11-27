$ErrorActionPreference = 'Stop'
$projectDir = Resolve-Path (Join-Path $PSScriptRoot "..")
$junction = "D:\Android\faceai_build"

$env:JAVA_HOME = "D:\Android\jdk-17"
$env:ANDROID_HOME = "D:\Android\sdk"
$env:PATH = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:PATH"

# Windows aidl.exe writes GBK paths into .d files when project path contains Chinese characters,
# so build through a pure-ASCII NTFS junction pointing to the exact same directory.
if ($projectDir.Path -match '[^\x00-\x7F]') {
    if (-not (Test-Path $junction)) {
        cmd /c mklink /J "$junction" "$($projectDir.Path)" | Out-Null
    }
    Set-Location $junction
} else {
    Set-Location $projectDir.Path
}

.\gradlew.bat testDebugUnitTest assembleDebug
$apkPath = Join-Path $projectDir.Path "app\build\outputs\apk\debug\app-debug.apk"
if (Test-Path $apkPath) {
    $info = Get-Item $apkPath
    Write-Output "BUILD OK -> $($info.FullName) ($([math]::Round($info.Length/1MB, 2)) MB)"
}
