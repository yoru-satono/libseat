"""Restricted to the fixed, disposable M0 database; never accepts a source DSN."""

import hashlib
import json
import os

from .fixtures import ROOT
from .validate import validate_document


def document():
    return json.loads((ROOT / "fixtures/cases.json").read_text(encoding="utf-8"))


def connect():
    import psycopg
    return psycopg.connect(host="127.0.0.1", port=15432, dbname="libseat_m0",
                           user="libseat_m0", password=os.environ["M0_DB_PASSWORD"],
                           connect_timeout=5, options="-c timezone=Asia/Shanghai",
                           application_name="libseat_m0_probe")


def load():
    data = document()
    validate_document(data)
    with connect() as conn:
        with conn.cursor() as cur:
            # Refuse another database, even if something unexpectedly serves this port.
            cur.execute("select current_database(), current_user")
            if cur.fetchone() != ("libseat_m0", "libseat_m0"):
                raise RuntimeError("Unexpected database identity")
            cur.execute("create schema if not exists m0")
            cur.execute("""create table if not exists m0.fixture_cases (
                case_id text primary key, scenario_group integer not null,
                business_date date not null, as_of timestamptz not null)""")
            cur.execute("""create table if not exists m0.fixture_reservations (
                case_id text not null references m0.fixture_cases,
                reservation_id uuid primary key, parent_id uuid,
                library_id uuid not null, seat_id uuid not null, user_id uuid not null,
                date date not null, start_time time not null, end_time time not null,
                status text not null, checkin_at timestamptz, completed_at timestamptz,
                check (start_time < end_time))""")
            cur.execute("""create table if not exists m0.fixture_waitlists (
                case_id text not null references m0.fixture_cases,
                waitlist_id uuid primary key, library_id uuid not null,
                seat_id uuid not null, user_id uuid not null, date date not null,
                start_time time not null, end_time time not null, status text not null,
                expires_at timestamptz not null, check (start_time < end_time))""")
            cur.execute("truncate m0.fixture_reservations, m0.fixture_waitlists, m0.fixture_cases")
            for case in data["cases"]:
                cur.execute("insert into m0.fixture_cases values (%s,%s,%s,%s)",
                            (case["case_id"], case["scenario_group"], case["business_date"], case["as_of"]))
                for row in case["reservations"]:
                    cur.execute("""insert into m0.fixture_reservations values (
                        %s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
                        (case["case_id"], *(row[f] for f in ("reservation_id", "parent_id", "library_id", "seat_id", "user_id", "date", "start_time", "end_time", "status", "checkin_at", "completed_at"))))
                for row in case["waitlists"]:
                    cur.execute("insert into m0.fixture_waitlists values (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                        (case["case_id"], *(row[f] for f in ("waitlist_id", "library_id", "seat_id", "user_id", "date", "start_time", "end_time", "status", "expires_at"))))
    print(f"Loaded {len(data['cases'])} cases into isolated m0 schema")


def verify():
    from psycopg.rows import dict_row
    data = document()
    with connect() as conn, conn.cursor(row_factory=dict_row) as cur:
        cur.execute("select * from m0.case_summary order by case_id")
        actual = cur.fetchall()
        expected = sorted((dict(case_id=c["case_id"], **c["expected_probe"]) for c in data["cases"]), key=lambda r: r["case_id"])
        if actual != expected:
            raise ValueError(f"dbt count mismatch: expected {expected!r}, actual {actual!r}")
        cur.execute("select current_database() as database, current_setting('server_version') as postgres_version, current_setting('TimeZone') as timezone")
        environment = cur.fetchone()
        if not environment["postgres_version"].startswith("17.12") or environment["timezone"] != "Asia/Shanghai":
            raise ValueError(f"Unexpected runtime: {environment}")
        # Confirm PostgreSQL preserves a fractional-minute action and timezone.
        cur.execute("""select extract(second from checkin_at)::int as second,
            checkin_at::text as at from m0.fixture_reservations where case_id='second_precision'""")
        precision = cur.fetchone()
        if precision["second"] != 30 or not precision["at"].endswith("+08"):
            raise ValueError("Timestamp precision/timezone round trip failed")
    print(json.dumps({"verified_cases": len(actual), "environment": environment,
                      "fixture_sha256": hashlib.sha256((ROOT / "fixtures/cases.json").read_bytes()).hexdigest(),
                      "probe_rows": actual}, ensure_ascii=False))
