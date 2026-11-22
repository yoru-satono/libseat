. "$PSScriptRoot/m1-common.ps1"
function New-M2Environment {
    param([string]$File,[string]$Artifacts)
    if (Test-Path -LiteralPath $File) { throw 'Refusing to replace an M2 environment file' }
    $bytes=[byte[]]::new(32)
    [Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
    @('M2_TARGET_USER=libseat_transform',('M2_TARGET_PASSWORD='+[Convert]::ToBase64String($bytes)),('M2_ARTIFACT_ROOT='+$Artifacts)) | Set-Content -LiteralPath $File -Encoding utf8
}
function Import-M2Environment {
    param([string]$File)
    foreach ($line in Get-Content -LiteralPath $File) {
        $parts=$line -split '=',2
        if ($parts.Count -ne 2 -or $parts[0] -notmatch '^M2_[A-Z_]+$') { throw 'Invalid M2 environment file' }
        [Environment]::SetEnvironmentVariable($parts[0],$parts[1],'Process')
    }
}
