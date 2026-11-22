from psycopg import sql

from .config import connect
from .contract import TABLES, digest


def migration():
    statements = [f"create schema if not exists {name}" for name in ("ods", "meta", "dim", "dwd", "dws", "ads")]
    statements.extend([
        """create table meta.source_binding (singleton boolean primary key default true check(singleton),
            source_id text unique not null, fingerprint text not null)""",
        """create table meta.pipeline_runs (run_id uuid primary key, source_id text not null,
            command text not null, mode text not null, status text not null check(status in ('RUNNING','SUCCEEDED','FAILED','ABORTED')),
            started_at timestamptz not null default clock_timestamp(), finished_at timestamptz,
            source_time timestamptz, snapshot text, manifest jsonb not null default '[]',
            error text, archive_purged_at timestamptz)""",
        """create table meta.table_runs (run_id uuid references meta.pipeline_runs, table_name text,
            extracted bigint not null, inserted bigint not null, updated bigint not null, deleted bigint not null,
            primary key(run_id, table_name))""",
        """create table meta.extract_watermarks (table_name text primary key, source_time timestamptz not null,
            run_id uuid not null references meta.pipeline_runs)""",
        """create table meta.reconciliation_differences (run_id uuid references meta.pipeline_runs, table_name text,
            record_id text, change_type text not null, source_hash text, ods_hash text,
            primary key(run_id, table_name, record_id))""",
        """create table meta.dirty_dates (business_date date primary key, run_id uuid references meta.pipeline_runs,
            changed_at timestamptz not null default clock_timestamp())""",
    ])
    for t in TABLES:
        fields = ", ".join(f'"{n}" {kind}' for n, kind in t.fields)
        statements.append(f"""create table ods.{t.name} ({fields},
            _source_id text not null, _row_hash text not null,
            _last_changed_run_id uuid not null references meta.pipeline_runs,
            _loaded_at timestamptz not null default clock_timestamp(), primary key({t.pk}))""")
    statements.extend([
        "create index ods_reservation_date on ods.reservations(date)",
        "create index ods_waitlist_date on ods.waitlists(date)",
    ])
    return ";\n".join(statements) + ";"


def validate_versions(versions):
    from modeling.schema import migration as migration_v2
    from orchestration.schema import migration as migration_v3
    known = [(1, digest(migration().encode())), (2, digest(migration_v2().encode())), (3, digest(migration_v3().encode()))]
    if versions != known[:len(versions)] or len(versions) > len(known):
        raise ValueError("Unknown or changed warehouse migration; refusing to reset")


def initialize(config):
    ddl = migration()
    checksum = digest(ddl.encode())
    with connect(config.target, admin=True) as conn, conn.transaction():
        # Resolve aliases before creating even the migration metadata schema.
        with connect(config.source) as source:
            source_identity = source.execute("select current_database(),inet_server_addr()::text,inet_server_port()").fetchone()
        target_identity = conn.execute("select current_database(),inet_server_addr()::text,inet_server_port()").fetchone()
        if source_identity == target_identity:
            raise ValueError("Source and target point to the same physical database")
        conn.execute("create schema if not exists meta")
        conn.execute("create table if not exists meta.schema_migrations(version integer primary key, checksum text not null)")
        versions = conn.execute("select version, checksum from meta.schema_migrations order by version").fetchall()
        validate_versions(versions)
        if not versions:
            conn.execute(ddl)
            conn.execute("insert into meta.schema_migrations values (1,%s)", (checksum,))
            conn.execute("insert into meta.source_binding(source_id,fingerprint) values (%s,%s)", (config.source_id, config.fingerprint))
        binding = conn.execute("select source_id,fingerprint from meta.source_binding").fetchone()
        if binding != (config.source_id, config.fingerprint):
            raise ValueError("Source identity does not match warehouse binding")
        role = config.target["user"]
        if not conn.execute("select 1 from pg_roles where rolname=%s", (role,)).fetchone():
            conn.execute(sql.SQL("create role {} login nosuperuser nocreatedb nocreaterole noreplication password {}").format(sql.Identifier(role), sql.Literal(config.target["password"])))
        conn.execute(sql.SQL("grant connect, temporary on database {} to {}").format(sql.Identifier(config.target["dbname"]), sql.Identifier(role)))
        conn.execute(sql.SQL("grant usage on schema ods,meta to {}").format(sql.Identifier(role)))
        conn.execute(sql.SQL("grant select on all tables in schema ods,meta to {}").format(sql.Identifier(role)))
        conn.execute(sql.SQL("grant insert,update,delete on all tables in schema ods to {}").format(sql.Identifier(role)))
        for name in ("pipeline_runs", "table_runs", "extract_watermarks", "reconciliation_differences", "dirty_dates"):
            conn.execute(sql.SQL("grant insert,update,delete on meta.{} to {}").format(sql.Identifier(name), sql.Identifier(role)))
    return {"migration": 1, "checksum": checksum}
