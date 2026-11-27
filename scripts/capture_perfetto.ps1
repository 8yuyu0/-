param(
    [int]$DurationSeconds = 10
)

$ErrorActionPreference = 'Stop'
$adb = "D:\Android\sdk\platform-tools\adb.exe"
$outDir = "d:\操作系统\work\captures\perfetto_traces"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
if (-not (Test-Path "D:\Android\faceai_build")) {
    cmd /c mklink /J "D:\Android\faceai_build" "d:\操作系统\work" | Out-Null
}

$stamp = Get-Date -Format "yyyyMMdd_HHmmss"
$localTrace = Join-Path $outDir "faceai_trace_$stamp.pftrace"
$asciiTrace = "D:\Android\faceai_build\captures\perfetto_traces\faceai_trace_$stamp.pftrace"
$remoteTrace = "/data/misc/perfetto-traces/faceai_trace.pftrace"

Write-Output "=== 开始采集 $DurationSeconds 秒 Perfetto 系统 Trace ==="
Write-Output "请确保手机屏幕亮屏且 FaceAI OS Lab 正在前台运行..."

$cfg = @"
buffers: {
    size_kb: 32768
    fill_policy: DISCARD
}
data_sources: {
    config {
        name: "linux.ftrace"
        ftrace_config {
            ftrace_events: "sched/sched_switch"
            ftrace_events: "sched/sched_waking"
            ftrace_events: "sched/sched_wakeup_new"
            ftrace_events: "binder/binder_transaction"
            ftrace_events: "binder/binder_transaction_received"
            atrace_categories: "gfx"
            atrace_categories: "view"
            atrace_categories: "camera"
            atrace_categories: "hal"
            atrace_categories: "binder_driver"
            atrace_apps: "com.oslab.faceai"
            atrace_apps: "com.oslab.faceai:ai_inference"
        }
    }
}
duration_ms: $($DurationSeconds * 1000)
"@

$cfg | & $adb shell "perfetto -c - --txt -o $remoteTrace"
& $adb pull $remoteTrace $asciiTrace
Write-Output "`n=== Trace 已保存: $localTrace ==="
Write-Output "请在浏览器打开 https://ui.perfetto.dev 加载该文件，查看 CameraX-Analyzer-1、AI-Worker-*、Binder 事务与内核 sched_switch/sched_waking。"
