param([ValidateSet('up','sync','rebuild','status','stop')][string]$Action = 'status')
$ErrorActionPreference = 'Stop'
$RepoRoot = Split-Path $PSScriptRoot -Parent
$ComposeFile = Join-Path $RepoRoot 'docker-compose.ai.yml'
if ($Action -eq 'stop') {
    & docker compose -f $ComposeFile stop
    if ($LASTEXITCODE -ne 0) { throw 'Could not stop knowledge services' }
    exit
}
if ($Action -eq 'up') {
    & docker compose -f $ComposeFile up -d --wait
    if ($LASTEXITCODE -ne 0) { throw 'Could not start knowledge services' }
    $EmbeddingModel = if ($env:AI_EMBEDDING_MODEL) { $env:AI_EMBEDDING_MODEL } else { 'bge-m3:567m' }
    & docker compose -f $ComposeFile exec -T ollama ollama pull $EmbeddingModel
    if ($LASTEXITCODE -ne 0) { throw 'Could not prepare embedding model' }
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
