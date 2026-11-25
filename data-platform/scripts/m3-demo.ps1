[CmdletBinding()]
param([ValidateSet('up','status','stop')][string]$Action='up')
$ErrorActionPreference='Stop'
. "$PSScriptRoot/m3-common.ps1"
$m1File=Join-Path $M1Root '.env.m1.local'; $m2File=Join-Path $M1Root '.env.m2.local'; $m3File=Join-Path $M1Root '.env.m3.local'
$fresh=-not (Test-Path $m1File)
if ($fresh -and $Action -ne 'up') { throw 'Initialize the M3 demo first' }
if ($fresh) { New-M1Environment $m1File 'libseat-demo-v1' (Join-Path $M1Root '.artifacts/m1/raw') }
Import-M1Environment $m1File
if (-not (Test-Path $m2File)) { New-M2Environment $m2File (Join-Path $M1Root '.artifacts/modeling') }
Import-M2Environment $m2File
Initialize-M3Files $m3File (Join-Path $M1Root '.artifacts/m3/demo')
$original=@('compose','--env-file',$m1File,'-f',(Join-Path $M1Root 'compose.m1.yml'),'-p','libseat-data','--profile','api')
$airflow=@('compose','--env-file',$m3File,'-f',(Join-Path $M1Root 'compose.m3.yml'),'-p','libseat-airflow')
$started=$false
Push-Location $M1Root
try {
    if ($Action -eq 'stop') {
        Stop-M3Applications $env:M3_RUNTIME_ROOT
        Invoke-M1Checked docker ($airflow+@('stop'))
        Invoke-M1Checked docker ($original+@('stop'))
    } elseif ($Action -eq 'status') {
        Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration.client','status')
    } else {
        Initialize-DemoProjectNames $m1File 'libseat-data' 'libseat-data-m1' ([ordered]@{source_data='M1_SOURCE';warehouse_data='M1_TARGET'})
        Initialize-DemoProjectNames $m3File 'libseat-airflow' 'libseat-data-m3' ([ordered]@{airflow_data='M3_DATABASE';airflow_logs='M3_LOGS'})
        Assert-M1Ports @(15433,15434,18080,18081,15173,11025,18025)
        $started=$true
        Invoke-M1Checked docker ($original+@('up','-d','--wait','--wait-timeout','90'))
        if ($fresh) {
            Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.demo','setup')
            Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion','init')
            Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.demo','seed')
        }
        Invoke-M1Checked uv @('run','--frozen','python','-m','modeling','init')
        Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration','init')
        Start-M3Airflow $m3File -Build
        Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration','recover')
        Start-M3Applications $env:M3_RUNTIME_ROOT
        Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration.client','trigger','--all','--wait')
    }
} catch {
    if ($started) {
        Stop-M3Applications $env:M3_RUNTIME_ROOT
        & docker @($airflow+@('stop'))
        & docker @($original+@('stop'))
    }
    throw
} finally { Pop-Location }
