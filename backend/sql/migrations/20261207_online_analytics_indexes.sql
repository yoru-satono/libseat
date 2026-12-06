-- Run as owner during an appropriate maintenance window on an existing business DB.
-- Does not change rows or grant access. Standard index creation may wait for writers.
CREATE INDEX IF NOT EXISTS idx_res_date_seat ON reservations(date,seat_id);
CREATE INDEX IF NOT EXISTS idx_res_parent ON reservations(parent_id) WHERE parent_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_wl_date_seat ON waitlists(date,seat_id);
