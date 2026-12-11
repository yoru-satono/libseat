-- Apply to an existing business database; never to the knowledge or analytics database.
BEGIN;
CREATE TABLE IF NOT EXISTS ai_actions (
    action_id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES users(user_id),
    conversation_id UUID NOT NULL,
    source_request_id UUID NOT NULL,
    source_result_id UUID NOT NULL,
    action_type VARCHAR(16) NOT NULL CHECK (action_type IN ('CREATE','CANCEL')),
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING','SUCCEEDED','FAILED','EXPIRED','CANCELLED')),
    administrator BOOLEAN NOT NULL,
    target JSONB NOT NULL,
    target_hash CHAR(64) NOT NULL,
    result JSONB,
    error JSONB,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    CHECK (expires_at > created_at),
    CHECK ((status='SUCCEEDED') = (result IS NOT NULL))
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_ai_actions_pending ON ai_actions(owner_id,conversation_id) WHERE status='PENDING';
CREATE INDEX IF NOT EXISTS idx_ai_actions_conversation ON ai_actions(owner_id,conversation_id,created_at DESC);
COMMIT;
