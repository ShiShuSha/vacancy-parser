param(
    [string]$JmeterHome = "",
    [string]$HostName = "localhost",
    [int]$Port = 8080,
    [int]$StubPort = 8081,
    [switch]$SkipStub
)

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent

if (-not $JmeterHome) {
    $JmeterHome = Join-Path $root "tools\jmeter"
}

$jmeter = Join-Path $JmeterHome "bin\jmeter.bat"
$plan = Join-Path $root "load-tests\vacancy-parser.jmx"
$stubScript = Join-Path $root "load-tests\stub_server.py"

if (-not (Test-Path $jmeter)) {
    throw "JMeter не найден: $jmeter. Запустите .\scripts\setup-step2-tools.ps1"
}

try {
    $health = Invoke-RestMethod "http://${HostName}:${Port}/actuator/health" -TimeoutSec 5
    if ($health.status -ne "UP") {
        throw "Приложение отвечает, но health = $($health.status)"
    }
} catch {
    throw "Приложение на http://${HostName}:${Port} недоступно. Сначала запустите его."
}

$stubProcess = $null
$stubListening = Get-NetTCPConnection -LocalPort $StubPort -State Listen -ErrorAction SilentlyContinue

if (-not $stubListening -and -not $SkipStub) {
    $stubProcess = Start-Process `
        -FilePath "python" `
        -ArgumentList @($stubScript, "--port", "$StubPort") `
        -PassThru `
        -WindowStyle Hidden

    Start-Sleep -Seconds 2

    if ($stubProcess.HasExited) {
        throw "Не удалось запустить стаб на порту $StubPort"
    }
}

try {
    $resultsDir = Join-Path $root "load-tests\results"
    $reportDir = Join-Path $root "load-tests\report"
    $jtl = Join-Path $resultsDir "results.jtl"

    New-Item -ItemType Directory -Force -Path $resultsDir | Out-Null
    New-Item -ItemType Directory -Force -Path (Join-Path $root "docs\step2") | Out-Null
    Remove-Item $reportDir -Recurse -Force -ErrorAction SilentlyContinue
    Remove-Item $jtl -Force -ErrorAction SilentlyContinue

    Write-Output "Запуск JMeter: $plan"
    & $jmeter `
        -n `
        -t $plan `
        -l $jtl `
        -e `
        -o $reportDir `
        "-Jhost=$HostName" `
        "-Jport=$Port" `
        "-JstubPort=$StubPort"

    if ($LASTEXITCODE -ne 0) {
        throw "JMeter завершился с кодом $LASTEXITCODE"
    }

    $rows = Import-Csv $jtl

    if (-not $rows) {
        throw "JMeter не записал результаты в $jtl"
    }

    $firstTimestamp = ($rows | ForEach-Object { [double]$_.timeStamp } | Measure-Object -Minimum).Minimum
    $lastTimestamp = ($rows | ForEach-Object { [double]$_.timeStamp } | Measure-Object -Maximum).Maximum
    $testSeconds = [Math]::Max(($lastTimestamp - $firstTimestamp) / 1000.0, 0.001)

    function Get-Percentile {
        param([double[]]$Values, [double]$Percentile)

        if ($Values.Count -eq 0) {
            return 0
        }

        $index = [Math]::Ceiling(($Percentile / 100.0) * $Values.Count) - 1
        $index = [Math]::Max(0, [Math]::Min($index, $Values.Count - 1))
        return $Values[$index]
    }

    $summary = foreach ($group in ($rows | Group-Object label)) {
        $elapsed = @($group.Group | ForEach-Object { [double]$_.elapsed } | Sort-Object)
        $errors = @($group.Group | Where-Object { $_.success -ne "true" }).Count
        $groupFirst = ($group.Group | ForEach-Object { [double]$_.timeStamp } | Measure-Object -Minimum).Minimum
        $groupLast = ($group.Group | ForEach-Object { [double]$_.timeStamp + [double]$_.elapsed } | Measure-Object -Maximum).Maximum
        $groupSeconds = [Math]::Max(($groupLast - $groupFirst) / 1000.0, 0.001)

        [pscustomobject]@{
            Label       = $group.Name
            Samples     = $group.Count
            Errors      = $errors
            ErrorPct    = [Math]::Round(100.0 * $errors / $group.Count, 2)
            AverageMs   = [Math]::Round(($elapsed | Measure-Object -Average).Average, 2)
            P50Ms       = [Math]::Round((Get-Percentile $elapsed 50), 2)
            P95Ms       = [Math]::Round((Get-Percentile $elapsed 95), 2)
            P99Ms       = [Math]::Round((Get-Percentile $elapsed 99), 2)
            MaxMs       = [Math]::Round(($elapsed | Measure-Object -Maximum).Maximum, 2)
            Throughput  = [Math]::Round($group.Count / $groupSeconds, 2)
        }
    }

    $summary | Format-Table -AutoSize | Out-String | Write-Output
    $summary | Export-Csv (Join-Path $resultsDir "summary.csv") -NoTypeInformation -Encoding UTF8

    $markdown = @(
        "# Результаты JMeter",
        "",
        "Тест: ``load-tests/vacancy-parser.jmx``, длительность: $([Math]::Round($testSeconds, 1)) с.",
        "",
        "| Запрос | Samples | Errors | Error % | Avg, ms | p50, ms | p95, ms | p99, ms | Max, ms | Throughput, req/s |",
        "|--------|---------|--------|---------|---------|---------|---------|---------|---------|-------------------|"
    )

    foreach ($row in $summary) {
        $markdown += "| $($row.Label) | $($row.Samples) | $($row.Errors) | $($row.ErrorPct) | $($row.AverageMs) | $($row.P50Ms) | $($row.P95Ms) | $($row.P99Ms) | $($row.MaxMs) | $($row.Throughput) |"
    }

    $markdown += ""
    $markdown += "HTML-отчёт: ``load-tests/report/index.html``."
    $markdown -join "`n" | Set-Content (Join-Path $root "docs\step2\jmeter-summary.md") -Encoding UTF8
    Write-Output "Сводка сохранена: load-tests/results/summary.csv"
    Write-Output "Markdown: docs/step2/jmeter-summary.md"
} finally {
    if ($stubProcess -and -not $stubProcess.HasExited) {
        Stop-Process -Id $stubProcess.Id -Force
    }
}
