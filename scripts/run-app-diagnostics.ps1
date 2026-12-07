param(
    [int]$JmxPort = 9010,
    [string]$HeapSize = "256m",
    [switch]$NoBuild
)

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
$jar = Join-Path $root "target\Parser-0.0.1-SNAPSHOT.jar"
$diagnostics = Join-Path $root "diagnostics"

New-Item -ItemType Directory -Force -Path $diagnostics | Out-Null

if (-not (Test-Path $jar) -and -not $NoBuild) {
    Write-Output "Собираю приложение..."
    & (Join-Path $root "mvnw.cmd") -q -DskipTests package
    if ($LASTEXITCODE -ne 0) {
        throw "Сборка завершилась с кодом $LASTEXITCODE"
    }
}

Remove-Item (Join-Path $diagnostics "app.jfr") -Force -ErrorAction SilentlyContinue
Remove-Item (Join-Path $diagnostics "gc.log") -Force -ErrorAction SilentlyContinue
Remove-Item (Join-Path $diagnostics "app.out.log") -Force -ErrorAction SilentlyContinue
Remove-Item (Join-Path $diagnostics "app.err.log") -Force -ErrorAction SilentlyContinue

$arguments = @(
    "-Xms$HeapSize",
    "-Xmx$HeapSize",
    "-XX:+UseG1GC",
    "-Xlog:gc*:file=$diagnostics\gc.log:time,uptime,level,tags",
    "-XX:StartFlightRecording=filename=$diagnostics\app.jfr,settings=profile,dumponexit=true",
    "-Dcom.sun.management.jmxremote",
    "-Dcom.sun.management.jmxremote.port=$JmxPort",
    "-Dcom.sun.management.jmxremote.authenticate=false",
    "-Dcom.sun.management.jmxremote.ssl=false",
    "-Dcom.sun.management.jmxremote.local.only=true",
    "-jar",
    $jar
)

$process = Start-Process `
    -FilePath "java" `
    -ArgumentList $arguments `
    -PassThru `
    -WindowStyle Hidden `
    -RedirectStandardOutput (Join-Path $diagnostics "app.out.log") `
    -RedirectStandardError (Join-Path $diagnostics "app.err.log")

$process.Id | Set-Content (Join-Path $diagnostics "app.pid")
Write-Output "Приложение запущено: PID $($process.Id), JMX $JmxPort, heap $HeapSize"

$ready = $false

for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep -Seconds 1

    try {
        $health = Invoke-RestMethod "http://localhost:8080/actuator/health" -TimeoutSec 2
        if ($health.status -eq "UP") {
            $ready = $true
            break
        }
    } catch {
    }
}

if (-not $ready) {
    throw "Приложение не стало UP за 60 секунд. Смотрите diagnostics/app.out.log"
}

Write-Output "Приложение готово: http://localhost:8080/actuator/health"
Write-Output "JFR: diagnostics/app.jfr"
Write-Output "GC log: diagnostics/gc.log"
