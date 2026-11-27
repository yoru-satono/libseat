-- Business database only. Re-runnable; no warehouse or knowledge write permissions required.
CREATE TABLE IF NOT EXISTS ai_reports (
    report_id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    query JSONB NOT NULL,
    filter_hash VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('GENERATING','READY','FAILED')),
    document JSONB,
    selection JSONB,
    provider VARCHAR(24) NOT NULL,
    model VARCHAR(200) NOT NULL,
    prompt_version VARCHAR(32) NOT NULL,
    template_version VARCHAR(32) NOT NULL,
    input_tokens INTEGER NOT NULL DEFAULT 0,
    output_tokens INTEGER NOT NULL DEFAULT 0,
    usage_known BOOLEAN NOT NULL DEFAULT FALSE,
    duration_ms BIGINT NOT NULL DEFAULT 0,
    failure_code VARCHAR(40),
    failure_message VARCHAR(200),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ,
    UNIQUE(owner_id, request_id),
    CHECK (status <> 'READY' OR (document IS NOT NULL AND selection IS NOT NULL AND completed_at IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS idx_ai_reports_owner_created ON ai_reports(owner_id,created_at DESC,report_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_ai_reports_generating ON ai_reports(owner_id) WHERE status='GENERATING';
