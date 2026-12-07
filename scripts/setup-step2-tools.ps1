param(
    [string]$VisualVmVersion = "2.2.2",
    [string]$JmeterVersion = "5.6.3"
)

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
$tools = Join-Path $root "tools"
New-Item -ItemType Directory -Force -Path $tools | Out-Null

function Download-AndExpand {
    param(
        [string]$Url,
        [string]$ZipPath,
        [string]$Destination,
        [string]$ExpectedFile
    )

    if (Test-Path $ExpectedFile) {
        Write-Output "Уже установлено: $ExpectedFile"
        return
    }

    if (-not (Test-Path $ZipPath)) {
        Write-Output "Скачиваю $Url"
        curl.exe -L --retry 3 --retry-delay 2 -o $ZipPath $Url
        if ($LASTEXITCODE -ne 0) {
            throw "Не удалось скачать $Url"
        }
    }

    $extract = "$Destination-extract"
    Remove-Item $extract -Recurse -Force -ErrorAction SilentlyContinue
    Expand-Archive -Path $ZipPath -DestinationPath $extract -Force
    $inner = Get-ChildItem $extract -Directory | Select-Object -First 1

    if (-not $inner) {
        throw "В архиве $ZipPath нет каталога"
    }

    Remove-Item $Destination -Recurse -Force -ErrorAction SilentlyContinue
    Move-Item $inner.FullName $Destination
    Remove-Item $extract -Recurse -Force
}

$visualVmZipName = "visualvm_" + ($VisualVmVersion -replace '\.', '') + ".zip"

Download-AndExpand `
    -Url "https://github.com/oracle/visualvm/releases/download/$VisualVmVersion/$visualVmZipName" `
    -ZipPath (Join-Path $tools "visualvm_$VisualVmVersion.zip") `
    -Destination (Join-Path $tools "visualvm") `
    -ExpectedFile (Join-Path $tools "visualvm\bin\visualvm.exe")

Download-AndExpand `
    -Url "https://archive.apache.org/dist/jmeter/binaries/apache-jmeter-$JmeterVersion.zip" `
    -ZipPath (Join-Path $tools "apache-jmeter-$JmeterVersion.zip") `
    -Destination (Join-Path $tools "jmeter") `
    -ExpectedFile (Join-Path $tools "jmeter\bin\jmeter.bat")

Write-Output ""
Write-Output "VisualVM: $(Join-Path $tools 'visualvm\bin\visualvm.exe')"
Write-Output "JMeter:   $(Join-Path $tools 'jmeter\bin\jmeter.bat')"
