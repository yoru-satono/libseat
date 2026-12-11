BEGIN;
-- Append-only process facts; no inference or backfill of legacy waitlists.
CREATE TABLE IF NOT EXISTS waitlist_collection_config (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    started_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
INSERT INTO waitlist_collection_config(singleton) VALUES(true) ON CONFLICT DO NOTHING;

CREATE TABLE IF NOT EXISTS waitlist_events (
    event_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    waitlist_id uuid NOT NULL REFERENCES waitlists(waitlist_id) ON DELETE CASCADE,
    occurred_at timestamptz NOT NULL,
    from_status varchar(20),
    to_status varchar(20) NOT NULL,
    event_type varchar(20) NOT NULL CHECK (event_type IN ('CREATED','NOTIFIED','TERMINATED')),
    terminal_reason varchar(40) CHECK (terminal_reason IN ('CANCELLED','WAIT_EXPIRED','OFFER_EXPIRED','INELIGIBLE','CONVERTED')),
    offered_start_time time,
    offered_end_time time,
    notification_deadline timestamptz,
    reservation_id uuid REFERENCES reservations(reservation_id) ON DELETE SET NULL,
    conversion_source varchar(40) CHECK (conversion_source IN ('WAITLIST_CONFIRM','RESERVATION_MATCH')),
    CHECK ((event_type='TERMINATED') = (terminal_reason IS NOT NULL)),
    CHECK ((terminal_reason IS NOT DISTINCT FROM 'CONVERTED') = (conversion_source IS NOT NULL)),
    CHECK ((event_type='CREATED' AND from_status IS NULL AND to_status='WAITING') OR
           (event_type='NOTIFIED' AND from_status IS NOT NULL AND from_status IN ('WAITING','NOTIFIED') AND to_status='NOTIFIED'
            AND offered_start_time IS NOT NULL AND offered_end_time IS NOT NULL
            AND offered_start_time < offered_end_time AND notification_deadline IS NOT NULL) OR
           (event_type='TERMINATED' AND from_status IS NOT NULL AND from_status IN ('WAITING','NOTIFIED') AND
            ((terminal_reason='CONVERTED' AND to_status='CONVERTED') OR
             (terminal_reason<>'CONVERTED' AND to_status='EXPIRED'))))
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_wle_one_created ON waitlist_events(waitlist_id) WHERE event_type='CREATED';
CREATE UNIQUE INDEX IF NOT EXISTS idx_wle_one_terminal ON waitlist_events(waitlist_id) WHERE event_type='TERMINATED';
CREATE INDEX IF NOT EXISTS idx_wle_wait_time ON waitlist_events(waitlist_id,occurred_at);
COMMIT;
