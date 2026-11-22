from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
import hashlib
import time
from uuid import uuid4

import psycopg
from psycopg.types.json import Jsonb

from .archive import extract_file, rows_from_file, safe_file
from .config import connect
from .contract import TABLES, BATCH_SIZE, LOCK_KEY, VERSION, canonical, digest


class BusyError(RuntimeError):
    pass


def noop(stage, **context):
    pass


class Runner:
    def __init__(self, config, hook=noop):
        self.config = config
        self.hook = hook

    def binding(self, conn):
        value = conn.execute("select source_id,fingerprint from meta.source_binding").fetchone()
        if value != (self.config.source_id, self.config.fingerprint):
            raise ValueError("Source identity does not match warehouse binding")

    @contextmanager
    def locked(self):
        with connect(self.config.target) as conn:
            if not conn.execute("select pg_try_advisory_lock(%s,%s)", LOCK_KEY).fetchone()[0]:
                raise BusyError("Another M1 operation holds the warehouse lock")
            self.binding(conn)
            yield conn
            # Closing the session releases the session-level lock on every path.

    def stage(self, conn, table, info):
        fields = ",".join(f'"{n}" {kind}' for n, kind in table.fields)
        conn.execute(f"create temp table st_{table.name} ({fields}, _row_hash text not null, primary key({table.pk})) on commit drop")
        count = 0
        with conn.cursor().copy(f"copy st_{table.name} from stdin") as copy:
            for row, _ in rows_from_file(self.config, info):
                if set(row) != set(table.columns):
                    raise ValueError("Archive fields differ from whitelist")
                copy.write_row((*[row[n] for n in table.columns], digest(canonical(row))))
                count += 1
        stage_hash = hashlib.sha256()
        with conn.cursor(name=f"verify_{table.name}") as cursor:
            cursor.execute(f"select {','.join(table.columns)} from st_{table.name} order by {table.pk}")
            while rows := cursor.fetchmany(BATCH_SIZE):
                for row in rows:
                    stage_hash.update(canonical(dict(zip(table.columns, row))))
        if count != info["rows"] or stage_hash.hexdigest() != info["content_sha256"]:
            raise ValueError("Typed staging count/content does not match source archive")
        # Rehash actual ODS fields instead of trusting a possibly stale stored hash.
        conn.execute(f"create temp table cur_{table.name} (id {table.fields[0][1]} primary key, actual_hash text, stored_hash text) on commit drop")
        with conn.cursor(name=f"existing_{table.name}") as cursor:
            cursor.execute(f"select {','.join(table.columns)},_row_hash from ods.{table.name} order by {table.pk}")
            while rows := cursor.fetchmany(BATCH_SIZE):
                with conn.cursor().copy(f"copy cur_{table.name} from stdin") as copy:
                    for row in rows:
                        copy.write_row((row[0], digest(canonical(dict(zip(table.columns, row[:-1])))), row[-1]))

    def changes(self, conn, table, incremental):
        date_fields = "o.date as old_date,s.date as new_date" if table.name in {"reservations", "waitlists"} else "null::date as old_date,null::date as new_date"
        restriction = f"and s.{table.pk} is not null" if incremental and table.name == "reservations" else ""
        conn.execute(f"""create temp table ch_{table.name} on commit drop as
            select coalesce(s.{table.pk},c.id) as id,
                case when c.id is null then 'INSERT' when s.{table.pk} is null then 'DELETE' else 'UPDATE' end as action,
                s._row_hash as source_hash,
                case when c.actual_hash=s._row_hash then c.stored_hash else c.actual_hash end as ods_hash,
                {date_fields}
            from st_{table.name} s full join cur_{table.name} c on s.{table.pk}=c.id
            left join ods.{table.name} o on o.{table.pk}=c.id
            where (c.id is null or s.{table.pk} is null or c.actual_hash is distinct from s._row_hash
                or c.stored_hash is distinct from c.actual_hash) {restriction}""")
        counts = dict(conn.execute(f"select action,count(*) from ch_{table.name} group by action").fetchall())
        return {"inserted": counts.get("INSERT", 0), "updated": counts.get("UPDATE", 0), "deleted": counts.get("DELETE", 0)}

    def publish(self, conn, run_id):
        dimensions_changed = any(conn.execute(f"select exists(select 1 from ch_{t.name})").fetchone()[0]
                                 for t in TABLES if t.name not in {"reservations", "waitlists"})
        dirty = "select old_date d from ch_reservations union select new_date from ch_reservations union select old_date from ch_waitlists union select new_date from ch_waitlists"
        if dimensions_changed:
            dirty += " union select date from ods.reservations union select date from ods.waitlists union select date from st_reservations union select date from st_waitlists"
            # Published empty/deleted days also need fresh dimension grouping.
            if conn.execute("select to_regclass('meta.model_partitions')").fetchone()[0] and conn.execute("select has_table_privilege(current_user,'meta.model_partitions','SELECT')").fetchone()[0]:
                dirty += " union select business_date from meta.model_partitions"
        conn.execute(f"""insert into meta.dirty_dates(business_date,run_id)
            select distinct d,%s from ({dirty}) dates where d is not null
            on conflict(business_date) do update set run_id=excluded.run_id,changed_at=clock_timestamp()""", (run_id,))
        for t in TABLES:
            conn.execute(f"delete from ods.{t.name} where {t.pk} in (select id from ch_{t.name} where action='DELETE')")
            columns = ",".join(t.columns)
            assignments = ",".join(f"{n}=excluded.{n}" for n in (*t.columns[1:], "_source_id", "_row_hash", "_last_changed_run_id", "_loaded_at"))
            conn.execute(f"""insert into ods.{t.name} ({columns},_source_id,_row_hash,_last_changed_run_id)
                select {','.join('s.'+n for n in t.columns)},%s,s._row_hash,%s
                from st_{t.name} s join ch_{t.name} c on c.id=s.{t.pk}
                on conflict({t.pk}) do update set {assignments}""", (self.config.source_id, run_id))

    def run(self, command="run", mode="full"):
        run_id, started = uuid4(), time.monotonic()
        manifests, stats = [], {}
        with self.locked() as target:
            target.execute("""update meta.pipeline_runs set status='ABORTED',finished_at=clock_timestamp(),
                error='Previous worker no longer holds the warehouse lock' where status='RUNNING'""")
            watermark = target.execute("select source_time from meta.extract_watermarks where table_name='reservations'").fetchone()
            if mode == "incremental" and not watermark:
                raise ValueError("A successful full baseline is required before incremental ingestion")
            target.execute("insert into meta.pipeline_runs(run_id,source_id,command,mode,status) values (%s,%s,%s,%s,'RUNNING')",
                           (run_id, self.config.source_id, command, mode))
            try:
                with connect(self.config.source) as source, source.transaction():
                    source.execute("set transaction isolation level repeatable read read only")
                    cutoff, snapshot, dbname, user, address, port = source.execute("select transaction_timestamp(),pg_current_snapshot()::text,current_database(),current_user,inet_server_addr()::text,inet_server_port()").fetchone()
                    target_identity = target.execute("select current_database(),inet_server_addr()::text,inet_server_port()").fetchone()
                    if (dbname, address, port) == target_identity:
                        raise ValueError("Source and target point to the same physical database")
                    if (dbname, user) != (self.config.source["dbname"], self.config.source["user"]):
                        raise ValueError("Unexpected source database identity")
                    if mode == "incremental" and cutoff < watermark[0]:
                        raise ValueError("Source clock precedes the committed watermark")
                    self.hook("after_snapshot", source=source, target=target, run_id=run_id, cutoff=cutoff)
                    target.execute("update meta.pipeline_runs set source_time=%s,snapshot=%s where run_id=%s", (cutoff, snapshot, run_id))
                    for t in TABLES:
                        projection = ",".join(f'"{n}"::text' if kind == "text" else f'"{n}"' for n, kind in t.fields)
                        where, params = "", ()
                        lower = None
                        if mode == "incremental" and t.name == "reservations":
                            lower = watermark[0] - timedelta(hours=48)
                            where, params = "where updated_at >= %s and updated_at <= %s", (lower, cutoff)
                        with source.cursor(name=f"extract_{t.name}") as cursor:
                            cursor.execute(f"select {projection} from public.{t.name} {where} order by {t.pk}", params)
                            info = extract_file(self.config, run_id, t, cursor, self.hook)
                        info.update(contract_version=VERSION, lower_bound=lower.isoformat() if lower else None, upper_bound=cutoff.isoformat(), snapshot=snapshot)
                        manifests.append(info)
                    self.hook("after_archive", manifests=manifests)
                with target.transaction():
                    for t, info in zip(TABLES, manifests):
                        self.stage(target, t, info)
                        stats[t.name] = dict(extracted=info["rows"], **self.changes(target, t, mode == "incremental"))
                    self.hook("after_staging", target=target, run_id=run_id)
                    if command == "reconcile":
                        for t in TABLES:
                            target.execute(f"""insert into meta.reconciliation_differences
                                select %s,%s,id::text,case action when 'INSERT' then 'MISSING_IN_ODS' when 'DELETE' then 'ONLY_IN_ODS' else 'FIELD_MISMATCH' end,source_hash,ods_hash from ch_{t.name}""", (run_id, t.name))
                    else:
                        self.hook("before_publish", target=target, run_id=run_id)
                        self.publish(target, run_id)
                        for t in TABLES:
                            target.execute("""insert into meta.extract_watermarks values (%s,%s,%s)
                                on conflict(table_name) do update set source_time=excluded.source_time,run_id=excluded.run_id""", (t.name, cutoff, run_id))
                    for name, s in stats.items():
                        target.execute("insert into meta.table_runs values (%s,%s,%s,%s,%s,%s)", (run_id, name, s["extracted"], s["inserted"], s["updated"], s["deleted"]))
                    target.execute("update meta.pipeline_runs set status='SUCCEEDED',finished_at=clock_timestamp(),manifest=%s where run_id=%s", (Jsonb(manifests), run_id))
                    self.hook("before_commit", target=target, run_id=run_id)
                self.hook("after_commit", target=target, run_id=run_id)
            except Exception as exc:
                # A lost COMMIT acknowledgement is not proof of a rollback.
                with connect(self.config.target) as recovery:
                    status = recovery.execute("select status from meta.pipeline_runs where run_id=%s", (run_id,)).fetchone()
                    if status != ("SUCCEEDED",):
                        recovery.execute("update meta.pipeline_runs set status='FAILED',finished_at=clock_timestamp(),error=%s,manifest=%s where run_id=%s and status='RUNNING'",
                                         (self.config.redact(str(exc))[:1000], Jsonb(manifests), run_id))
                        raise
                # Successful commit confirmed; do not relabel or repeat the batch.
        return {"run_id": str(run_id), "command": command, "mode": mode, "status": "SUCCEEDED",
                "tables": stats, "differences": sum(s[k] for s in stats.values() for k in ("inserted", "updated", "deleted")) if command == "reconcile" else 0,
                "archive_bytes": sum(i["bytes"] for i in manifests), "elapsed_seconds": round(time.monotonic()-started, 3)}

    def status(self):
        with connect(self.config.target) as conn:
            self.binding(conn)
            return {"source_id": self.config.source_id,
                    "watermarks": conn.execute("select table_name,source_time,run_id from meta.extract_watermarks order by table_name").fetchall(),
                    "recent_runs": conn.execute("select run_id,command,mode,status,started_at,finished_at,error from meta.pipeline_runs order by started_at desc limit 20").fetchall(),
                    "dirty_dates": conn.execute("select count(*) from meta.dirty_dates").fetchone()[0]}

    def prune(self):
        removed = 0
        with self.locked() as conn:
            candidates = conn.execute("""select run_id from meta.pipeline_runs where status != 'RUNNING'
                and finished_at < clock_timestamp()-interval '7 days' and archive_purged_at is null""").fetchall()
            for (run_id,) in candidates:
                folder = safe_file(self.config.archive_root, self.config.archive_root / self.config.source_id / str(run_id))
                for t in TABLES:
                    for suffix in (".jsonl.gz", ".jsonl.gz.partial"):
                        path = safe_file(self.config.archive_root, folder / (t.name+suffix))
                        if path.exists():
                            path.unlink()
                            removed += 1
                if folder.exists() and not any(folder.iterdir()):
                    folder.rmdir()
                conn.execute("update meta.pipeline_runs set archive_purged_at=clock_timestamp() where run_id=%s", (run_id,))
        return {"removed_files": removed}
