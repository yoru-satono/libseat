[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
. "$PSScriptRoot/m1-common.ps1"
$runId=[DateTimeOffset]::Now.ToString('yyyyMMdd-HHmmss-fff')
$runRoot=Join-Path $M1Root ".artifacts/m1/verify/$runId"
$project="libseat-m1-verify-$runId"
$envFile=Join-Path $runRoot '.env.verify.local'
$started=$false
$backend=$null
$success=$false
$failure=$null
$saved=@{}
Get-ChildItem Env:M1_* | ForEach-Object { $saved[$_.Name]=$_.Value }
New-Item -ItemType Directory -Path $runRoot -Force | Out-Null
$transcriptStarted=$false
try {
    Start-Transcript -Path (Join-Path $runRoot 'commands.log') | Out-Null
    $transcriptStarted=$true
    Assert-M1Ports @(15433,15434,18081,11025,18025)
    New-M1Environment $envFile "libseat-verify-$runId" (Join-Path $runRoot 'raw')
    Import-M1Environment $envFile
    $env:M1_TEST_ENABLE='1'
    $composeArgs=@('compose','--env-file',$envFile,'-f',(Join-Path $M1Root 'compose.m1.yml'),'-p',$project,'--profile','api')
    $existing=& docker ps -aq --filter "label=com.docker.compose.project=$project"
    if ($LASTEXITCODE -ne 0 -or $existing) { throw 'Docker unavailable or verifier resources already exist' }
    Push-Location $M1Root
    try {
        Invoke-M1Checked uv @('sync','--frozen')
        $started=$true
        Invoke-M1Checked docker ($composeArgs+@('up','-d','--wait','--wait-timeout','90'))
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.demo','setup')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion','init')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.demo','seed','--count','2001')
        Invoke-M1Checked uv @('run','--frozen','pytest','-q','-s')

        Push-Location (Join-Path $M1Root '../backend')
        try { Invoke-M1Checked mvn @('-o','-q','-DskipTests','package') } finally { Pop-Location }
        $jwtBytes=[byte[]]::new(48)
        [Security.Cryptography.RandomNumberGenerator]::Fill($jwtBytes)
        $appEnvironment=@{
            SPRING_PROFILES_ACTIVE='prod'; SPRING_DOCKER_COMPOSE_ENABLED='false'; APP_SCHEDULING_ENABLED='false'; SERVER_PORT='18081'
            DB_HOST='127.0.0.1'; DB_PORT='15433'; DB_NAME='libseat_demo'; DB_USER=$env:M1_SOURCE_ADMIN_USER; DB_PASSWORD=$env:M1_SOURCE_ADMIN_PASSWORD
            JWT_SECRET=[Convert]::ToBase64String($jwtBytes); MAIL_HOST='127.0.0.1'; MAIL_PORT='11025'
            SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH='false'; SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE='false'
            FRONTEND_BASE_URL='http://localhost:5173'; APP_BASE_URL='http://localhost:18081'
        }
        $jar=(Resolve-Path (Join-Path $M1Root '../backend/target/backend-0.0.1-SNAPSHOT.jar')).Path
        $backend=Start-Process -FilePath java -ArgumentList @('-Xmx512m','-jar',"`"$jar`"") -Environment $appEnvironment -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runRoot 'backend.log') -RedirectStandardError (Join-Path $runRoot 'backend-error.log')
        $deadline=[DateTimeOffset]::Now.AddSeconds(90)
        $ready=$false
        while ([DateTimeOffset]::Now -lt $deadline) {
            if ($backend.HasExited) { throw 'Dedicated backend exited before becoming ready; inspect ignored backend log' }
            try {
                $response=Invoke-RestMethod 'http://127.0.0.1:18081/api/v1/seats?pageSize=1' -TimeoutSec 2
                if ($response.code -eq '00000') { $ready=$true; break }
            } catch { Start-Sleep -Milliseconds 500 }
        }
        if (-not $ready) { throw 'Dedicated backend did not become ready' }
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.api_probe')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion','status')
        $ids=& docker @composeArgs ps -q
        foreach ($id in $ids) { Invoke-M1Checked docker @('stats','--no-stream','--format','{{.Name}} | {{.MemUsage}} | {{.CPUPerc}}',$id) }
        $success=$true
    } finally { Pop-Location }
} catch {
    $failure=$_.Exception.Message
    Write-Host "M1 verification failed: $failure"
} finally {
    if ($backend -and -not $backend.HasExited) { Stop-Process -Id $backend.Id; $backend.WaitForExit() }
    if ($started) {
        try {
            # The exact project was absent before this invocation; only remove its labelled resources.
            Invoke-M1Checked docker ($composeArgs+@('down','--volumes','--timeout','5'))
            foreach ($kind in @('container','network','volume')) {
                $listArgs=@($kind,'ls','-q','--filter',"label=com.docker.compose.project=$project")
                if ($kind -eq 'container') { $listArgs+= '-a' }
                $left=& docker @listArgs
                if ($LASTEXITCODE -ne 0 -or $left) { throw "Verifier $kind resources remain" }
            }
        } catch { $success=$false; $failure="Cleanup failed: $($_.Exception.Message); original: $failure" }
    }
    @{run_id=$runId;project=$project;success=$success;error=$failure;finished_at=[DateTimeOffset]::Now.ToString('o')} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $runRoot 'result.json') -Encoding utf8
    Get-ChildItem Env:M1_* | ForEach-Object { [Environment]::SetEnvironmentVariable($_.Name,$null,'Process') }
    foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key,$saved[$key],'Process') }
    if ($transcriptStarted) { Stop-Transcript | Out-Null }
}
if (-not $success) { exit 1 }
Write-Host "M1 verification passed; artifacts: $runRoot"
