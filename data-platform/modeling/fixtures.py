"""Test-only ODS adapter. No business metric calculations."""
from datetime import date, datetime, time, timezone
from uuid import UUID, uuid4

from psycopg.types.json import Jsonb

from ingestion.config import connect
from ingestion.contract import TABLES, canonical, digest


def load_case(config, case):
    if not config.source_id.startswith("libseat-verify-"):
        raise ValueError("Fixture loading requires an isolated verifier warehouse")
    inputs = {t.name: [] for t in TABLES}
    records = case["reservations"]+case["waitlists"]
    library = records[0]["library_id"] if records else "00000000-0000-0000-0000-000000000001"
    stamp = datetime(2026, 11, 18, tzinfo=timezone.utc)
    inputs["libraries"] = [dict(library_id=library, name="M2 synthetic", created_at=stamp)]
    users = {r["user_id"] for r in records}
    seats = {r["seat_id"] for r in records}
    inputs["users"] = [dict(user_id=u, department="M2", role="STUDENT", status="ACTIVE", created_at=stamp, updated_at=stamp) for u in users]
    inputs["seats"] = [dict(seat_id=s, library_id=library, seat_no=str(i), floor=1, area="QUIET", status="AVAILABLE", has_computer=False, has_power=True, has_window=False, created_at=stamp, updated_at=stamp) for i,s in enumerate(sorted(seats))]
    rules = dict(rule_id=1, library_id=None, open_time_start="07:00", open_time_end="22:00", advance_days_max=7,
                 single_min_minutes=30, single_max_hours=4, daily_max_hours=8, checkin_early_minutes=10,
                 checkin_late_minutes=15, no_show_threshold=3, suspend_days=7, updated_at=stamp)
    inputs["system_rules"] = [rules]
    for name in ("reservations", "waitlists"):
        for r in case[name]:
            inputs[name].append({**r, "created_at": stamp, "updated_at": stamp})
    batch = uuid4()
    with connect(config.target, admin=True) as conn, conn.transaction():
        now = conn.execute("select clock_timestamp()").fetchone()[0]
        conn.execute("insert into meta.pipeline_runs(run_id,source_id,command,mode,status,source_time,finished_at) values(%s,%s,'fixture','full','SUCCEEDED',%s,%s)", (batch, config.source_id, now, now))
        conn.execute("truncate "+",".join("ods."+t.name for t in TABLES))
        for t in TABLES:
            with conn.cursor().copy(f"copy ods.{t.name} ({','.join(t.columns)},_source_id,_row_hash,_last_changed_run_id) from stdin") as copy:
                for record in inputs[t.name]:
                    row = {}
                    for name, kind in t.fields:
                        value = record.get(name)
                        if isinstance(value, str):
                            if kind == "uuid": value = UUID(value)
                            elif kind == "date": value = date.fromisoformat(value)
                            elif kind == "time": value = time.fromisoformat(value)
                            elif kind == "timestamptz": value = datetime.fromisoformat(value)
                        row[name] = value
                    copy.write_row((*row.values(), config.source_id, digest(canonical(row)), batch))
            conn.execute("insert into meta.extract_watermarks values(%s,%s,%s) on conflict(table_name) do update set source_time=excluded.source_time,run_id=excluded.run_id", (t.name, now, batch))
        conn.execute("delete from meta.dirty_dates")
        conn.execute("insert into meta.dirty_dates(business_date,run_id) values(%s,%s)", (case["business_date"], batch))
    return library
