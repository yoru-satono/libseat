import os
from psycopg import sql
from ingestion.config import connect
from ingestion.contract import LOCK_KEY, digest


def migration():
    return """create table meta.orchestration_runs(
        workflow_id text primary key, source_id text not null, mode text not null,
        date_from date,date_to date,status text not null,started_at timestamptz not null default clock_timestamp(),
        finished_at timestamptz,input_run_id uuid,model_run_id uuid,error_phase text,error_type text);
    create table meta.orchestration_steps(
        workflow_id text references meta.orchestration_runs,phase text,attempt integer,
        status text not null,started_at timestamptz not null default clock_timestamp(),finished_at timestamptz,
        input_run_id uuid,model_run_id uuid,error_type text,primary key(workflow_id,phase,attempt));
    create view meta.analytics_partitions as
        select p.business_date,p.run_id,p.input_run_id,p.as_of,p.quality_status,r.finished_at generated_at
        from meta.model_partitions p join meta.model_runs r on r.run_id=p.run_id;
    create view meta.analytics_workflows as select workflow_id,mode,date_from,date_to,status,
        started_at,finished_at,input_run_id,model_run_id,error_phase,error_type from meta.orchestration_runs;
    """


def initialize(config):
    from ingestion.schema import validate_versions
    from ingestion.runner import BusyError
    with connect(config.target,admin=True) as conn:
        if not conn.execute('select pg_try_advisory_lock(%s,%s)',LOCK_KEY).fetchone()[0]:
            raise BusyError('Warehouse is busy')
        with conn.transaction():
            versions=conn.execute('select version,checksum from meta.schema_migrations order by version').fetchall()
            validate_versions(versions)
            if len(versions)<2:
                raise ValueError('Initialize M1 and M2 first')
            if conn.execute('select source_id from meta.source_binding').fetchone() != (config.source_id,):
                raise ValueError('Source identity mismatch')
            if len(versions)==2:
                conn.execute(migration())
                conn.execute('insert into meta.schema_migrations values(3,%s)',(digest(migration().encode()),))
            conn.execute(sql.SQL('grant select on meta.model_partitions to {}').format(sql.Identifier(os.environ['M1_TARGET_USER'])))
            for prefix in ('M3_TARGET','ANALYTICS'):
                name=os.environ[prefix+'_USER']; password=os.environ[prefix+'_PASSWORD']; role=sql.Identifier(name)
                if not conn.execute('select 1 from pg_roles where rolname=%s',(name,)).fetchone():
                    conn.execute(sql.SQL('create role {} login nosuperuser nocreatedb nocreaterole password {}').format(role,sql.Literal(password)))
                conn.execute(sql.SQL('grant connect on database {} to {}').format(sql.Identifier(config.target['dbname']),role))
                conn.execute(sql.SQL('grant usage on schema meta,dim,dws,ads to {}').format(role))
                if prefix=='M3_TARGET':
                    conn.execute(sql.SQL('grant select on meta.source_binding,meta.extract_watermarks,meta.model_runs to {}').format(role))
                    conn.execute(sql.SQL('grant select,insert,update on meta.orchestration_runs,meta.orchestration_steps to {}').format(role))
                else:
                    conn.execute(sql.SQL('alter role {} set default_transaction_read_only=on').format(role))
                    conn.execute(sql.SQL('grant select on dim.library,dws.library_day,dws.library_hour,ads.library_dashboard,meta.analytics_partitions,meta.analytics_workflows to {}').format(role))
    return {'migration':3,'checksum':digest(migration().encode())}
