[CmdletBinding()]
param([Parameter(Mandatory)][string]$SourceId,[switch]$ResetDemo)
$ErrorActionPreference='Stop'
. "$PSScriptRoot/m3-common.ps1"
if (-not $ResetDemo) { throw 'This command erases dedicated demo databases. Specify -ResetDemo and the exact -SourceId, or use m3-run.ps1 -All for a non-destructive rebuild.' }
$files=@('.env.m1.local','.env.m2.local','.env.m3.local') | ForEach-Object { Join-Path $M1Root $_ }
Import-M1Environment $files[0]; Import-M2Environment $files[1]; Import-M3Environment $files[2]
if ($SourceId -ne $env:M1_SOURCE_ID) { throw 'Source identity mismatch; no resources changed' }
Push-Location $M1Root
try {
    # Require an online source and warehouse to verify both identities before any destructive step.
    Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration.demo','check-identity')
    $storage=@(Get-DemoVolumeBindings 'libseat-data' 'libseat-data-m1' ([ordered]@{source_data='M1_SOURCE';warehouse_data='M1_TARGET'}))
    $storage+=@(Get-DemoVolumeBindings 'libseat-airflow' 'libseat-data-m3' ([ordered]@{airflow_data='M3_DATABASE';airflow_logs='M3_LOGS'}))
    $backup=Join-Path $M1Root ('.artifacts/m3/reset-backups/'+[DateTimeOffset]::Now.ToString('yyyyMMdd-HHmmss-fff'))
    New-Item -ItemType Directory -Path $backup | Out-Null
    foreach ($file in $files) { Copy-Item -LiteralPath $file -Destination $backup }
    Stop-M3Applications $env:M3_RUNTIME_ROOT
    Invoke-M1Checked docker @('compose','--env-file',$files[2],'-f','compose.m3.yml','-p','libseat-airflow','down','--timeout','5')
    Invoke-M1Checked docker @('compose','--env-file',$files[0],'-f','compose.m1.yml','-p','libseat-data','--profile','api','down','--timeout','5')
    # Legacy volumes are explicitly external to the renamed projects; only these four verified names may be erased.
    foreach ($binding in $storage) { Invoke-M1Checked docker @('volume','rm',$binding.Name) }
    foreach ($file in $files) { Remove-Item -LiteralPath $file }
    foreach ($binding in $storage) {
        [Environment]::SetEnvironmentVariable($binding.Prefix+'_VOLUME_NAME',$null,'Process')
        [Environment]::SetEnvironmentVariable($binding.Prefix+'_VOLUME_EXTERNAL',$null,'Process')
    }
    ./scripts/m3-demo.ps1 up
} finally { Pop-Location }
