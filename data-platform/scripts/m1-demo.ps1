[CmdletBinding()]
param([ValidateSet('up','stop','daily')][string]$Action='up')
$ErrorActionPreference='Stop'
. "$PSScriptRoot/m1-common.ps1"
$file = Join-Path $M1Root '.env.m1.local'
if (-not (Test-Path -LiteralPath $file)) {
    if ($Action -ne 'up') { throw 'Run m1-demo.ps1 up first' }
    New-M1Environment $file 'libseat-demo-v1' (Join-Path $M1Root '.artifacts/m1/raw')
}
Import-M1Environment $file
$composeArgs=@('compose','--env-file',$file,'-f',(Join-Path $M1Root 'compose.m1.yml'),'-p','libseat-data')
Push-Location $M1Root
try {
    if ($Action -eq 'stop') {
        Invoke-M1Checked docker ($composeArgs+@('stop'))
    } elseif ($Action -eq 'up') {
        Initialize-DemoProjectNames $file 'libseat-data' 'libseat-data-m1' ([ordered]@{source_data='M1_SOURCE';warehouse_data='M1_TARGET'})
        Assert-M1Ports @(15433,15434)
        Invoke-M1Checked uv @('sync','--frozen')
        Invoke-M1Checked docker ($composeArgs+@('up','-d','--wait','--wait-timeout','90'))
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.demo','setup')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion','init')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.demo','seed')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion','run','--mode','full')
    } else {
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion','run','--mode','incremental')
        & uv run --frozen python -m ingestion reconcile
        $reconcileExit=$LASTEXITCODE
        if ($reconcileExit -eq 3) { Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion','repair') }
        elseif ($reconcileExit -ne 0) { throw "Reconcile failed with exit code $reconcileExit" }
    }
} finally { Pop-Location }
