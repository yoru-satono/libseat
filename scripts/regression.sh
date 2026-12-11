#!/usr/bin/env bash
set -euo pipefail
case "${1:-both}" in
    java|dotnet|both) export LIBSEAT_CONTRACT_BACKEND=${1:-both} ;;
    *) printf 'Usage: %s [java|dotnet|both]\n' "$0" >&2; exit 2 ;;
esac
cd "$(dirname "$0")/.."
export LIBSEAT_BASELINE_DIR="$(cd "${LIBSEAT_BASELINE_DIR:-../libseat}" && pwd)"
baseline='86ea67f67c5c9d44f7c400984aa4026e0ef992c4'
if [[ "$(git -C "$LIBSEAT_BASELINE_DIR" rev-parse HEAD)" != "$baseline" ]]; then
    printf 'Expected Java/Vue baseline %s\n' "$baseline" >&2
    exit 2
fi
if [[ -n "$(docker ps -aq --filter label=com.docker.compose.project=libseat-contract)" ]]; then
    printf 'The libseat-contract fixture is already in use. Stop the existing fixture before starting this run.\n' >&2
    exit 2
fi

umask 077
logs=${LIBSEAT_REGRESSION_LOG_DIR:-$(mktemp -d /tmp/libseat-regression.XXXXXX)}
mkdir -p "$logs"
logs=$(cd "$logs" && pwd)
printf 'Regression logs: %s\n' "$logs"
runtime=${LIBSEAT_DOTNET_HOST:-dotnet}
export LIBSEAT_CONTRACT_DB_PASSWORD="$(openssl rand -hex 24)"
export LIBSEAT_CONTRACT_READER_PASSWORD="$(openssl rand -hex 24)"
export LIBSEAT_CONTRACT_KNOWLEDGE_PASSWORD="$(openssl rand -hex 24)"
export LIBSEAT_CONTRACT_INDEX_PASSWORD="$(openssl rand -hex 24)"
export LIBSEAT_JAVA_BASE_URL=http://127.0.0.1:18081/api/v1 LIBSEAT_DOTNET_BASE_URL=http://127.0.0.1:18082/api/v1
export LIBSEAT_JAVA_FRONTEND_URL=http://localhost:15171 LIBSEAT_DOTNET_FRONTEND_URL=http://localhost:15172
export MAILPIT_BASE_URL=http://127.0.0.1:18025
export LIBSEAT_AI_CONTRACT_ENABLED=true LIBSEAT_AI_ACTION_CONTRACT_ENABLED=true LIBSEAT_AI_ANALYTICS_CONTRACT_ENABLED=true
export LIBSEAT_AI_REPORT_CONTRACT_ENABLED=true LIBSEAT_KNOWLEDGE_CONTRACT_ENABLED=true LIBSEAT_ANALYTICS_ENABLED=true

