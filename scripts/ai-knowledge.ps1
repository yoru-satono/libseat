param([ValidateSet('up','sync','rebuild','status','stop')][string]$Action = 'status')
$ErrorActionPreference = 'Stop'
$RepoRoot = Split-Path $PSScriptRoot -Parent
$ComposeFile = Join-Path $RepoRoot 'docker-compose.ai.yml'
if ($Action -eq 'stop') {
    & docker compose -f $ComposeFile --profile ollama stop
    if ($LASTEXITCODE -ne 0) { throw 'Could not stop knowledge services' }
    exit
}
$EmbeddingProvider = if (-not [string]::IsNullOrWhiteSpace($env:AI_EMBEDDING_PROVIDER)) { $env:AI_EMBEDDING_PROVIDER.Trim().ToLowerInvariant() } else { 'ollama' }
if ($EmbeddingProvider -notin @('ollama','gemini')) { throw 'AI_EMBEDDING_PROVIDER must be ollama or gemini' }
if ($EmbeddingProvider -eq 'gemini' -and [string]::IsNullOrWhiteSpace($env:GEMINI_API_KEY)) {
    throw 'Gemini embeddings require GEMINI_API_KEY'
}
if ($Action -eq 'up') {
    if ($EmbeddingProvider -eq 'ollama') {
        & docker compose -f $ComposeFile --profile ollama up -d --wait vectors ollama
        if ($LASTEXITCODE -ne 0) { throw 'Could not start knowledge services' }
        $EmbeddingModel = if (-not [string]::IsNullOrWhiteSpace($env:AI_EMBEDDING_MODEL)) { $env:AI_EMBEDDING_MODEL.Trim() } else { 'bge-m3:567m' }
        & docker compose -f $ComposeFile exec -T ollama ollama pull $EmbeddingModel
        if ($LASTEXITCODE -ne 0) { throw 'Could not prepare embedding model' }
    } else {
        & docker compose -f $ComposeFile up -d --wait vectors
        if ($LASTEXITCODE -ne 0) { throw 'Could not start knowledge database' }
    }
    $Action = 'sync'
}
Push-Location (Join-Path $RepoRoot 'backend')
try {
    & mvn -q '-DskipTests' compile dependency:build-classpath '-Dmdep.outputFile=target/knowledge-classpath.txt'
    if ($LASTEXITCODE -ne 0) { throw 'Could not compile knowledge indexer' }
    $Dependencies = (Get-Content target/knowledge-classpath.txt -Raw).Trim()
    $ClassPath = (Join-Path (Get-Location) 'target/classes') + [IO.Path]::PathSeparator + $Dependencies
    & java -cp $ClassPath com.libseat.ai.knowledge.KnowledgeCli $Action
    if ($LASTEXITCODE -ne 0) { throw 'Knowledge command failed; active index was not replaced' }
} finally { Pop-Location }
