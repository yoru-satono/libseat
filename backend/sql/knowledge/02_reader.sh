#!/bin/sh
set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
    --set=reader_password="$AI_KNOWLEDGE_READER_PASSWORD" <<'SQL'
CREATE ROLE knowledge_reader LOGIN PASSWORD :'reader_password';
GRANT CONNECT ON DATABASE libseat_knowledge TO knowledge_reader;
GRANT USAGE ON SCHEMA public TO knowledge_reader;
GRANT SELECT ON kb_generations,kb_state,kb_sections,kb_vectors TO knowledge_reader;
ALTER ROLE knowledge_reader SET default_transaction_read_only = on;
SQL
