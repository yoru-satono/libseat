"""Administrative helpers restricted to the local, disposable/demo source."""
import argparse
from datetime import date, datetime, time, timedelta, timezone
import json
import os
from uuid import uuid5, NAMESPACE_URL

from psycopg import sql

from .config import Config, connect
from .contract import TABLES
from m0.fixtures import build_cases


def uid(label):
    return uuid5(NAMESPACE_URL, "libseat-m1-v1/"+label)


def source_admin(config):
    if (config.source["host"], config.source["port"], config.source["dbname"]) != ("127.0.0.1", 15433, "libseat_demo"):
        raise ValueError("Administrative demo helpers only allow local libseat_demo:15433")
    endpoint = config.source.copy()
    endpoint.update(user=os.environ["M1_SOURCE_ADMIN_USER"], password=os.environ["M1_SOURCE_ADMIN_PASSWORD"])
    return connect(endpoint)


def setup(config):
    with source_admin(config) as conn, conn.transaction():
        conn.execute("create table if not exists public.m1_demo_identity(source_id text primary key)")
        identities = conn.execute("select source_id from public.m1_demo_identity").fetchall()
        if identities and identities != [(config.source_id,)]:
            raise ValueError("Demo source already belongs to another source_id")
        if not identities:
            conn.execute("insert into public.m1_demo_identity values (%s)", (config.source_id,))
        role = config.source["user"]
        if not conn.execute("select 1 from pg_roles where rolname=%s", (role,)).fetchone():
            conn.execute(sql.SQL("create role {} login nosuperuser nocreatedb nocreaterole noreplication password {}").format(sql.Identifier(role), sql.Literal(config.source["password"])))
        conn.execute(sql.SQL("alter role {} set default_transaction_read_only=on").format(sql.Identifier(role)))
        conn.execute("revoke all on database libseat_demo from public")
        conn.execute("revoke all on schema public from public")
        conn.execute(sql.SQL("grant connect on database libseat_demo to {}").format(sql.Identifier(role)))
        conn.execute(sql.SQL("grant usage on schema public to {}").format(sql.Identifier(role)))
        for t in TABLES:
            conn.execute(sql.SQL("grant select ({}) on public.{} to {}").format(sql.SQL(",").join(map(sql.Identifier, t.columns)), sql.Identifier(t.name), sql.Identifier(role)))


def seed(config, count=100000):
    if not 1 <= count <= 1000000:
        raise ValueError("Demo generator supports 1..1000000 rows (default 100000)")
    # One million uses more seats; each seat/date/hour tuple remains unique.
    seat_count = max(200, (count+899)//900)
    fixed = datetime(2026, 11, 20, tzinfo=timezone.utc)
    created = datetime(2026, 8, 1, tzinfo=timezone.utc)
    def user(conn, user_id, label):
        conn.execute("""insert into users(user_id,user_no,real_name,password_hash,email,department,status,created_at,updated_at)
            values (%s,%s,'M1 synthetic','!',%s,'M1-DEMO','ACTIVE',%s,%s) on conflict do nothing""",
                     (user_id, label[:20], label+"@example.invalid", created, fixed))
    def seat(conn, seat_id, library_id, label):
        conn.execute("""insert into seats(seat_id,library_id,seat_no,floor,area,status,created_at,updated_at)
            values (%s,%s,%s,1,'QUIET','AVAILABLE',%s,%s) on conflict do nothing""", (seat_id, library_id, label[:20], created, fixed))
    with source_admin(config) as conn, conn.transaction():
        if conn.execute("select source_id from m1_demo_identity").fetchone() != (config.source_id,):
            raise ValueError("Demo marker mismatch")
        for i in range(2):
            conn.execute("insert into libraries(library_id,name,created_at) values (%s,%s,%s) on conflict do nothing", (uid(f"library/{i}"), f"M1 Library {i}", created))
        for i in range(1000):
            user(conn, uid(f"user/{i}"), f"M1B{i:05}")
        for i in range(seat_count):
            seat(conn, uid(f"seat/{i}"), uid(f"library/{i%2}"), f"M1S{i:05}")
        conn.execute("create temp table demo_reservations (like reservations including defaults) on commit drop")
        names = "reservation_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,cancelled_at,completed_at,created_at,updated_at"
        with conn.cursor().copy(f"copy demo_reservations ({names}) from stdin") as copy:
            for i in range(count):
                day = date(2026, 11, 19)-timedelta(days=i % 90)
                hour = 8 + i // (90 * seat_count)
                begin = datetime.combine(day, time(hour), timezone.utc)-timedelta(hours=8)
                end = begin+timedelta(hours=1)
                status = ("COMPLETED", "CANCELLED", "NO_SHOW", "COMPLETED", "COMPLETED")[i % 5]
                copy.write_row((uid(f"reservation/{i}"), uid(f"user/{i%1000}"), uid(f"seat/{(i//90)%seat_count}"), day,
                                time(hour), time(hour+1), status, begin if status == "COMPLETED" else None,
                                begin-timedelta(hours=1) if status == "CANCELLED" else None,
                                end if status == "COMPLETED" else None, begin-timedelta(days=1), fixed))
        conn.execute(f"insert into reservations ({names}) select {names} from demo_reservations on conflict do nothing")
        # Include all M0 snapshots as independent synthetic seats/users in the source.
        for case in build_cases()["cases"]:
            rows = case["reservations"] + case["waitlists"]
            if not rows:
                continue
            row = rows[0]
            conn.execute("insert into libraries(library_id,name,created_at) values (%s,'M0 synthetic',%s) on conflict do nothing", (row["library_id"], created))
            user(conn, row["user_id"], "M0"+row["user_id"].replace("-", "")[:16])
            seat(conn, row["seat_id"], row["library_id"], "S"+row["seat_id"].replace("-", "")[:16])
            for r in case["reservations"]:
                conn.execute("""insert into reservations(reservation_id,user_id,seat_id,date,start_time,end_time,status,parent_id,checkin_at,completed_at,created_at,updated_at)
                    values (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s) on conflict do nothing""",
                    (*[r[k] for k in ("reservation_id", "user_id", "seat_id", "date", "start_time", "end_time", "status", "parent_id", "checkin_at", "completed_at")], created, fixed))
            for w in case["waitlists"]:
                conn.execute("""insert into waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at,created_at)
                    values (%s,%s,%s,%s,%s,%s,%s,%s,%s) on conflict do nothing""", (*[w[k] for k in ("waitlist_id", "user_id", "seat_id", "date", "start_time", "end_time", "status", "expires_at")], created))
    return {"bulk_reservation_segments": count, "business_dates": 90, "namespace": "libseat-m1-v1", "seed_end_date": "2026-11-19"}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=("setup", "seed"))
    parser.add_argument("--count", type=int, default=100000)
    args = parser.parse_args()
    config = Config.from_env()
    result = setup(config) if args.command == "setup" else seed(config, args.count)
    print(json.dumps(result or {"source_setup": "complete"}))


if __name__ == "__main__":
    main()
