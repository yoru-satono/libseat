BEGIN;
ALTER TABLE email_tokens ADD COLUMN IF NOT EXISTS target_email VARCHAR(100);
ALTER TABLE waitlists ADD COLUMN IF NOT EXISTS offered_start_time TIME;
ALTER TABLE waitlists ADD COLUMN IF NOT EXISTS offered_end_time TIME;
UPDATE email_tokens SET used_at = CURRENT_TIMESTAMP WHERE type = 'EMAIL_CHANGE' AND target_email IS NULL AND used_at IS NULL;
UPDATE seats SET qr_token = replace(gen_random_uuid()::text || gen_random_uuid()::text, '-', '') WHERE qr_token IS NULL;
UPDATE reservations SET completed_at = (date + end_time) AT TIME ZONE 'Asia/Shanghai' WHERE status = 'COMPLETED' AND completed_at IS NULL;
UPDATE waitlists SET offered_start_time=start_time, offered_end_time=end_time,
    expires_at=LEAST(expires_at, COALESCE(notified_at, CURRENT_TIMESTAMP) + INTERVAL '5 minutes')
    WHERE status='NOTIFIED' AND offered_start_time IS NULL;
UPDATE waitlists w SET expires_at=((w.date+w.end_time) AT TIME ZONE 'Asia/Shanghai') - make_interval(mins => COALESCE(
    (SELECT r.single_min_minutes FROM system_rules r JOIN seats s ON s.library_id=r.library_id WHERE s.seat_id=w.seat_id),
    (SELECT r.single_min_minutes FROM system_rules r WHERE r.library_id IS NULL LIMIT 1), 30))
    WHERE status='WAITING';
COMMIT;
