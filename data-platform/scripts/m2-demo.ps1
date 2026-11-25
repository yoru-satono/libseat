[CmdletBinding()]
param([ValidateSet('up','dirty','stop')][string]$Action='up')
$ErrorActionPreference='Stop'
. "$PSScriptRoot/m2-common.ps1"
$m1File=Join-Path $M1Root '.env.m1.local'
$m2File=Join-Path $M1Root '.env.m2.local'
if (-not (Test-Path $m1File)) { throw 'Initialize the persistent M1 demo first' }
Import-M1Environment $m1File
if (-not (Test-Path $m2File)) { New-M2Environment $m2File (Join-Path $M1Root '.artifacts/modeling') }
Import-M2Environment $m2File
$compose=@('compose','--env-file',$m1File,'-f',(Join-Path $M1Root 'compose.m1.yml'),'-p','libseat-data')
Push-Location $M1Root
try {
    if ($Action -eq 'stop') { Invoke-M1Checked docker ($compose+@('stop','warehouse')) }
    elseif ($Action -eq 'up') {
        Initialize-DemoProjectNames $m1File 'libseat-data' 'libseat-data-m1' ([ordered]@{source_data='M1_SOURCE';warehouse_data='M1_TARGET'})
        Assert-M1Ports @(15434)
        Invoke-M1Checked docker ($compose+@('up','-d','--wait','--wait-timeout','90','warehouse'))
        Invoke-M1Checked uv @('run','--frozen','python','-m','modeling','init')
        Invoke-M1Checked uv @('run','--frozen','python','-m','modeling','build','--all')
    } else { Invoke-M1Checked uv @('run','--frozen','python','-m','modeling','build','--dirty') }
} finally { Pop-Location }
