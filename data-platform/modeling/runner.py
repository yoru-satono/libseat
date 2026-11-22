from contextlib import contextmanager
from datetime import date, datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
from uuid import UUID, uuid4

from psycopg.types.json import Jsonb

from ingestion.config import ROOT, connect, connection_values
from ingestion.contract import LOCK_KEY, TABLES
from ingestion.runner import BusyError, noop
from .registry import META, MODELS, SNAPSHOTS


class QualityRejected(RuntimeError):
    pass


def aware(value):
    result = datetime.fromisoformat(value) if isinstance(value, str) else value
    if result.utcoffset() is None:
        raise ValueError("as_of requires an explicit timezone")
    return result.astimezone(timezone.utc)


class Runner:
    def __init__(self, config, hook=noop):
        self.config, self.hook = config, hook

    @contextmanager
    def locked(self):
        with connect(self.config.target) as conn:
            if not conn.execute("select pg_try_advisory_lock(%s,%s)", LOCK_KEY).fetchone()[0]:
                raise BusyError("Warehouse is busy")
            if conn.execute("select source_id from meta.source_binding").fetchone() != (self.config.source_id,):
                raise ValueError("Source identity mismatch")
            yield conn

    def clean_work(self, conn, run_id, work):
        if work != "m2_work_"+str(run_id).replace("-", "") or not re.fullmatch(r"m2_work_[0-9a-f]{32}", work):
            raise ValueError("Refusing to drop an unowned/non-M2 schema")
        owner = conn.execute("select nspowner=current_user::regrole from pg_namespace where nspname=%s", (work,)).fetchone()
        if owner and not owner[0]:
            raise ValueError("Work schema belongs to another role")
        conn.execute(f'drop schema if exists "{work}" cascade')

    def build_dbt(self, folder, work, as_of):
        env = os.environ.copy()
        transport = connection_values(self.config.target)
        env.update(M2_WORK_SCHEMA=work, M2_TARGET_USER=self.config.target["user"], M2_TARGET_PASSWORD=self.config.target["password"],
                   M1_TARGET_HOST=transport["host"], M1_TARGET_PORT=str(transport["port"]), M1_TARGET_DB=self.config.target["dbname"],
                   DBT_SEND_ANONYMOUS_USAGE_STATS="false", DBT_USE_COLORS="false",
                   DBT_TARGET_PATH=str(folder/"target"), DBT_LOG_PATH=str(folder/"logs"))
        executable = Path(sys.executable).with_name("dbt.exe" if os.name == "nt" else "dbt")
        args = [str(executable), "build", "--project-dir", str(ROOT/"warehouse"), "--profiles-dir", str(ROOT/"warehouse"),
                "--vars", json.dumps({"as_of": as_of.isoformat()})]
        with open(folder/"dbt-output.log", "w", encoding="utf-8") as output:
            process = subprocess.run(args, cwd=ROOT, env=env, stdout=output, stderr=subprocess.STDOUT)
        result_file = folder/"target/run_results.json"
        result = json.loads(result_file.read_text(encoding="utf-8")) if result_file.exists() else {}
        if process.returncode:
            failures = [r for r in result.get("results", []) if r["status"] == "fail"]
            if failures:
                raise QualityRejected("dbt data tests rejected the batch; inspect run artifacts")
            raise RuntimeError("dbt failed; inspect ignored dbt-output.log")

    def persist_quality(self, conn, run_id, work):
        conn.execute("delete from meta.model_quality_issues where run_id=%s", (run_id,))
        for name in ("quality_base", "quality_chain", "quality_usage"):
            if conn.execute("select to_regclass(%s)", (f"{work}.{name}",)).fetchone()[0]:
                conn.execute(f"insert into meta.model_quality_issues select %s,code,severity,entity,record_id,business_date,details from {work}.{name}", (run_id,))
        return dict(conn.execute("select severity,count(*) from meta.model_quality_issues where run_id=%s group by severity", (run_id,)).fetchall())

    def publish(self, conn, run_id, input_id, source_time, as_of, work, quality):
        meta_names = tuple(p.split(":")[0] for p in META.split())
        generated = conn.execute("select clock_timestamp()").fetchone()[0]
        for m in MODELS:
            columns = ",".join(m.columns)
            if m.partitioned:
                conn.execute(f"delete from {m.relation} where business_date in (select business_date from {work}.scope_dates)")
                conn.execute(f"insert into {m.relation} ({columns},{','.join(meta_names)}) select {columns},%s,%s,%s,%s from {work}.{m.name}", (run_id, input_id, as_of, generated))
            else:
                if m.name != "dim_date":
                    key = m.keys[0]
                    conn.execute(f"delete from {m.relation} where {key} not in (select {key} from {work}.{m.name})")
                assignments = ",".join(f"{n}=excluded.{n}" for n in (*m.columns, *meta_names) if n not in m.keys)
                conn.execute(f"""insert into {m.relation} as live ({columns},{','.join(meta_names)})
                    select {columns},%s,%s,%s,%s from {work}.{m.name} where true
                    on conflict({','.join(m.keys)}) do update set {assignments}
                    where row({','.join('live.'+c for c in m.columns)}) is distinct from row({','.join('excluded.'+c for c in m.columns)})""", (run_id, input_id, as_of, generated))
        snapshot_date = conn.execute("select (%s::timestamptz at time zone 'Asia/Shanghai')::date", (source_time,)).fetchone()[0]
        exists = conn.execute("select 1 from meta.dimension_snapshot_days where snapshot_date=%s", (snapshot_date,)).fetchone()
        if not exists:
            conn.execute("insert into meta.dimension_snapshot_days values (%s,%s,%s,%s)", (snapshot_date, input_id, source_time, run_id))
            for model, relation, definition, _ in SNAPSHOTS:
                columns = ",".join(p.split(":")[0] for p in definition.split())
                conn.execute(f"insert into {relation} select %s,{columns},%s,%s,%s from {work}.{model}", (snapshot_date, source_time, input_id, run_id))
        conn.execute(f"""insert into meta.model_partitions
            select business_date,%s,%s,%s,%s from {work}.scope_dates
            on conflict(business_date) do update set run_id=excluded.run_id,input_run_id=excluded.input_run_id,as_of=excluded.as_of,quality_status=excluded.quality_status""", (run_id, input_id, as_of, quality))
        conn.execute("""delete from meta.dirty_dates d using meta.model_run_dates s
            where s.run_id=%s and d.business_date=s.business_date and d.run_id=s.dirty_version""", (run_id,))

    def build(self, mode="all", from_date=None, to_date=None, as_of=None, *, business_date=None, expected_input_run_id=None, run_id=None):
        start = time.monotonic()
        run_id = UUID(str(run_id)) if run_id else uuid4()
        work = "m2_work_"+run_id.hex
        folder = self.config.artifacts/str(run_id)
        folder.mkdir(parents=True, exist_ok=False)
        cleanup_warning = None
        with self.locked() as conn:
            for old, schema, state in conn.execute("""select r.run_id,r.work_schema,r.status from meta.model_runs r
                left join pg_namespace n on n.nspname=r.work_schema where r.status='RUNNING' or n.oid is not null""").fetchall():
                if state == 'RUNNING':
                    conn.execute("update meta.model_runs set status='ABORTED',finished_at=clock_timestamp() where run_id=%s", (old,))
                self.clean_work(conn, old, schema)
            baseline = conn.execute("select exists(select 1 from meta.model_runs where status='SUCCEEDED')").fetchone()[0]
            if mode != "all" and not baseline:
                raise ValueError("First model build must use --all")
            conn.execute("insert into meta.model_runs(run_id,source_id,mode,status,work_schema,artifacts) values (%s,%s,%s,'RUNNING',%s,%s)", (run_id, self.config.source_id, mode, work, str(folder)))
            try:
                with conn.transaction():
                    conn.execute("set transaction isolation level repeatable read")
                    inputs = conn.execute("select distinct run_id,source_time from meta.extract_watermarks").fetchall()
                    if len(inputs) != 1 or conn.execute("select count(*) from meta.extract_watermarks").fetchone()[0] != 6:
                        raise ValueError("Six consistent M1 watermarks are required")
                    input_id, source_time = inputs[0]
                    if expected_input_run_id and input_id != UUID(str(expected_input_run_id)):
                        raise ValueError("ODS input changed after reconciliation; restart the workflow")
                    if conn.execute("select status from meta.pipeline_runs where run_id=%s", (input_id,)).fetchone() != ("SUCCEEDED",):
                        raise ValueError("M1 input batch did not succeed")
                    as_of = aware(as_of) if as_of else source_time
                    if mode == "range":
                        first, last = date.fromisoformat(str(from_date)), date.fromisoformat(str(to_date))
                        if first > last:
                            raise ValueError("from_date must not exceed to_date")
                        scope = [first+timedelta(days=i) for i in range((last-first).days+1)]
                    else:
                        query = "select business_date from meta.dirty_dates"
                        if mode == "all":
                            query += " union select date from ods.reservations union select date from ods.waitlists union select business_date from meta.model_partitions"
                        else:
                            query += " union select date from ods.reservations where status in ('CHECKED_IN','IN_USE') union select business_date from meta.model_partitions where as_of < ((business_date+1)::timestamp at time zone 'Asia/Shanghai')"
                        scope = sorted(r[0] for r in conn.execute(query) if r[0] is not None)
                        if mode == "daily":
                            scope = sorted(set(scope) | {date.fromisoformat(str(business_date))})
                    conn.execute(f"create schema {work}")
                    conn.execute(f"create table {work}.scope_dates(business_date date primary key)")
                    for day in scope:
                        conn.execute(f"insert into {work}.scope_dates values (%s)", (day,))
                    conn.execute(f"""insert into meta.model_run_dates
                        select %s,s.business_date,d.run_id from {work}.scope_dates s left join meta.dirty_dates d using(business_date)""", (run_id,))
                    for t in TABLES:
                        conn.execute(f"create table {work}.input_{t.name} as select {','.join(t.columns)} from ods.{t.name}")
                        conn.execute(f"create index input_{t.name}_key on {work}.input_{t.name}({t.pk})")
                    conn.execute("update meta.model_runs set input_run_id=%s,source_time=%s,as_of=%s,scope_dates=%s where run_id=%s", (input_id, source_time, as_of, Jsonb([str(d) for d in scope]), run_id))
                    self.hook("after_snapshot", conn=conn, work=work, run_id=run_id)
                self.build_dbt(folder, work, as_of)
                issues = self.persist_quality(conn, run_id, work)
                if issues.get("ERROR", 0):
                    raise QualityRejected("Critical quality issues")
                quality = "WARN" if issues.get("WARN", 0) else "PASS"
                self.hook("after_build", conn=conn, work=work, run_id=run_id)
                with conn.transaction():
                    self.publish(conn, run_id, input_id, source_time, as_of, work, quality)
                    conn.execute("update meta.model_runs set status='SUCCEEDED',quality_status=%s,finished_at=clock_timestamp() where run_id=%s", (quality, run_id))
                    self.hook("before_commit", conn=conn, work=work, run_id=run_id)
                self.hook("after_commit", conn=conn, work=work, run_id=run_id)
            except Exception as exc:
                with connect(self.config.target) as recovery:
                    state = recovery.execute("select status from meta.model_runs where run_id=%s", (run_id,)).fetchone()
                    if state != ("SUCCEEDED",):
                        if not conn.closed:
                            self.persist_quality(conn, run_id, work)
                        rejected = isinstance(exc, QualityRejected)
                        if rejected and not recovery.execute("select 1 from meta.model_quality_issues where run_id=%s and severity='ERROR'", (run_id,)).fetchone():
                            recovery.execute("insert into meta.model_quality_issues values(%s,'DBT_TEST_FAILURE','ERROR','dbt',null,null,'refer to run_results.json')", (run_id,))
                        recovery.execute("update meta.model_runs set status=%s,error=%s,finished_at=clock_timestamp() where run_id=%s", ("REJECTED" if rejected else "FAILED", self.config.redact(str(exc)), run_id))
                        raise
            finally:
                try:
                    with connect(self.config.target) as cleanup:
                        self.clean_work(cleanup, run_id, work)
                except Exception as cleanup_error:
                    # Cleanup failure is distinct from the durable publication result.
                    cleanup_warning = self.config.redact(str(cleanup_error))
                    (folder/'cleanup-warning.txt').write_text(cleanup_warning,encoding='utf-8')
        return {"run_id": str(run_id), "input_run_id": str(input_id), "dates": len(scope), "status": "SUCCEEDED", "quality_status": quality,
                "as_of": as_of.isoformat(), "elapsed_seconds": round(time.monotonic()-start, 3), "artifacts": str(folder), "cleanup_warning": cleanup_warning}

    def status(self):
        with connect(self.config.target) as conn:
            if conn.execute("select source_id from meta.source_binding").fetchone() != (self.config.source_id,):
                raise ValueError("Source identity mismatch")
            return {"recent_runs": conn.execute("select run_id,status,quality_status,input_run_id,as_of,scope_dates,error from meta.model_runs order by started_at desc limit 20").fetchall(),
                    "published_dates": conn.execute("select count(*) from meta.model_partitions").fetchone()[0],
                    "pending_dates": conn.execute("select count(*) from meta.dirty_dates").fetchone()[0]}
