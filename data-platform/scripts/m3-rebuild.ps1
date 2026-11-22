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
    foreach ($project in @('libseat-data-m1','libseat-data-m3')) {
        $volumes=& docker volume ls -q --filter "label=com.docker.compose.project=$project"
        foreach ($volume in $volumes) {
            $owner=& docker volume inspect --format '{{index .Labels "com.docker.compose.project"}}' $volume
            if ($LASTEXITCODE -ne 0 -or $owner -ne $project) { throw 'Demo volume ownership mismatch' }
        }
    }
    $backup=Join-Path $M1Root ('.artifacts/m3/reset-backups/'+[DateTimeOffset]::Now.ToString('yyyyMMdd-HHmmss-fff'))
    New-Item -ItemType Directory -Path $backup | Out-Null
    foreach ($file in $files) { Copy-Item -LiteralPath $file -Destination $backup }
    Stop-M3Applications $env:M3_RUNTIME_ROOT
    Invoke-M1Checked docker @('compose','--env-file',$files[2],'-f','compose.m3.yml','-p','libseat-data-m3','down','--volumes','--timeout','5')
    Invoke-M1Checked docker @('compose','--env-file',$files[0],'-f','compose.m1.yml','-p','libseat-data-m1','--profile','api','down','--volumes','--timeout','5')
    foreach ($file in $files) { Remove-Item -LiteralPath $file }
    ./scripts/m3-demo.ps1 up
} finally { Pop-Location }
