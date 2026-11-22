"""Explicit source projections and warehouse types (M0 contract v1.0)."""
from dataclasses import dataclass
from datetime import date, datetime, time, timezone
import hashlib
import json
from uuid import UUID

VERSION = "1.0"
BATCH_SIZE = 1000
LOCK_KEY = (1095516755, 1295070001)


@dataclass(frozen=True)
class Table:
    name: str
    fields: tuple[tuple[str, str], ...]

    @property
    def pk(self):
        return self.fields[0][0]

    @property
    def columns(self):
        return tuple(n for n, _ in self.fields)


def table(name, definition):
    return Table(name, tuple(tuple(item.split(":")) for item in definition.split()))


TABLES = (
    table("libraries", "library_id:uuid name:text created_at:timestamptz"),
    table("seats", "seat_id:uuid library_id:uuid seat_no:text floor:smallint area:text has_computer:boolean has_power:boolean has_window:boolean status:text created_at:timestamptz updated_at:timestamptz"),
    table("users", "user_id:uuid department:text role:text status:text created_at:timestamptz updated_at:timestamptz"),
    table("reservations", "reservation_id:uuid user_id:uuid seat_id:uuid date:date start_time:time end_time:time status:text parent_id:uuid checkin_at:timestamptz cancelled_at:timestamptz completed_at:timestamptz created_at:timestamptz updated_at:timestamptz"),
    table("waitlists", "waitlist_id:uuid user_id:uuid seat_id:uuid date:date start_time:time end_time:time status:text offered_start_time:time offered_end_time:time notified_at:timestamptz expires_at:timestamptz created_at:timestamptz"),
    table("system_rules", "rule_id:bigint library_id:uuid open_time_start:time open_time_end:time advance_days_max:smallint single_min_minutes:smallint single_max_hours:smallint daily_max_hours:smallint checkin_early_minutes:smallint checkin_late_minutes:smallint no_show_threshold:smallint suspend_days:smallint updated_at:timestamptz"),
)


def normalize(value):
    if isinstance(value, datetime):
        if value.utcoffset() is None:
            raise ValueError("Naive timestamp is not allowed")
        return value.astimezone(timezone.utc).isoformat(timespec="microseconds")
    if isinstance(value, time):
        return value.isoformat(timespec="microseconds")
    if isinstance(value, (date, UUID)):
        return str(value)
    return value


def canonical(row):
    return (json.dumps({k: normalize(v) for k, v in row.items()}, sort_keys=True,
                       separators=(",", ":"), ensure_ascii=False, allow_nan=False) + "\n").encode("utf-8")


def digest(data):
    return hashlib.sha256(data).hexdigest()
