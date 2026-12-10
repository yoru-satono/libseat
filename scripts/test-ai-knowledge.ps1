# Command-level regression; no Docker operations, Maven builds, models or API calls.
$ErrorActionPreference = 'Stop'
$SourceScript = Join-Path $PSScriptRoot 'ai-knowledge.ps1'
$FixtureRoot = Join-Path ([IO.Path]::GetTempPath()) ('libseat-knowledge-script-' + [guid]::NewGuid())
$SavedEnvironment = @{}
foreach ($Name in @('AI_EMBEDDING_PROVIDER','AI_EMBEDDING_MODEL','GEMINI_API_KEY')) {
    $SavedEnvironment[$Name] = [Environment]::GetEnvironmentVariable($Name)
}
function Assert-True($Condition, $Message) { if (-not $Condition) { throw $Message } }
function docker { $global:LibseatKnowledgeTestCalls.Add('docker ' + ($args -join ' ')); $global:LASTEXITCODE = 0 }
function mvn { $global:LibseatKnowledgeTestCalls.Add('mvn'); $global:LASTEXITCODE = 0 }
function java { $global:LibseatKnowledgeTestCalls.Add('java ' + ($args -join ' ')); $global:LASTEXITCODE = 0 }
try {
    New-Item -ItemType Directory -Path (Join-Path $FixtureRoot 'scripts'), (Join-Path $FixtureRoot 'backend/target') | Out-Null
    Copy-Item $SourceScript (Join-Path $FixtureRoot 'scripts/ai-knowledge.ps1')
    Set-Content (Join-Path $FixtureRoot 'backend/target/knowledge-classpath.txt') 'fixture-classpath'
    $Script = Join-Path $FixtureRoot 'scripts/ai-knowledge.ps1'
    foreach ($Provider in @('gemini','ollama','')) {
        $env:AI_EMBEDDING_PROVIDER = $Provider
        $env:AI_EMBEDDING_MODEL = ''
        $env:GEMINI_API_KEY = 'fixture-key'
        $global:LibseatKnowledgeTestCalls = [Collections.Generic.List[string]]::new()
        & $Script up
        $DockerCalls = @($global:LibseatKnowledgeTestCalls | Where-Object { $_.StartsWith('docker ') })
        if ($Provider -eq 'gemini') {
            Assert-True ($DockerCalls.Count -eq 1) 'Gemini must run only one Docker command'
            Assert-True ($DockerCalls[0].EndsWith('up -d --wait vectors')) 'Gemini must start only vectors'
            Assert-True (-not ($DockerCalls -match '\bollama\b|\bpull\b')) 'Gemini must never start/pull Ollama'
        } else {
            Assert-True ($DockerCalls.Count -eq 2) 'Ollama must start services and pull its model'
            Assert-True ($DockerCalls[0].EndsWith('--profile ollama up -d --wait vectors ollama')) 'Ollama profile missing'
            Assert-True ($DockerCalls[1].EndsWith('exec -T ollama ollama pull bge-m3:567m')) 'Local model preparation missing'
        }
        Assert-True ($global:LibseatKnowledgeTestCalls[-1].EndsWith('KnowledgeCli sync')) 'up must index after service preparation'
    }
    foreach ($Provider in @('invalid','gemini')) {
        $env:AI_EMBEDDING_PROVIDER = $Provider; $env:GEMINI_API_KEY = ''
        $global:LibseatKnowledgeTestCalls = [Collections.Generic.List[string]]::new()
        $Rejected = $false
        try { & $Script up } catch { $Rejected = $true }
        Assert-True $Rejected 'Invalid configuration must fail'
        Assert-True ($global:LibseatKnowledgeTestCalls.Count -eq 0) 'Invalid configuration must fail before any external command'
    }
    Write-Output 'Knowledge startup command checks passed (5 scenarios).'
} finally {
    foreach ($Name in $SavedEnvironment.Keys) { [Environment]::SetEnvironmentVariable($Name, $SavedEnvironment[$Name]) }
    Remove-Variable LibseatKnowledgeTestCalls -Scope Global -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $FixtureRoot -Recurse -Force
}
