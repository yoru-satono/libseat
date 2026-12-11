#!/bin/sh
set -eu
case "${1:-}" in
    java) backend=java; default_http=18381; default_mail=18425 ;;
    dotnet) backend=dotnet; default_http=18382; default_mail=18426 ;;
    *) printf 'Usage: %s java|dotnet\n' "$0" >&2; exit 2 ;;
esac
cd "$(dirname "$0")/.."
umask 077
state=$(mktemp)
export LIBSEAT_INSTALL_SLOT="smoke-$(openssl rand -hex 4)"
export LIBSEAT_HTTP_PORT=${LIBSEAT_SMOKE_HTTP_PORT:-$default_http}
export LIBSEAT_MAILPIT_HTTP_PORT=${LIBSEAT_SMOKE_MAIL_PORT:-$default_mail}
export LIBSEAT_FRONTEND_URL="http://localhost:$LIBSEAT_HTTP_PORT"
export LIBSEAT_DB_PASSWORD="$(openssl rand -hex 24)"
export LIBSEAT_JWT_SECRET="$(openssl rand -base64 32)"
export LIBSEAT_SMTP_HOST=mailpit LIBSEAT_SMTP_PORT=1025 LIBSEAT_SMTP_AUTH=false LIBSEAT_SMTP_STARTTLS=false
export LIBSEAT_ANALYTICS_USER=libseat_reader LIBSEAT_ANALYTICS_PASSWORD="$(openssl rand -hex 24)"
export AI_ENABLED=false AI_KNOWLEDGE_ENABLED=false LIBSEAT_ANALYTICS_ENABLED=false
export AI_PROVIDER=deepseek DEEPSEEK_API_KEY=local-fixture DEEPSEEK_BASE_URL=http://model-fixture:18090
install() { scripts/install.sh "$backend" --profile smoke "$@"; }
cleanup() {
    code=$?
    if [ "$code" -ne 0 ]; then install logs --no-color --tail 100 >&2 || true; fi
    install down --volumes >/dev/null 2>&1 || true
    unlink "$state"
    exit "$code"
}
trap cleanup EXIT
trap 'exit 130' INT TERM
install up --build --wait --wait-timeout 120
uv run --locked --project test python test/install_smoke.py bootstrap "$backend" "$state"
install exec -T db psql -U libseat -d libseat -Xq -v ON_ERROR_STOP=1 < backend/sql/analytics/01_reader.sql
install exec -T db psql -U libseat -d libseat -Xq -v ON_ERROR_STOP=1 -v reader_password="$LIBSEAT_ANALYTICS_PASSWORD" <<'SQL'
CREATE ROLE libseat_reader LOGIN PASSWORD :'reader_password';
GRANT libseat_analytics_reader TO libseat_reader;
SQL
export AI_ENABLED=true LIBSEAT_ANALYTICS_ENABLED=true
install up --no-build --wait --wait-timeout 120
uv run --locked --project test python test/install_smoke.py features "$backend" "$state"
install restart backend
install up --no-build --wait --wait-timeout 120
uv run --locked --project test python test/install_smoke.py restart "$backend" "$state"
node test/browser/install-smoke.mjs "$state"
