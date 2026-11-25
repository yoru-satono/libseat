# Stable demo names reuse existing stage-named storage; verifier projects keep their own volumes.
function Get-DemoVolumeBindings {
    param([string]$Project,[string]$LegacyProject,[System.Collections.IDictionary]$Volumes)
    $bindings=@()
    foreach ($suffix in $Volumes.Keys) {
        $prefix=$Volumes[$suffix]
        $configured=[Environment]::GetEnvironmentVariable($prefix+'_VOLUME_NAME','Process')
        $normal=$Project+'_'+$suffix; $legacy=$LegacyProject+'_'+$suffix
        if ($configured -and $configured -notin @($normal,$legacy)) { throw 'Unexpected demo volume name; no resources changed' }
        $existing=@()
        foreach ($candidate in @($normal,$legacy)) {
            $found=@(& docker volume ls -q --filter "name=^${candidate}$")
            if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect demo storage' }
            if ($found.Count) {
                if ($found.Count -ne 1 -or $found[0] -ne $candidate) { throw 'Ambiguous demo storage' }
                $labels=& docker volume inspect --format '{{json .Labels}}' $candidate
                if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect demo volume ownership' }
                $labels=$labels | ConvertFrom-Json
                $owner=if ($candidate -eq $normal) { $Project } else { $LegacyProject }
                if ($labels.'com.docker.compose.project' -ne $owner -or $labels.'com.docker.compose.volume' -ne $suffix) { throw 'Demo volume ownership mismatch; no resources changed' }
                $existing+=$candidate
            }
        }
        if ($existing.Count -gt 1) { throw 'Both old and new demo storage exist; refusing to choose a database' }
        if ($configured -and ($existing.Count -ne 1 -or $existing[0] -ne $configured)) { throw 'Configured demo storage is missing; refusing to initialize an empty database' }
        $name=if ($existing.Count) { $existing[0] } else { $normal }
        $bindings+=@{Name=$name;Prefix=$prefix;External=($name -eq $legacy)}
    }
    $legacyCount=@($bindings | Where-Object External).Count
    if ($legacyCount -gt 0 -and $legacyCount -ne $bindings.Count) { throw 'Incomplete legacy demo storage; no resources changed' }
    return $bindings
}

function Initialize-DemoProjectNames {
    param([string]$File,[string]$Project,[string]$LegacyProject,[System.Collections.IDictionary]$Volumes)
    $bindings=@(Get-DemoVolumeBindings $Project $LegacyProject $Volumes)
    $oldContainers=@(& docker ps -aq --filter "label=com.docker.compose.project=$LegacyProject")
    if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect old demo containers' }
    foreach ($id in $oldContainers) {
        $running=& docker inspect --format '{{.State.Running}}' $id
        if ($LASTEXITCODE -ne 0 -or $running -ne 'false') { throw 'Stop the old demo containers before migrating display names' }
    }
    if ($oldContainers.Count -and @($bindings | Where-Object External).Count -ne $bindings.Count) { throw 'Old demo containers exist without their expected storage; no resources changed' }
    $additions=@()
    foreach ($binding in $bindings) {
        $key=$binding.Prefix+'_VOLUME_NAME'; $externalKey=$binding.Prefix+'_VOLUME_EXTERNAL'
        $external=$binding.External.ToString().ToLowerInvariant()
        if ($binding.External -and -not [Environment]::GetEnvironmentVariable($key,'Process')) {
            $additions+=@(($key+'='+$binding.Name),($externalKey+'='+$external))
        }
        [Environment]::SetEnvironmentVariable($key,$binding.Name,'Process')
        [Environment]::SetEnvironmentVariable($externalKey,$external,'Process')
    }
    if ($additions.Count) {
        $backup=Join-Path $M1Root ('.artifacts/demo-names/'+[Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory -Path $backup -Force | Out-Null
        Copy-Item -LiteralPath $File -Destination $backup
        (@(Get-Content -LiteralPath $File)+$additions) | Set-Content -LiteralPath $File -Encoding utf8
    }
    # Removing stopped containers/networks does not remove or rename any data volume.
    foreach ($id in $oldContainers) { Invoke-M1Checked docker @('rm',$id) }
    $networks=@(& docker network ls -q --filter "label=com.docker.compose.project=$LegacyProject")
    if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect old demo networks' }
    foreach ($id in $networks) {
        $attached=& docker network inspect --format '{{len .Containers}}' $id
        if ($LASTEXITCODE -ne 0 -or $attached -ne '0') { throw 'Old demo network is still in use; refusing removal' }
        Invoke-M1Checked docker @('network','rm',$id)
    }
}
