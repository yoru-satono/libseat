[CmdletBinding()]
param([string]$Date,[string]$From,[string]$To,[switch]$All,[switch]$Wait)
$ErrorActionPreference='Stop'
. "$PSScriptRoot/m3-common.ps1"
Import-M1Environment (Join-Path $M1Root '.env.m1.local')
Import-M2Environment (Join-Path $M1Root '.env.m2.local')
Import-M3Environment (Join-Path $M1Root '.env.m3.local')
$arguments=@('run','--frozen','python','-m','orchestration.client','trigger')
if ($Date) { $arguments+=@('--date',$Date) }
if ($From) { $arguments+=@('--from',$From) }
if ($To) { $arguments+=@('--to',$To) }
if ($All) { $arguments+='--all' }
if ($Wait) { $arguments+='--wait' }
Push-Location $M1Root
try { Invoke-M1Checked uv $arguments } finally { Pop-Location }
