"""Read-only acceptance summaries; never export connection credentials or source rows."""
import json
import os
from pathlib import Path
from psycopg.rows import dict_row
from ingestion.config import connect
from ingestion.contract import normalize
from modeling.config import Config
from modeling.registry import MODELS


def main():
    config=Config.from_env()
    with connect(config.target,admin=True) as conn:
        if conn.execute('select source_id from meta.source_binding').fetchone() != (config.source_id,):
            raise ValueError('Source identity mismatch')
        conn.row_factory=dict_row
        def rows(query): return conn.execute(query).fetchall()
        report=dict(source_id=config.source_id,
            versions=rows('select version,checksum from meta.schema_migrations order by version'),
            counts={m.relation:conn.execute('select count(*) n from '+m.relation).fetchone()['n'] for m in MODELS},
            workflows=rows('select * from meta.orchestration_runs order by started_at'),
            steps=rows('select * from meta.orchestration_steps order by started_at'),
            models=rows('select run_id,input_run_id,mode,status,quality_status,started_at,finished_at,scope_dates from meta.model_runs order by started_at'),
            pending=rows('select count(*) n from meta.dirty_dates'),
            private_schemas=rows("select count(*) n from pg_namespace where nspname like 'm2_work_%'"),
            postgres=rows('show server_version'))
    folder=Path(os.environ.get('M3_VERIFY_ROOT',os.environ['M3_RUNTIME_ROOT']))
    (folder/'warehouse-result.json').write_text(json.dumps(report,default=normalize,indent=2),encoding='utf-8')
    print(json.dumps({'evidence':'saved','published_rows':report['counts']['dwd.reservation_segment'],'model_runs':len(report['models'])}))


if __name__=='__main__':
    main()
