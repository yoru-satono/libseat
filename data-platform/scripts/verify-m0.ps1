[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$platformRoot = Split-Path -Parent $PSScriptRoot
$artifacts = Join-Path $platformRoot '.artifacts'
$runId = [DateTimeOffset]::Now.ToString('yyyyMMdd-HHmmss-fff')
$runDirectory = Join-Path $artifacts $runId
$composeArguments = @('compose', '--project-directory', $platformRoot, '-f', (Join-Path $platformRoot 'compose.m0.yml'), '-p', 'libseat-data-m0')
$started = $false
$success = $false
$failure = $null
$lockStream = $null
$previousPassword = [Environment]::GetEnvironmentVariable('M0_DB_PASSWORD', 'Process')
$previousTelemetry = [Environment]::GetEnvironmentVariable('DBT_SEND_ANONYMOUS_USAGE_STATS', 'Process')

function Invoke-Checked {
    param([string]$Executable, [string[]]$Arguments)
    $line = '> ' + $Executable + ' ' + ($Arguments -join ' ')
    Write-Host $line
    Add-Content -LiteralPath (Join-Path $runDirectory 'commands.log') -Value $line
    & $Executable @Arguments 2>&1 | Tee-Object -FilePath (Join-Path $runDirectory 'commands.log') -Append | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { throw "$Executable failed with exit code $LASTEXITCODE" }
}

try {
    foreach ($toolName in @('uv', 'docker')) {
        if (-not (Get-Command $toolName -ErrorAction SilentlyContinue)) { throw "Missing tool: $toolName" }
    }
    New-Item -ItemType Directory -Path $artifacts -Force | Out-Null
    $lockStream = [IO.File]::Open((Join-Path $artifacts 'verify.lock'), [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
    New-Item -ItemType Directory -Path $runDirectory | Out-Null
    $existing = & docker ps -aq --filter 'label=com.docker.compose.project=libseat-data-m0'
    if ($LASTEXITCODE -ne 0) { throw 'Docker is not available.' }
    if ($existing) { throw 'M0 project containers already exist; refusing to reuse or remove them.' }
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 15432)
    try { $listener.Start() } finally { $listener.Stop() }

    $passwordBytes = [byte[]]::new(32)
    [Security.Cryptography.RandomNumberGenerator]::Fill($passwordBytes)
    $env:M0_DB_PASSWORD = [Convert]::ToBase64String($passwordBytes)
    $env:DBT_SEND_ANONYMOUS_USAGE_STATS = 'false'

    Push-Location $platformRoot
    try {
        Invoke-Checked 'uv' @('--version')
        Invoke-Checked 'docker' @('version', '--format', '{{.Client.Version}} / {{.Server.Version}}')
        Invoke-Checked 'uv' @('sync', '--frozen')
        Invoke-Checked 'uv' @('run', '--frozen', 'python', '--version')
        Invoke-Checked 'uv' @('run', '--frozen', 'dbt', '--version')
        Invoke-Checked 'uv' @('run', '--frozen', 'python', '-m', 'm0', 'generate', '--check')
        Invoke-Checked 'uv' @('run', '--frozen', 'python', '-m', 'm0', 'validate')
        Invoke-Checked 'uv' @('run', '--frozen', 'pytest', '-q')
        # From here on, cleanup only concerns this invocation's previously absent project.
        $started = $true
        Invoke-Checked 'docker' ($composeArguments + @('up', '-d', '--wait', '--wait-timeout', '90'))
        Invoke-Checked 'docker' ($composeArguments + @('ps'))
        Invoke-Checked 'docker' @('image', 'inspect', 'postgres:17-alpine@sha256:526f86d93c6ea08fd3f1fe5605650cacc781b2c6013169a0ad8f42c7d3d84f32', '--format', '{{json .RepoDigests}}')
        Invoke-Checked 'uv' @('run', '--frozen', 'python', '-m', 'm0', 'load')
        Invoke-Checked 'uv' @('run', '--frozen', 'dbt', 'debug', '--project-dir', 'dbt', '--profiles-dir', 'dbt')
        Invoke-Checked 'uv' @('run', '--frozen', 'dbt', 'build', '--project-dir', 'dbt', '--profiles-dir', 'dbt')
        Invoke-Checked 'uv' @('run', '--frozen', 'python', '-m', 'm0', 'verify')
        $containerId = & docker @composeArguments ps -q postgres
        if ($LASTEXITCODE -ne 0 -or -not $containerId) { throw 'Cannot identify the M0 container.' }
        Invoke-Checked 'docker' @('stats', '--no-stream', '--format', '{{.Name}} | {{.MemUsage}} | {{.CPUPerc}}', $containerId.Trim())
        # Preserve machine-readable dbt evidence for this invocation before another run.
        foreach ($artifactName in @('run_results.json', 'manifest.json')) {
            Copy-Item -LiteralPath (Join-Path $platformRoot "dbt/target/$artifactName") -Destination $runDirectory
        }
        $success = $true
    } finally { Pop-Location }
} catch {
    $failure = $_.Exception.Message
    Write-Host "M0 verification failed: $failure"
} finally {
    if ($started) {
        try {
            Invoke-Checked 'docker' ($composeArguments + @('down', '--timeout', '5'))
            $remaining = & docker ps -aq --filter 'label=com.docker.compose.project=libseat-data-m0'
            if ($LASTEXITCODE -ne 0 -or $remaining) { throw 'M0 containers remain after cleanup.' }
        } catch {
            $success = $false
            $failure = "Cleanup failed: $($_.Exception.Message); original failure: $failure"
            Write-Host $failure
        }
    }
    [Environment]::SetEnvironmentVariable('M0_DB_PASSWORD', $previousPassword, 'Process')
    [Environment]::SetEnvironmentVariable('DBT_SEND_ANONYMOUS_USAGE_STATS', $previousTelemetry, 'Process')
    if (Test-Path -LiteralPath $runDirectory) {
        [ordered]@{ run_id = $runId; finished_at = [DateTimeOffset]::Now.ToString('o'); success = $success; error = $failure; cleanup_attempted = $started } |
            ConvertTo-Json | Set-Content -LiteralPath (Join-Path $runDirectory 'result.json') -Encoding utf8
    }
    if ($lockStream) { $lockStream.Dispose() }
}

if (-not $success) { exit 1 }
Write-Host "M0 verification passed; artifacts: $runDirectory"
