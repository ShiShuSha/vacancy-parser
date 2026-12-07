param(
    [int]$ProcessId = 0,
    [string]$OutputDir = "",
    [switch]$HeapDump
)

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent

if (-not $OutputDir) {
    $OutputDir = Join-Path $root "diagnostics"
}

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

if ($ProcessId -eq 0) {
    $connection = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue |
        Select-Object -First 1

    if (-not $connection) {
        throw "Не найден процесс, слушающий порт 8080"
    }

    $ProcessId = $connection.OwningProcess
}

Write-Output "Снимаю диагностику с PID $ProcessId"

jcmd $ProcessId VM.version | Out-File (Join-Path $OutputDir "vm-version.txt") -Encoding utf8
jcmd $ProcessId VM.command_line | Out-File (Join-Path $OutputDir "vm-command-line.txt") -Encoding utf8
jcmd $ProcessId VM.system_properties | Out-File (Join-Path $OutputDir "system-properties.txt") -Encoding utf8
jcmd $ProcessId GC.heap_info | Out-File (Join-Path $OutputDir "heap-info.txt") -Encoding utf8
jcmd $ProcessId GC.class_histogram | Out-File (Join-Path $OutputDir "class-histogram.txt") -Encoding utf8
jcmd $ProcessId Thread.print -l | Out-File (Join-Path $OutputDir "thread-dump.txt") -Encoding utf8

try {
    $jfrPath = Join-Path $OutputDir "app.jfr"
    jcmd $ProcessId JFR.dump "filename=$jfrPath" | Out-File (Join-Path $OutputDir "jfr-dump.txt") -Encoding utf8
} catch {
    Write-Warning "JFR.dump не удался: $($_.Exception.Message)"
}

if ($HeapDump) {
    $heapFile = Join-Path $OutputDir "heapdump.hprof"
    Write-Output "Снимаю heap dump: $heapFile"
    jcmd $ProcessId GC.heap_dump $heapFile
}

Write-Output "Готово. Файлы в $OutputDir"
