-- Run as the business schema owner. This privilege role has no login or password.
-- Provision the deployment login separately, then GRANT libseat_analytics_reader TO it.
DO $$ BEGIN
 IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='libseat_analytics_reader') THEN
  CREATE ROLE libseat_analytics_reader NOLOGIN;
 END IF;
END $$;
GRANT USAGE ON SCHEMA public TO libseat_analytics_reader;
GRANT SELECT (library_id,name) ON libraries TO libseat_analytics_reader;
GRANT SELECT (seat_id,library_id,floor,area) ON seats TO libseat_analytics_reader;
GRANT SELECT (user_id) ON users TO libseat_analytics_reader;
GRANT SELECT (reservation_id,parent_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at)
 ON reservations TO libseat_analytics_reader;
GRANT SELECT (waitlist_id,user_id,seat_id,date,start_time,end_time,status)
 ON waitlists TO libseat_analytics_reader;
GRANT SELECT ON waitlist_collection_config TO libseat_analytics_reader;
GRANT SELECT (waitlist_id,occurred_at,event_type,terminal_reason,conversion_source)
 ON waitlist_events TO libseat_analytics_reader;
-- Phase five: business-only drill-down columns; no personal identity grants.
GRANT SELECT (seat_no) ON seats TO libseat_analytics_reader;
GRANT SELECT (notified_at,expires_at,offered_start_time,offered_end_time) ON waitlists TO libseat_analytics_reader;
GRANT SELECT (event_id,from_status,to_status,offered_start_time,offered_end_time,notification_deadline,reservation_id)
 ON waitlist_events TO libseat_analytics_reader;
