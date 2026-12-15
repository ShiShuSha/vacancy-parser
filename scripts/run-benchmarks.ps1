param(
    [string]$Output = "",
    [string]$Profiler = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent

if (-not $Output) {
    $Output = Join-Path $root "docs\step2\jmh-results.txt"
}

Push-Location $root

try {
    $outputDir = Split-Path $Output -Parent
    New-Item -ItemType Directory -Force -Path $outputDir | Out-Null

    Write-Output "Компилирую JMH-бенчмарки..."
    .\mvnw.cmd -q test-compile dependency:build-classpath `
        "-Dmdep.outputFile=target\jmh-classpath.txt" `
        "-Dmdep.includeScope=test"

    if ($LASTEXITCODE -ne 0) {
        throw "Сборка JMH завершилась с кодом $LASTEXITCODE"
    }

    $classpath = (Get-Content "target\jmh-classpath.txt" -Raw).Trim() +
        ";target\test-classes;target\classes"

    $arguments = @(
        "com.example.Parser.benchmark.ParsingStrategiesBenchmark",
        "-rf", "text",
        "-rff", $Output,
        "-wi", "2",
        "-i", "3",
        "-f", "1",
        "-w", "1s",
        "-r", "1s",
        "-jvmArgs", "-Xms512m -Xmx512m"
    )

    if ($Profiler) {
        $arguments += @("-prof", $Profiler)
    }

    Write-Output "Запускаю JMH..."
    java -cp $classpath org.openjdk.jmh.Main @arguments

    if ($LASTEXITCODE -ne 0) {
        throw "JMH завершился с кодом $LASTEXITCODE"
    }

    Write-Output "Результаты: $Output"
} finally {
    Pop-Location
}
