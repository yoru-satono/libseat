[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
. "$PSScriptRoot/m3-common.ps1"
$runId=[DateTimeOffset]::Now.ToString('yyyyMMdd-HHmmss-fff')
$runRoot=Join-Path $M1Root ".artifacts/m3/verify/$runId"
$sourceProject="libseat-m3-source-$runId"; $airflowProject="libseat-m3-verify-$runId"
$sourceStarted=$false; $airflowStarted=$false; $backend=$null; $frontend=$null
$success=$false; $failure=$null; $transcript=$false; $saved=@{}
Get-ChildItem Env: | Where-Object Name -Match '^(M[123]_|ANALYTICS_|PLAYWRIGHT_|VITE_)' | ForEach-Object { $saved[$_.Name]=$_.Value }
Get-ChildItem Env: | Where-Object Name -Match '^(M[123]_|ANALYTICS_|PLAYWRIGHT_|VITE_)' | ForEach-Object { [Environment]::SetEnvironmentVariable($_.Name,$null,'Process') }
New-Item -ItemType Directory -Force -Path $runRoot | Out-Null
try {
    Start-Transcript -Path (Join-Path $runRoot 'commands.log') | Out-Null; $transcript=$true
    Assert-M1Ports @(15433,15434,18080,18081,15173,11025,18025)
    foreach ($project in @($sourceProject,$airflowProject)) {
        $existing=& docker ps -aq --filter "label=com.docker.compose.project=$project"
        if ($LASTEXITCODE -ne 0 -or $existing) { throw 'Existing verifier resources or Docker unavailable' }
    }
    $m1File=Join-Path $runRoot '.env.m1.local'; $m2File=Join-Path $runRoot '.env.m2.local'; $m3File=Join-Path $runRoot '.env.m3.local'
    New-M1Environment $m1File "libseat-verify-m3-$runId" (Join-Path $runRoot 'raw')
    New-M2Environment $m2File (Join-Path $runRoot 'models')
    Import-M1Environment $m1File; Import-M2Environment $m2File
    $env:M3_TEST_ENABLE='1'; $env:M1_TEST_ENABLE=$null; $env:M2_TEST_ENABLE=$null
    # The once-only scheduler probe is a few minutes in the future; no real 03:30 wait.
    $env:M3_TEST_SCHEDULE_AT=[DateTimeOffset]::UtcNow.AddMinutes(3).ToString('o')
    Initialize-M3Files $m3File (Join-Path $runRoot 'runtime')
    $env:M3_VERIFY_ROOT=$runRoot
    $source=@('compose','--env-file',$m1File,'-f',(Join-Path $M1Root 'compose.m1.yml'),'-p',$sourceProject,'--profile','api')
    $airflow=@('compose','--env-file',$m3File,'-f',(Join-Path $M1Root 'compose.m3.yml'),'-p',$airflowProject)
    Push-Location $M1Root
    try {
        Invoke-M1Checked uv @('sync','--frozen')
        $sourceStarted=$true
        Invoke-M1Checked docker ($source+@('up','-d','--wait','--wait-timeout','90'))
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.demo','setup')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion','init')
        Invoke-M1Checked uv @('run','--frozen','python','-m','ingestion.demo','seed','--count','100000')
        Invoke-M1Checked uv @('run','--frozen','python','-m','modeling','init')
        Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration','init')
        $airflowStarted=$true
        Start-M3Airflow $m3File -Project $airflowProject -Build
        Invoke-M1Checked docker ($airflow+@('exec','-T','airflow-api','python','/opt/airflow/check_schedule.py'))
        Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration.demo','app-role')
        Push-Location (Join-Path $M1Root '../backend')
        try { Invoke-M1Checked mvn @('-o','-q','-DskipTests','package') } finally { Pop-Location }
        $appEnvironment=@{
            SPRING_PROFILES_ACTIVE='prod'; SPRING_DOCKER_COMPOSE_ENABLED='false'; APP_SCHEDULING_ENABLED='false'; SERVER_PORT='18081'
            DB_HOST='127.0.0.1'; DB_PORT='15433'; DB_NAME='libseat_demo'; DB_USER=$env:M3_APP_USER; DB_PASSWORD=$env:M3_APP_PASSWORD
            JWT_SECRET=(New-M3Secret).Replace('-','+').Replace('_','/'); MAIL_HOST='127.0.0.1'; MAIL_PORT='11025'
            SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH='false'; SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE='false'
            FRONTEND_BASE_URL='http://localhost:15173'; APP_BASE_URL='http://localhost:18081'
            ANALYTICS_ENABLED='true'; ANALYTICS_URL='jdbc:postgresql://127.0.0.1:15434/libseat_warehouse'; ANALYTICS_USER=$env:ANALYTICS_USER; ANALYTICS_PASSWORD=$env:ANALYTICS_PASSWORD
        }
        $jar=(Resolve-Path (Join-Path $M1Root '../backend/target/backend-0.0.1-SNAPSHOT.jar')).Path
        $backend=Start-Process java -ArgumentList @('-Xmx512m','-jar',"`"$jar`"") -Environment (Get-M3ApplicationEnvironment $appEnvironment) -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runRoot 'backend.log') -RedirectStandardError (Join-Path $runRoot 'backend-error.log')
        $deadline=[DateTimeOffset]::Now.AddSeconds(90); $ready=$false
        while ([DateTimeOffset]::Now -lt $deadline) {
            if ($backend.HasExited) { throw 'Dedicated backend exited; inspect its ignored log' }
            try { if ((Invoke-RestMethod 'http://127.0.0.1:18081/api/v1/seats?pageSize=1' -TimeoutSec 2).code -eq '00000') { $ready=$true; break } } catch { Start-Sleep -Milliseconds 500 }
        }
        if (-not $ready) { throw 'Backend did not become ready' }
        Invoke-M1Checked uv @('run','--frozen','pytest','-q','-s','-x','tests/test_m3_integration.py')
        # Preview compiled assets through the existing Vite server/proxy with an explicit test target.
        $env:VITE_API_PROXY_TARGET='http://localhost:18081'
        $frontendRoot=(Resolve-Path (Join-Path $M1Root '../frontend')).Path
        $node=(Get-Command node).Source
        $vite=Join-Path $frontendRoot 'node_modules/vite/bin/vite.js'
        $frontend=Start-Process $node -ArgumentList @("`"$vite`"",'--host','localhost','--port','15173','--strictPort') -WorkingDirectory $frontendRoot -Environment (Get-M3ApplicationEnvironment @{VITE_API_PROXY_TARGET='http://localhost:18081';VITE_DISABLE_DEVTOOLS='true'}) -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runRoot 'frontend.log') -RedirectStandardError (Join-Path $runRoot 'frontend-error.log')
        Wait-M3Frontend $frontend
        $env:PLAYWRIGHT_BASE_URL='http://localhost:15173'; $env:PLAYWRIGHT_M3='1'
        $env:PLAYWRIGHT_M3_AUTH_FILE=Join-Path $runRoot 'browser-auth.json'; $env:PLAYWRIGHT_M3_ARTIFACT_ROOT=$runRoot
        Push-Location $frontendRoot
        try { Invoke-M1Checked pnpm @('exec','playwright','test','e2e/analytics-m3.spec.ts','--workers=1','--retries=0') } finally { Pop-Location }
        Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration.client','trigger','--date','2026-11-21','--wait')
        Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration.evidence')
        Invoke-M1Checked docker ($airflow+@('exec','-T','airflow-api','python','--version'))
        Invoke-M1Checked docker ($airflow+@('exec','-T','airflow-api','/opt/libseat-runtime/venv/bin/python','--version'))
        foreach ($argsList in @($source,$airflow)) {
            $ids=& docker @argsList ps -aq
            foreach ($id in $ids) {
                $state=& docker inspect --format '{{.State.Status}} {{.State.OOMKilled}}' $id
                if ($LASTEXITCODE -ne 0 -or $state -ne 'running false') { throw 'Verifier component exited or was OOM-killed' }
                Invoke-M1Checked docker @('stats','--no-stream','--format','{{.Name}} | {{.MemUsage}} | {{.CPUPerc}}',$id)
            }
        }
        $success=$true
    } finally { Pop-Location }
} catch { $failure=$_.Exception.Message; Write-Host "M3 verification failed: $failure" }
finally {
    foreach ($process in @($frontend,$backend)) {
        if ($process -and -not $process.HasExited) { Stop-Process -Id $process.Id; $process.WaitForExit() }
    }
    foreach ($entry in @(@{Started=$airflowStarted;Args=$airflow;Project=$airflowProject},@{Started=$sourceStarted;Args=$source;Project=$sourceProject})) {
        if ($entry.Started) {
            try {
                & docker @($entry.Args+@('logs','--no-color')) *> (Join-Path $runRoot ($entry.Project+'-containers.log'))
                Invoke-M1Checked docker ($entry.Args+@('down','--volumes','--timeout','5'))
                foreach ($kind in @('container','network','volume')) {
                    $cleanupArgs=@($kind,'ls','-q','--filter',"label=com.docker.compose.project=$($entry.Project)")
                    if ($kind -eq 'container') { $cleanupArgs+='-a' }
                    $left=& docker @cleanupArgs
                    if ($LASTEXITCODE -ne 0 -or $left) { throw 'Verification resources remain' }
                }
            } catch { $success=$false; $failure="Cleanup failed: $($_.Exception.Message); original: $failure" }
        }
    }
    @{run_id=$runId;success=$success;error=$failure;finished_at=[DateTimeOffset]::Now.ToString('o')} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $runRoot 'result.json') -Encoding utf8
    Get-ChildItem Env: | Where-Object Name -Match '^(M[123]_|ANALYTICS_|PLAYWRIGHT_|VITE_)' | ForEach-Object { [Environment]::SetEnvironmentVariable($_.Name,$null,'Process') }
    foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key,$saved[$key],'Process') }
    if ($transcript) { Stop-Transcript | Out-Null }
}
if (-not $success) { exit 1 }
Write-Host "M3 verification passed; artifacts: $runRoot"
