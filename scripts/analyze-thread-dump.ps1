param(
    [string]$ThreadDump = "",
    [string]$Output = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent

if (-not $ThreadDump) {
    $ThreadDump = Join-Path $root "diagnostics\thread-dump.txt"
}

if (-not $Output) {
    $Output = Join-Path $root "docs\step2\thread-dump-summary.txt"
}

if (-not (Test-Path $ThreadDump)) {
    throw "Thread dump не найден: $ThreadDump"
}

$lines = Get-Content $ThreadDump
$states = $lines |
    Select-String -Pattern 'java\.lang\.Thread\.State: (\w+)' |
    ForEach-Object { $_.Matches[0].Groups[1].Value } |
    Group-Object |
    Sort-Object Count -Descending

$threadNames = $lines |
    Select-String -Pattern '^"([^"]+)"' |
    ForEach-Object { $_.Matches[0].Groups[1].Value }

$poolThreads = $threadNames | Where-Object { $_ -like "vacancy-parser-*" }
$httpThreads = $threadNames | Where-Object { $_ -like "http-nio-*" }
$commonPool = $threadNames | Where-Object { $_ -like "ForkJoinPool.commonPool-*" }

$report = @(
    "Thread dump: $ThreadDump",
    "Всего потоков: $($threadNames.Count)",
    "",
    "Состояния потоков:"
)

foreach ($state in $states) {
    $report += "  $($state.Name): $($state.Count)"
}

$report += ""
$report += "Потоки пула разбора: $($poolThreads.Count)"
$report += ($poolThreads | ForEach-Object { "  $_" })
$report += ""
$report += "HTTP-потоки Tomcat: $($httpThreads.Count)"
$report += "Потоки ForkJoinPool.commonPool: $($commonPool.Count)"

$blocked = $lines |
    Select-String -Pattern 'java\.lang\.Thread\.State: BLOCKED' -Context 12,0

$report += ""
$report += "Заблокированные потоки: $($blocked.Count)"

$report -join "`n" | Set-Content $Output -Encoding utf8
Write-Output ($report -join "`n")
Write-Output ""
Write-Output "Сохранено: $Output"
