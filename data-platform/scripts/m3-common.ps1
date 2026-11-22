. "$PSScriptRoot/m2-common.ps1"

function New-M3Secret {
    $bytes=[byte[]]::new(32)
    [Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
    return [Convert]::ToBase64String($bytes).Replace('+','-').Replace('/','_')
}

function Get-M3ApplicationEnvironment {
    param([hashtable]$Overrides)
    $isolated=@{}
    # Start-Process otherwise inherits the initializer's owner and pipeline secrets.
    Get-ChildItem Env: | Where-Object Name -Match '^(M[123]_|ANALYTICS_)' | ForEach-Object { $isolated[$_.Name]=$null }
    foreach ($key in $Overrides.Keys) { $isolated[$key]=$Overrides[$key] }
    return $isolated
}

function Import-M3Environment {
    param([string]$File)
    foreach ($line in Get-Content -LiteralPath $File) {
        $parts=$line -split '=',2
        if ($parts.Count -ne 2 -or $parts[0] -notmatch '^(M3_|ANALYTICS_)[A-Z_]+$') { throw 'Invalid M3 environment file' }
        [Environment]::SetEnvironmentVariable($parts[0],$parts[1],'Process')
    }
}

function Initialize-M3Files {
    param([string]$File,[string]$Runtime)
    $Runtime=[IO.Path]::GetFullPath($Runtime)
    $secrets=Join-Path $Runtime 'secrets'
    New-Item -ItemType Directory -Force -Path $Runtime,$secrets | Out-Null
    if (-not (Test-Path -LiteralPath $File)) {
        $metadata=New-M3Secret
        @('M3_TARGET_USER=libseat_pipeline',('M3_TARGET_PASSWORD='+(New-M3Secret)),
          'M3_APP_USER=libseat_demo_app',('M3_APP_PASSWORD='+(New-M3Secret)),
          ('M3_DEMO_ADMIN_USER=M3'+[Guid]::NewGuid().ToString('N').Substring(0,12)),('M3_DEMO_ADMIN_PASSWORD=M3'+(New-M3Secret)+'9'),
          'ANALYTICS_USER=libseat_analytics',('ANALYTICS_PASSWORD='+(New-M3Secret)),
          ('M3_AIRFLOW_PASSWORD='+(New-M3Secret)),('M3_AIRFLOW_DB_PASSWORD='+$metadata),
          ('M3_AIRFLOW_DATABASE_URL=postgresql+psycopg2://airflow:'+([Uri]::EscapeDataString($metadata))+'@airflow-db/airflow'),
          ('M3_FERNET_KEY='+(New-M3Secret)),('M3_JWT_SECRET='+(New-M3Secret)),('M3_API_SECRET='+(New-M3Secret)),('M3_APP_JWT_SECRET='+(New-M3Secret)),
          ('M3_DAG_START_AT='+([DateTimeOffset]::Now.ToOffset([TimeSpan]::FromHours(8)).Date.ToString('yyyy-MM-ddTHH:mm:ss')+'+08:00')),
          ('M3_RUNTIME_ROOT='+$Runtime),('M3_SECRETS_ROOT='+$secrets),('M3_WORKER_ENV='+(Join-Path $Runtime 'worker.env'))
        ) | Set-Content -LiteralPath $File -Encoding utf8
    }
    Import-M3Environment $File
    @{admin=$env:M3_AIRFLOW_PASSWORD} | ConvertTo-Json -Compress | Set-Content -LiteralPath (Join-Path $env:M3_SECRETS_ROOT 'passwords.json') -Encoding utf8NoBOM
    $worker=[Collections.Generic.List[string]]::new()
    Get-ChildItem Env: | Where-Object { $_.Name -match '^M[12]_' -and $_.Name -notmatch 'ADMIN|TEST|ARCHIVE_ROOT|ARTIFACT_ROOT|CONNECT_' } | ForEach-Object { $worker.Add($_.Name+'='+$_.Value) }
    foreach ($key in @('M3_TARGET_USER','M3_TARGET_PASSWORD')) { $worker.Add($key+'='+[Environment]::GetEnvironmentVariable($key,'Process')) }
    foreach ($endpointPrefix in @('SOURCE','TARGET')) {
        $transportHost=[Environment]::GetEnvironmentVariable("M1_${endpointPrefix}_CONNECT_HOST",'Process')
        if (-not $transportHost) {
            $transportHost=[Environment]::GetEnvironmentVariable("M1_${endpointPrefix}_HOST",'Process')
            if ($transportHost -in @('127.0.0.1','localhost')) { $transportHost='host.docker.internal' }
        }
        $transportPort=[Environment]::GetEnvironmentVariable("M1_${endpointPrefix}_CONNECT_PORT",'Process')
        if (-not $transportPort) { $transportPort=[Environment]::GetEnvironmentVariable("M1_${endpointPrefix}_PORT",'Process') }
        $worker.Add("M1_${endpointPrefix}_CONNECT_HOST="+$transportHost)
        $worker.Add("M1_${endpointPrefix}_CONNECT_PORT="+$transportPort)
    }
    $worker.Add('M1_ARCHIVE_ROOT=/opt/airflow/libseat-artifacts/raw'); $worker.Add('M2_ARTIFACT_ROOT=/opt/airflow/libseat-artifacts/models')
    $worker | Set-Content -LiteralPath $env:M3_WORKER_ENV -Encoding utf8NoBOM
}

function Start-M3Applications {
    param([string]$Runtime)
    $records=Join-Path $Runtime 'processes.json'
    if (Test-Path -LiteralPath $records) { Stop-M3Applications $Runtime }
    Assert-M1Ports @(18081,15173)
    Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration.demo','app-role')
    Push-Location (Join-Path $M1Root '../backend')
    try { Invoke-M1Checked mvn @('-o','-q','-DskipTests','package') } finally { Pop-Location }
    $front=(Resolve-Path (Join-Path $M1Root '../frontend')).Path
    Push-Location $front
    try { Invoke-M1Checked pnpm @('build') } finally { Pop-Location }
    $appEnvironment=@{
        SPRING_PROFILES_ACTIVE='prod'; SPRING_DOCKER_COMPOSE_ENABLED='false'; APP_SCHEDULING_ENABLED='false'; SERVER_PORT='18081'
        DB_HOST=$env:M1_SOURCE_HOST; DB_PORT=$env:M1_SOURCE_PORT; DB_NAME=$env:M1_SOURCE_DB; DB_USER=$env:M3_APP_USER; DB_PASSWORD=$env:M3_APP_PASSWORD
        JWT_SECRET=$env:M3_APP_JWT_SECRET.Replace('-','+').Replace('_','/'); MAIL_HOST='127.0.0.1'; MAIL_PORT='11025'
        SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH='false'; SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE='false'
        FRONTEND_BASE_URL='http://localhost:15173'; APP_BASE_URL='http://localhost:18081'
        ANALYTICS_ENABLED='true'; ANALYTICS_URL=('jdbc:postgresql://'+$env:M1_TARGET_HOST+':'+$env:M1_TARGET_PORT+'/'+$env:M1_TARGET_DB)
        ANALYTICS_USER=$env:ANALYTICS_USER; ANALYTICS_PASSWORD=$env:ANALYTICS_PASSWORD
    }
    $jar=(Resolve-Path (Join-Path $M1Root '../backend/target/backend-0.0.1-SNAPSHOT.jar')).Path
    $backend=Start-Process java -ArgumentList @('-Xmx512m','-jar',"`"$jar`"") -Environment (Get-M3ApplicationEnvironment $appEnvironment) -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $Runtime 'backend.log') -RedirectStandardError (Join-Path $Runtime 'backend-error.log')
    @(@{id=$backend.Id;started=$backend.StartTime.ToUniversalTime().Ticks;name=$backend.ProcessName}) | ConvertTo-Json -AsArray | Set-Content -LiteralPath $records -Encoding utf8
    $deadline=[DateTimeOffset]::Now.AddSeconds(90); $ready=$false
    while ([DateTimeOffset]::Now -lt $deadline) {
        if ($backend.HasExited) { throw 'Demo backend exited; inspect ignored logs' }
        try { if ((Invoke-RestMethod 'http://127.0.0.1:18081/api/v1/seats?pageSize=1' -TimeoutSec 2).code -eq '00000') { $ready=$true; break } } catch { Start-Sleep -Milliseconds 500 }
    }
    if (-not $ready) { throw 'Demo backend did not become ready' }
    Invoke-M1Checked uv @('run','--frozen','python','-m','orchestration.demo','admin-account')
    $vite=Join-Path $front 'node_modules/vite/bin/vite.js'
    $frontend=Start-Process (Get-Command node).Source -ArgumentList @("`"$vite`"",'--host','localhost','--port','15173','--strictPort') -WorkingDirectory $front -Environment (Get-M3ApplicationEnvironment @{VITE_API_PROXY_TARGET='http://localhost:18081';VITE_DISABLE_DEVTOOLS='true'}) -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $Runtime 'frontend.log') -RedirectStandardError (Join-Path $Runtime 'frontend-error.log')
    @($backend,$frontend) | ForEach-Object { @{id=$_.Id;started=$_.StartTime.ToUniversalTime().Ticks;name=$_.ProcessName} } | ConvertTo-Json -AsArray | Set-Content -LiteralPath $records -Encoding utf8
    Wait-M3Frontend $frontend
}

function Wait-M3Frontend {
    param($Frontend)
    $deadline=[DateTimeOffset]::Now.AddSeconds(30)
    while ([DateTimeOffset]::Now -lt $deadline) {
        if ($Frontend.HasExited) { throw 'Dedicated frontend exited; inspect ignored logs' }
        try { if ((Invoke-WebRequest 'http://localhost:15173' -TimeoutSec 2).StatusCode -eq 200) { return } } catch { Start-Sleep -Milliseconds 500 }
    }
    throw 'Dedicated frontend did not become ready'
}

function Stop-M3Applications {
    param([string]$Runtime)
    $records=Join-Path $Runtime 'processes.json'
    if (-not (Test-Path -LiteralPath $records)) { return }
    foreach ($record in @(Get-Content -LiteralPath $records -Raw | ConvertFrom-Json)) {
        $owned=Get-Process -Id $record.id -ErrorAction SilentlyContinue
        if ($owned) {
            if ($owned.ProcessName -ne $record.name -or $owned.StartTime.ToUniversalTime().Ticks -ne $record.started) { throw 'Refusing to stop a reused process ID' }
            Stop-Process -Id $owned.Id
            $owned.WaitForExit()
        }
    }
    Remove-Item -LiteralPath $records
}

function Start-M3Airflow {
    param([string]$File,[string]$Project='libseat-data-m3',[switch]$Build)
    $compose=@('compose','--env-file',$File,'-f',(Join-Path $M1Root 'compose.m3.yml'),'-p',$Project)
    if ($Build) { Invoke-M1Checked docker ($compose+@('build','airflow-api')) }
    Invoke-M1Checked docker ($compose+@('up','-d','--wait','--wait-timeout','90','airflow-db'))
    Invoke-M1Checked docker ($compose+@('run','--rm','--no-deps','airflow-api','db','migrate'))
    Invoke-M1Checked docker ($compose+@('run','--rm','--no-deps','airflow-api','pools','set','libseat_serial','1','Serialized LibSeat data tasks'))
    Invoke-M1Checked docker ($compose+@('up','-d','--wait','--wait-timeout','180'))
    $deadline=[DateTimeOffset]::Now.AddSeconds(120)
    $ready=$false
    while ([DateTimeOffset]::Now -lt $deadline) {
        try {
            & uv run --frozen python -c "from orchestration.client import Client; c=Client(); c.call('/api/v2/dags/libseat_offline_daily','PATCH',{'is_paused':False})" 2>$null
            if ($LASTEXITCODE -eq 0) { $ready=$true; break }
        } catch {}
        Start-Sleep -Seconds 2
    }
    if (-not $ready) { throw 'Airflow DAG did not become ready; inspect ignored logs' }
}
