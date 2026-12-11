#!/usr/bin/env bash
set -euo pipefail
case "${1:-}" in
    java|dotnet) side=$1 ;;
    *) printf 'Usage: %s java|dotnet\n' "$0" >&2; exit 2 ;;
esac
cd "$(dirname "$0")/.."
container="libseat-contract-$side-db"
[[ "$(docker inspect --format '{{ index .Config.Labels "com.docker.compose.project" }}' "$container")" == libseat-contract ]]
docker exec "$container" createdb -U libseat libseat_upgrade
sql() { docker exec -i "$container" psql -U libseat -d libseat_upgrade -XqAt -v ON_ERROR_STOP=1 "$@"; }

# Use the pre-AI business structure and insert legacy rows before running the upgrades.
awk '/-- AI3 durable confirmation operations/{exit} !/^[[:space:]]*preferred_locale[[:space:]]+VARCHAR/' backend/sql/init/01_schema.sql | sql
sql < backend/sql/init/02_seed.sql
sql < backend/sql/migrations/20261127_ai_reports.sql
sql <<'SQL'
INSERT INTO ai_reports(report_id,owner_id,request_id,query,filter_hash,status,provider,model,prompt_version,template_version,
                       failure_code,failure_message,completed_at)
SELECT 'd1230000-0000-0000-0000-000000000001',user_id,'d1230000-0000-0000-0000-000000000002',
       '{"requestId":"d1230000-0000-0000-0000-000000000002","weekStart":"2026-02-02"}',
       'legacy-fixture','FAILED','deepseek','baseline','weekly-select-v1','weekly-online-v1','INTERRUPTED','Legacy report',now()
FROM users WHERE user_no='A000001';
SQL
snapshot() {
    sql -c 'SELECT
     (SELECT count(*) FROM users),
     (SELECT count(*) FROM libraries),
     (SELECT count(*) FROM reservations),
     (SELECT count(*) FROM waitlists),
     (SELECT count(*) FROM ai_reports);'
}
before=$(snapshot)
migrations=(
    20261126_ai_actions.sql 20261127_ai_reports.sql 20261201_i18n.sql
    20261207_waitlist_process.sql 20261207_online_analytics_indexes.sql
)
for pass in 1 2; do
    for migration in "${migrations[@]}"; do sql < "backend/sql/migrations/$migration"; done
    if [[ "$pass" == 1 ]]; then
        collection=$(sql -c 'SELECT started_at FROM waitlist_collection_config')
    fi
done
[[ "$before" == "$(snapshot)" ]]
[[ "$collection" == "$(sql -c 'SELECT started_at FROM waitlist_collection_config')" ]]
[[ "$(sql -c "SELECT locale FROM ai_reports WHERE template_version='weekly-online-v1'")" == zh-CN ]]
[[ "$(sql -c 'SELECT count(*) FROM waitlist_events')" == 0 ]]
[[ "$(sql -c "SELECT count(*) FROM pg_indexes WHERE indexname IN ('uq_ai_actions_pending','idx_ai_actions_conversation','uq_ai_reports_generating','idx_res_date_seat','idx_res_parent','idx_wl_date_seat','idx_wle_wait_time')")" == 7 ]]
sql < backend/sql/analytics/01_reader.sql
printf '%s schema upgrades preserve existing rows and can be re-applied\n' "$side"
