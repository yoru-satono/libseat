BEGIN;
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS template_id VARCHAR(80);
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS template_args JSONB;
ALTER TABLE reservations ADD COLUMN IF NOT EXISTS cancel_reason_type VARCHAR(32)
    CHECK (cancel_reason_type IN ('USER', 'ADMIN', 'CHECKOUT_UNUSED_RENEWAL'));
COMMIT;
