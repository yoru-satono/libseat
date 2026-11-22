from psycopg import sql

from ingestion.config import connect
from ingestion.contract import LOCK_KEY, digest
from .registry import META, MODELS, SNAPSHOTS


def migration():
    statements = [
        """create table meta.model_runs(run_id uuid primary key, source_id text not null,
        input_run_id uuid references meta.pipeline_runs, source_time timestamptz, as_of timestamptz,
        mode text not null, status text not null check(status in ('RUNNING','SUCCEEDED','REJECTED','FAILED','ABORTED')),
        quality_status text, started_at timestamptz not null default clock_timestamp(),finished_at timestamptz,
        work_schema text not null, scope_dates jsonb not null default '[]',error text,artifacts text not null)""",
        """create table meta.model_run_dates(run_id uuid references meta.model_runs,business_date date,
        dirty_version uuid,primary key(run_id,business_date))""",
        """create table meta.model_quality_issues(run_id uuid references meta.model_runs,code text,severity text,
        entity text,record_id text,business_date date,details text)""",
        """create table meta.model_partitions(business_date date primary key,run_id uuid references meta.model_runs,
        input_run_id uuid not null,as_of timestamptz not null,quality_status text not null)""",
        """create table meta.dimension_snapshot_days(snapshot_date date primary key,input_run_id uuid not null,
        observed_at timestamptz not null,run_id uuid references meta.model_runs)""",
    ]
    for m in MODELS:
        fields = ",".join(f'"{n}" {kind}' for n, kind in (*m.fields, *(tuple(p.split(":")) for p in META.split())))
        statements.append(f"create table {m.relation} ({fields},primary key({','.join(m.keys)}))")
        if m.partitioned:
            statements.append(f"create index {m.name}_date on {m.relation}(business_date)")
    for _, relation, definition, pk in SNAPSHOTS:
        fields = ",".join(f'"{n}" {kind}' for n, kind in (tuple(p.split(":")) for p in definition.split()))
        statements.append(f"create table {relation}(snapshot_date date,{fields},observed_at timestamptz,input_run_id uuid,model_run_id uuid,primary key(snapshot_date,{pk}))")
    return ";\n".join(statements)+";"


def initialize(config):
    from ingestion.schema import validate_versions
    from ingestion.runner import BusyError
    ddl = migration()
    with connect(config.target, admin=True) as conn:
        if not conn.execute("select pg_try_advisory_lock(%s,%s)", LOCK_KEY).fetchone()[0]:
            raise BusyError("Warehouse is busy")
        with conn.transaction():
            versions = conn.execute("select version,checksum from meta.schema_migrations order by version").fetchall()
            validate_versions(versions)
            if not versions:
                raise ValueError("Initialize M1 first")
            if conn.execute("select source_id from meta.source_binding").fetchone() != (config.source_id,):
                raise ValueError("Source identity mismatch")
            if len(versions) == 1:
                conn.execute(ddl)
                conn.execute("insert into meta.schema_migrations values(2,%s)", (digest(ddl.encode()),))
            role = sql.Identifier(config.target["user"])
            if not conn.execute("select 1 from pg_roles where rolname=%s", (config.target["user"],)).fetchone():
                conn.execute(sql.SQL("create role {} login nosuperuser nocreatedb nocreaterole password {}").format(role, sql.Literal(config.target["password"])))
            conn.execute(sql.SQL("grant connect,create on database {} to {}").format(sql.Identifier(config.target["dbname"]), role))
            conn.execute(sql.SQL("grant usage on schema ods,meta,dim,dwd,dws,ads to {}").format(role))
            conn.execute(sql.SQL("grant select on all tables in schema ods,meta,dim,dwd,dws,ads to {}").format(role))
            conn.execute(sql.SQL("grant insert,update,delete on all tables in schema dim,dwd,dws,ads to {}").format(role))
            for table in ("model_runs", "model_run_dates", "model_quality_issues", "model_partitions", "dimension_snapshot_days", "dirty_dates"):
                conn.execute(sql.SQL("grant insert,update,delete on meta.{} to {}").format(sql.Identifier(table), role))
    return {"migration": 2, "checksum": digest(ddl.encode())}
