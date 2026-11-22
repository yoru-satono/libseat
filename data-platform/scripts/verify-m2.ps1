[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
. "$PSScriptRoot/m2-common.ps1"
$runId=[DateTimeOffset]::Now.ToString('yyyyMMdd-HHmmss-fff')
$runRoot=Join-Path $M1Root ".artifacts/m2/verify/$runId"
$project="libseat-m2-verify-$runId"
$started=$false; $success=$false; $failure=$null; $transcript=$false
$saved=@{}
Get-ChildItem Env: | Where-Object Name -Match '^M[12]_' | ForEach-Object { $saved[$_.Name]=$_.Value }
New-Item -ItemType Directory -Path $runRoot -Force | Out-Null
try {
    Start-Transcript -Path (Join-Path $runRoot 'commands.log') | Out-Null
    $transcript=$true
    Assert-M1Ports @(15433,15434)
    $m1File=Join-Path $runRoot '.env.m1.local'; $m2File=Join-Path $runRoot '.env.m2.local'
    New-M1Environment $m1File "libseat-verify-m2-$runId" (Join-Path $runRoot 'raw')
    New-M2Environment $m2File (Join-Path $runRoot 'models')
    Import-M1Environment $m1File; Import-M2Environment $m2File
    $env:M1_TEST_ENABLE=$null; $env:M2_TEST_ENABLE='1'
    $compose=@('compose','--env-file',$m1File,'-f',(Join-Path $M1Root 'compose.m1.yml'),'-p',$project)
    $existing=& docker ps -aq --filter "label=com.docker.compose.project=$project"
    if ($LASTEXITCODE -ne 0 -or $existing) { throw 'Docker unavailable or existing verifier resources' }
    Push-Location $M1Root
    try {
        Invoke-M1Checked uv @('sync','--frozen')
        $started=$true
        Invoke-M1Checked docker ($compose+@('up','-d','--wait','--wait-timeout','90'))
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.demo','setup')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion','init')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.demo','seed','--count','2001')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion','run','--mode','full')
        Invoke-M1Checked uv @('run','--frozen','python','-m','modeling','init')
        Invoke-M1Checked uv @('run','--frozen','pytest','-q','-s','-x')
        $ids=& docker @compose ps -q
        foreach ($id in $ids) { Invoke-M1Checked docker @('stats','--no-stream','--format','{{.Name}} | {{.MemUsage}} | {{.CPUPerc}}',$id) }
        $success=$true
    } finally { Pop-Location }
} catch { $failure=$_.Exception.Message; Write-Host "M2 verification failed: $failure" }
finally {
    if ($started) {
        try {
            Invoke-M1Checked docker ($compose+@('down','--volumes','--timeout','5'))
            foreach ($kind in @('container','network','volume')) {
                $argsList=@($kind,'ls','-q','--filter',"label=com.docker.compose.project=$project")
                if ($kind -eq 'container') { $argsList+='-a' }
                $left=& docker @argsList
                if ($LASTEXITCODE -ne 0 -or $left) { throw 'Verifier resources remain' }
            }
        } catch { $success=$false; $failure="Cleanup failed: $($_.Exception.Message); original: $failure" }
    }
    @{run_id=$runId;success=$success;error=$failure;finished_at=[DateTimeOffset]::Now.ToString('o')} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $runRoot 'result.json') -Encoding utf8
    Get-ChildItem Env: | Where-Object Name -Match '^M[12]_' | ForEach-Object { [Environment]::SetEnvironmentVariable($_.Name,$null,'Process') }
    foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key,$saved[$key],'Process') }
    if ($transcript) { Stop-Transcript | Out-Null }
}
if (-not $success) { exit 1 }
Write-Host "M2 verification passed; artifacts: $runRoot"
