$M1Root = Split-Path -Parent $PSScriptRoot
. "$PSScriptRoot/demo-storage.ps1"

function Invoke-M1Checked {
    param([string]$Executable, [string[]]$Arguments)
    Write-Host ('> ' + $Executable + ' ' + ($Arguments -join ' '))
    # Flush native output through the host so Start-Transcript records evidence.
    & $Executable @Arguments 2>&1 | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { throw "$Executable failed with exit code $LASTEXITCODE" }
}

function Import-M1Environment {
    param([string]$File)
    foreach ($line in Get-Content -LiteralPath $File) {
        if ($line -and -not $line.StartsWith('#')) {
            $pair = $line -split '=',2
            if ($pair.Count -ne 2 -or $pair[0] -notmatch '^M1_[A-Z_]+$') { throw 'Invalid M1 environment file' }
            [Environment]::SetEnvironmentVariable($pair[0], $pair[1], 'Process')
        }
    }
}

function New-M1Environment {
    param([string]$File, [string]$SourceId, [string]$RawRoot)
    if (Test-Path -LiteralPath $File) { throw 'Refusing to overwrite an existing M1 environment file' }
    $values = [ordered]@{
        M1_SOURCE_ID=$SourceId; M1_SOURCE_HOST='127.0.0.1'; M1_SOURCE_PORT='15433'; M1_SOURCE_DB='libseat_demo'; M1_SOURCE_USER='libseat_extract'
        M1_SOURCE_ADMIN_USER='libseat_source_owner'; M1_TARGET_HOST='127.0.0.1'; M1_TARGET_PORT='15434'; M1_TARGET_DB='libseat_warehouse'
        M1_TARGET_USER='libseat_loader'; M1_TARGET_ADMIN_USER='libseat_target_owner'; M1_ARCHIVE_ROOT=$RawRoot
    }
    foreach ($name in @('M1_SOURCE_PASSWORD','M1_SOURCE_ADMIN_PASSWORD','M1_TARGET_PASSWORD','M1_TARGET_ADMIN_PASSWORD')) {
        $bytes = [byte[]]::new(32)
        [Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
        $values[$name]=[Convert]::ToBase64String($bytes)
    }
    $values.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" } | Set-Content -LiteralPath $File -Encoding utf8
}

function Assert-M1Ports {
    param([int[]]$Ports)
    foreach ($port in $Ports) {
        $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,$port)
        try { $listener.Start() } finally { $listener.Stop() }
    }
}
