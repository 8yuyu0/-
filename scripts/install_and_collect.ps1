param(
    [switch]$PullOnly,
    [switch]$ShowProcesses
)

$ErrorActionPreference = 'Stop'
$adb = "D:\Android\sdk\platform-tools\adb.exe"
$apk = "d:\操作系统\work\app\build\outputs\apk\debug\app-debug.apk"
$pkg = "com.oslab.faceai"

if (-not (Test-Path $adb)) {
    Write-Error "未找到 adb.exe: $adb"
}

Write-Output "=== 检查已连接的 Android 真机 ==="
& $adb devices

if (-not $PullOnly) {
    if (-not (Test-Path $apk)) {
        Write-Error "未找到 APK: $apk，请先编译项目。"
    }
    Write-Output "`n=== 安装调试版 APK ==="
    & $adb install -r $apk
    Write-Output "=== 启动应用 ==="
    & $adb shell am start -n "$pkg/.ui.MainActivity"
    Start-Sleep -Seconds 2
}

if ($ShowProcesses -or (-not $PullOnly)) {
    Write-Output "`n=== 验证双进程 PID (主进程 + :ai_inference) ==="
    & $adb shell "ps -A | grep $pkg"
    Write-Output "`n=== 查看双进程内存占用 (dumpsys meminfo) ==="
    & $adb shell dumpsys meminfo $pkg | Select-String -Pattern "TOTAL PSS|TOTAL:"
    & $adb shell dumpsys meminfo "${pkg}:ai_inference" | Select-String -Pattern "TOTAL PSS|TOTAL:"
}

Write-Output "`n=== 拉取应用导出的原始 CSV 实验数据 ==="
$outDir = "d:\操作系统\work\captures\metrics"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$asciiPullDir = "D:\Android\faceai_build\captures\metrics"
if (-not (Test-Path "D:\Android\faceai_build")) {
    cmd /c mklink /J "D:\Android\faceai_build" "d:\操作系统\work" | Out-Null
}
& $adb pull "/sdcard/Android/data/$pkg/files/metrics/." $asciiPullDir 2>&1
Get-ChildItem $outDir -Filter "*.csv" -ErrorAction SilentlyContinue | Select-Object Name, Length, LastWriteTime

if (Get-ChildItem $outDir -Filter "*.csv" -ErrorAction SilentlyContinue) {
    Write-Output "`n=== 自动计算 N / Mean / P50 / P95 统计汇总 ==="
    python "d:\操作系统\work\scripts\analyze_metrics.py" $outDir
}