has_java=false
has_dotnet=false
[[ "$LIBSEAT_CONTRACT_BACKEND" == dotnet ]] || has_java=true
[[ "$LIBSEAT_CONTRACT_BACKEND" == java ]] || has_dotnet=true
pids=()
started_fixture=false
compose() { docker compose -f compose.contract.yml --profile fixed-clock --profile knowledge "$@"; }
cleanup() {
    local status=$?
    if [[ ${#pids[@]} -gt 0 ]]; then
        kill "${pids[@]}" 2>/dev/null || true
        wait "${pids[@]}" 2>/dev/null || true
    fi
    if "$started_fixture"; then
        compose logs --no-color > "$logs/containers.log" 2>&1 || true
        compose down >> "$logs/containers.log" 2>&1 || true
    fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

stop_api() {
    local id=$1 candidate
    local remaining=()
    kill "$id"
    wait "$id" || true
    for candidate in "${pids[@]}"; do
        if [[ "$candidate" != "$id" ]]; then remaining+=("$candidate"); fi
    done
    pids=("${remaining[@]}")
}

wait_api() {
    local base=$1
    for attempt in {1..70}; do
        if curl -fsS --max-time 2 "$base/seats?pageSize=1" 2>/dev/null | python3 -c 'import json,sys; sys.exit(json.load(sys.stdin)["code"] != "00000")' 2>/dev/null; then
            return
        fi
        sleep 1
    done
    printf 'API readiness failed for %s. See %s\n' "$base" "$logs" >&2
    return 1
}

prepare_reader() {
    local container=$1 database=$2
    docker exec -i "$container" psql -U libseat -d "$database" -Xq -v ON_ERROR_STOP=1 < backend/sql/analytics/01_reader.sql
    docker exec -i "$container" psql -U libseat -d "$database" -Xq -v ON_ERROR_STOP=1 -v reader_password="$LIBSEAT_CONTRACT_READER_PASSWORD" <<'SQL'
CREATE ROLE libseat_contract_reader LOGIN PASSWORD :'reader_password';
GRANT libseat_analytics_reader TO libseat_contract_reader;
SQL
}

start_java() {
    local enabled=$1 database=${2:-libseat}
    (
        export SPRING_DOCKER_COMPOSE_ENABLED=false APP_SCHEDULING_ENABLED=false
        export ANALYTICS_ENABLED="$enabled" ANALYTICS_URL="jdbc:postgresql://127.0.0.1:15441/$database"
        export ANALYTICS_USER=libseat_contract_reader ANALYTICS_PASSWORD="$LIBSEAT_CONTRACT_READER_PASSWORD"
        export AI_ENABLED="$enabled" AI_PROVIDER=deepseek DEEPSEEK_API_KEY=local-fixture DEEPSEEK_BASE_URL=http://127.0.0.1:18090 AI_TIMEOUT=6s
        export AI_KNOWLEDGE_ENABLED="$enabled" AI_KNOWLEDGE_TIMEOUT=1s AI_KNOWLEDGE_URL=jdbc:postgresql://127.0.0.1:15444/libseat_knowledge
        export AI_KNOWLEDGE_DB_PASSWORD="$LIBSEAT_CONTRACT_KNOWLEDGE_PASSWORD" OLLAMA_BASE_URL=http://127.0.0.1:18090
        export DB_HOST=127.0.0.1 DB_PORT=15441 DB_NAME="$database" DB_USER=libseat DB_PASSWORD="$LIBSEAT_CONTRACT_DB_PASSWORD"
        export JWT_SECRET="$(openssl rand -base64 32)" APP_JWT_ACCESS_TOKEN_EXPIRATION=8 APP_JWT_REFRESH_TOKEN_EXPIRATION=20
        export SPRING_MAIL_HOST=127.0.0.1 SPRING_MAIL_PORT=11025 FRONTEND_BASE_URL="$LIBSEAT_JAVA_FRONTEND_URL"
        export SERVER_PORT=18081 SERVER_ADDRESS=127.0.0.1
        exec java -jar "$LIBSEAT_BASELINE_DIR/backend/target/backend-0.0.1-SNAPSHOT.jar"
    ) > "$logs/java-$enabled-$database.log" 2>&1 &
    java_pid=$!
    pids+=("$java_pid")
    wait_api "$LIBSEAT_JAVA_BASE_URL"
}

start_dotnet() {
    local provider=$1 port=$2 enabled=${3:-true} analytics=${4:-true} knowledge=${5:-true} knowledge_port=${6:-15444} database=${7:-libseat}
    (
        export ConnectionStrings__LibSeat="Host=127.0.0.1;Port=15442;Database=$database;Username=libseat;Password=$LIBSEAT_CONTRACT_DB_PASSWORD"
        export Analytics__Enabled="$analytics"
        export ConnectionStrings__Analytics="Host=127.0.0.1;Port=15442;Database=$database;Username=libseat_contract_reader;Password=$LIBSEAT_CONTRACT_READER_PASSWORD"
        export AI_ENABLED="$enabled" AI_PROVIDER="$provider" DEEPSEEK_API_KEY=local-fixture GEMINI_API_KEY=local-fixture
        export DEEPSEEK_BASE_URL=http://127.0.0.1:18090 GEMINI_BASE_URL=http://127.0.0.1:18090 AI_TIMEOUT=6s
        export AI_KNOWLEDGE_ENABLED="$knowledge" AI_KNOWLEDGE_URL="postgresql://127.0.0.1:$knowledge_port/libseat_knowledge"
        export AI_KNOWLEDGE_READER_PASSWORD="$LIBSEAT_CONTRACT_KNOWLEDGE_PASSWORD" AI_KNOWLEDGE_TIMEOUT=1s OLLAMA_BASE_URL=http://127.0.0.1:18090
        export Jwt__Secret="$(openssl rand -base64 32)" Jwt__AccessTokenExpirationSeconds=8 Jwt__RefreshTokenExpirationSeconds=20
        export Reservations__ExpiryEnabled=false Waitlists__ExpiryEnabled=false Mail__StartTls=false Mail__CleanupEnabled=false
        export Mail__Host=127.0.0.1 Mail__Port=11025 Mail__FrontendBaseUrl="$LIBSEAT_DOTNET_FRONTEND_URL"
        exec "$runtime" backend/bin/Debug/net10.0/LibSeat.Api.dll --urls "http://127.0.0.1:$port"
    ) > "$logs/dotnet-$port-$enabled-$database.log" 2>&1 &
    pids+=("$!")
    if [[ "$port" == 18082 ]]; then dotnet_pid=$!; fi
    wait_api "http://127.0.0.1:$port/api/v1"
}

start_vue() {
    local port=$1 target=$2
    (
        cd "$LIBSEAT_BASELINE_DIR/frontend"
        export VITE_API_PROXY_TARGET="$target"
        exec node node_modules/vite/bin/vite.js --host 127.0.0.1 --port "$port" --strictPort
    ) > "$logs/vite-$port.log" 2>&1 &
    pids+=("$!")
    wait_api "http://127.0.0.1:$port/api/v1"
}

db_services=(mailpit knowledge-db)
if "$has_java"; then db_services+=(java-db); fi
if "$has_dotnet"; then db_services+=(dotnet-db fixed-clock-db); fi
started_fixture=true
compose up -d --wait "${db_services[@]}" > "$logs/startup.log" 2>&1
python3 test/ai/model_stub.py 18090 > "$logs/model-stub.log" 2>&1 &
pids+=("$!")
dotnet build tools/KnowledgeIndex/KnowledgeIndex.csproj
AI_EMBEDDING_PROVIDER=ollama AI_KNOWLEDGE_URL=postgresql://127.0.0.1:15444/libseat_knowledge \
    AI_KNOWLEDGE_DB_PASSWORD="$LIBSEAT_CONTRACT_INDEX_PASSWORD" OLLAMA_BASE_URL=http://127.0.0.1:18090 \
    "$runtime" tools/KnowledgeIndex/bin/Debug/net10.0/KnowledgeIndex.dll sync
if "$has_java"; then
    prepare_reader libseat-contract-java-db libseat
    mvn -B -f "$LIBSEAT_BASELINE_DIR/backend/pom.xml" -DskipTests package > "$logs/maven.log" 2>&1
    start_java true
    start_vue 15171 http://127.0.0.1:18081
fi
if "$has_dotnet"; then
    prepare_reader libseat-contract-dotnet-db libseat
    prepare_reader libseat-contract-fixed-clock-db libseat
    start_dotnet deepseek 18082
    start_dotnet deepseek 18084 true true false
    start_dotnet gemini 18085
    start_dotnet deepseek 18086 true true true 15449
    start_dotnet deepseek 18087 true false
    export LIBSEAT_KNOWLEDGE_DISABLED_BASE_URL=http://127.0.0.1:18084/api/v1
    export LIBSEAT_DOTNET_GEMINI_BASE_URL=http://127.0.0.1:18085/api/v1
    export LIBSEAT_KNOWLEDGE_OFFLINE_BASE_URL=http://127.0.0.1:18086/api/v1
    export LIBSEAT_AI_ANALYTICS_DISABLED_BASE_URL=http://127.0.0.1:18087/api/v1
    start_vue 15172 http://127.0.0.1:18082
fi

uv run --locked --project test pytest -q -rs test/tests | tee "$logs/http.log"
for check in auth booking reservation waitlist-notification account-mail admin-export analytics-exploration ai-chat knowledge ai-actions ai-analytics ai-reports; do
    node "test/browser/$check-smoke.mjs"
done | tee "$logs/browser.log"

if "$has_dotnet"; then
    docker exec libseat-contract-knowledge-db createdb -U knowledge_owner libseat_knowledge_checks
    docker exec -i libseat-contract-knowledge-db psql -U knowledge_owner -d libseat_knowledge_checks -Xq -v ON_ERROR_STOP=1 < backend/sql/knowledge/01_knowledge.sql
    docker exec libseat-contract-knowledge-db psql -U knowledge_owner -d libseat_knowledge_checks -Xq -c 'GRANT SELECT ON ALL TABLES IN SCHEMA public TO knowledge_reader;'
    for check in ReservationChecks AnalyticsChecks AiChecks; do dotnet build "test/$check/$check.csproj"; done
    "$runtime" test/ReservationChecks/bin/Debug/net10.0/ReservationChecks.dll
    "$runtime" test/AnalyticsChecks/bin/Debug/net10.0/AnalyticsChecks.dll
    LIBSEAT_KNOWLEDGE_CHECKS=true AI_KNOWLEDGE_ENABLED=true AI_KNOWLEDGE_URL=postgresql://127.0.0.1:15444/libseat_knowledge_checks \
        AI_KNOWLEDGE_DB_PASSWORD="$LIBSEAT_CONTRACT_INDEX_PASSWORD" AI_KNOWLEDGE_READER_PASSWORD="$LIBSEAT_CONTRACT_KNOWLEDGE_PASSWORD" \
        "$runtime" test/AiChecks/bin/Debug/net10.0/AiChecks.dll
fi

export LIBSEAT_REPORT_RECOVERY_ID="$(python3 -c 'import uuid; print(uuid.uuid4())')"
for side in java dotnet; do
    if [[ "$LIBSEAT_CONTRACT_BACKEND" == both || "$LIBSEAT_CONTRACT_BACKEND" == "$side" ]]; then
        docker exec -i "libseat-contract-$side-db" psql -U libseat -d libseat -Xq -v ON_ERROR_STOP=1 \
            -v report_id="$LIBSEAT_REPORT_RECOVERY_ID" < test/fixtures/reports/interrupted.sql
    fi
done
if "$has_java"; then stop_api "$java_pid"; start_java false; fi
if "$has_dotnet"; then stop_api "$dotnet_pid"; start_dotnet deepseek 18082 false false false; fi
uv run --locked --project test pytest -q -rs test/tests/test_ai_reports_contract.py -k 'startup_recovers or java_snapshots' | tee "$logs/restart.log"

for side in java dotnet; do
    if [[ "$LIBSEAT_CONTRACT_BACKEND" == both || "$LIBSEAT_CONTRACT_BACKEND" == "$side" ]]; then
        scripts/verify-upgrade.sh "$side"
        if [[ "$side" == java ]]; then
            stop_api "$java_pid"
            start_java false libseat_upgrade
            uv run --locked --project test python test/verify_upgrade.py "$LIBSEAT_JAVA_BASE_URL"
        else
            stop_api "$dotnet_pid"
            start_dotnet deepseek 18082 false false false 15444 libseat_upgrade
            uv run --locked --project test python test/verify_upgrade.py "$LIBSEAT_DOTNET_BASE_URL"
        fi
        if [[ ${LIBSEAT_RUN_INSTALL_SMOKE:-true} == true ]]; then scripts/install-smoke.sh "$side"; fi
    fi
done
