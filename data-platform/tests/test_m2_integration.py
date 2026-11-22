from copy import deepcopy
from datetime import date, datetime, timedelta
from decimal import Decimal
import json
import os
import subprocess
import sys
from uuid import uuid4

import psycopg
import pytest

from ingestion.config import Config as IngestConfig, ROOT, connect
from ingestion.demo import source_admin, seed, uid
from ingestion.runner import Runner as IngestRunner, BusyError
from ingestion.schema import initialize as initialize_m1
from m0.fixtures import build_cases, build_invalid, case as make_case, reservation, expected
from modeling.config import Config
from modeling.fixtures import load_case
from modeling.registry import MODELS
from modeling.runner import Runner, QualityRejected
from modeling.schema import initialize

pytestmark = pytest.mark.m2_integration


@pytest.fixture(scope='module')
def cfg():
    if os.environ.get('M2_TEST_ENABLE') != '1':
        pytest.skip('Use scripts/verify-m2.ps1 for isolated model tests')
    result = Config.from_env()
    if not result.source_id.startswith('libseat-verify-m2-'):
        pytest.fail('M2 integration tests require isolated verifier identity')
    return result


def scalar(cfg, query, params=()):
    with connect(cfg.target) as conn:
        return conn.execute(query, params).fetchone()[0]


def signature(cfg, excluded_dates=None, metadata=False):
    result = []
    with connect(cfg.target) as conn:
        for m in MODELS:
            cols = '*' if metadata else ','.join(m.columns)
            where, params = '', ()
            if excluded_dates and m.partitioned:
                where, params = 'where business_date not between %s and %s', excluded_dates
            rows = conn.execute(f"select to_jsonb(x) from (select {cols} from {m.relation} {where} order by {','.join(m.keys)}) x", params).fetchall()
            result.append((m.name, rows))
    return result


def assert_golden(cfg, sample):
    with connect(cfg.target) as conn:
        conn.row_factory = psycopg.rows.dict_row
        row = conn.execute('select * from ads.library_dashboard where business_date=%s', (sample['business_date'],)).fetchone()
    gold = sample['expected_metrics']
    for name in ('root_reservation_count','usage_seconds','active_root_count','cancelled_root_count','pending_waitlist_count'):
        assert row[name] == gold[name], (sample['case_id'], name)
    assert abs(row['usage_minutes']-Decimal(str(gold['usage_minutes']))) <= Decimal('0.00000001')
    for name, prefix in (('checkin_rate','checkin'),('no_show_rate','no_show'),('waitlist_conversion_rate','waitlist')):
        assert row[prefix+'_numerator'] == gold[name]['numerator']
        assert row[prefix+'_denominator'] == gold[name]['denominator']
        expected_rate = None if gold[name]['value'] is None else Decimal(str(gold[name]['value'])).quantize(Decimal('0.00000001'))
        assert row[name] == expected_rate, (sample['case_id'],name)


def test_00_all_golden_snapshots(cfg):
    with pytest.raises(ValueError,match='First model build'):
        Runner(cfg).build('dirty')
    for sample in build_cases()['cases']:
        load_case(cfg, sample)
        result = Runner(cfg).build(as_of=sample['as_of'])
        assert result['quality_status'] == 'PASS'
        assert_golden(cfg, sample)
        print('M2_GOLDEN', sample['case_id'], 'PASS',flush=True)


@pytest.mark.parametrize('invalid', build_invalid()['cases'], ids=lambda c: c['case_id'])
def test_01_sql_quality_rejects_original_bad_inputs(cfg, invalid):
    # Real ODS PKs stay intact. Inject duplicates only in the copied raw work input.
    sample = deepcopy(invalid['input'])
    seen = set()
    sample['reservations'] = [r for r in sample['reservations'] if not (r['reservation_id'] in seen or seen.add(r['reservation_id']))]
    load_case(cfg, sample)
    before = signature(cfg, metadata=True)
    def hook(stage, **context):
        if stage == 'after_snapshot' and invalid['case_id'] == 'duplicate_key':
            context['conn'].execute(f"insert into {context['work']}.input_reservations select * from {context['work']}.input_reservations limit 1")
    with pytest.raises(QualityRejected):
        Runner(cfg, hook).build(as_of=sample['as_of'])
    assert signature(cfg, metadata=True) == before
    assert scalar(cfg, 'select count(*) from meta.dirty_dates') > 0
    with connect(cfg.target) as conn:
        codes = [r[0] for r in conn.execute("select code from meta.model_quality_issues where run_id=(select run_id from meta.model_runs order by started_at desc limit 1)")]
    assert set(invalid['expected_errors']) <= set(codes)


@pytest.mark.parametrize('fault,code',[('checkin','MISSING_CHECKIN'),('user','MISSING_REFERENCE')])
def test_missing_required_and_reference_block_publication(cfg,fault,code):
    sample=build_cases()['cases'][0]
    load_case(cfg,sample)
    before=signature(cfg,metadata=True)
    def hook(stage,**ctx):
        if stage == 'after_snapshot':
            query=f"update {ctx['work']}.input_reservations set checkin_at=null" if fault=='checkin' else f"delete from {ctx['work']}.input_users"
            ctx['conn'].execute(query)
    with pytest.raises(QualityRejected):
        Runner(cfg,hook).build(as_of=sample['as_of'])
    assert signature(cfg,metadata=True)==before
    assert scalar(cfg,"select count(*) from meta.model_quality_issues where run_id=(select run_id from meta.model_runs order by started_at desc limit 1) and code=%s",(code,))>0


def test_02_overlap_warn_adjacent_microseconds_and_empty(cfg):
    sample = make_case('overlap',17,'overlap','3600+3600 with 1800 overlap = 5400',
        [reservation(),reservation('child',start='10:30',end='11:30',checkin='10:30',completed='11:30',parent='root')], expected(1,1,0,5400),(2,1,0))
    load_case(cfg,sample)
    assert Runner(cfg).build(as_of=sample['as_of'])['quality_status'] == 'WARN'
    assert_golden(cfg,sample)
    adjacent=build_cases()['cases'][5]
    load_case(cfg,adjacent)
    assert Runner(cfg).build(as_of=adjacent['as_of'])['quality_status'] == 'PASS'
    micro=make_case('micro',18,'microseconds','0.8s + 0.2s = 1s; allocate cumulative floors 0 then 1',
        [reservation(start='10:59',end='11:29',checkin='10:59:59.200000',completed='11:00:00.200000')],expected(1,1,0,1),(1,1,0))
    load_case(cfg,micro)
    Runner(cfg).build(as_of=micro['as_of'])
    assert_golden(cfg,micro)
    with connect(cfg.target) as conn:
        assert conn.execute('select hour,usage_seconds from dws.library_hour where hour in (10,11) order by hour').fetchall() == [(10,0),(11,1)]
    empty=make_case('empty',19,'empty','zero counts, null rates',[],expected(0,0,0,0),(0,0,0))
    load_case(cfg,empty)
    Runner(cfg).build(as_of=empty['as_of'])
    assert_golden(cfg,empty)
    rounding=make_case('rounding',20,'rounding','one checked and two no-shows: 1/3 and 2/3',
        [reservation(),reservation('other1',start='11:00',end='12:00',status='NO_SHOW',checkin=None,completed=None),
         reservation('other2',start='12:00',end='13:00',status='NO_SHOW',checkin=None,completed=None)],expected(3,1,2,3600),(3,3,0))
    load_case(cfg,rounding)
    Runner(cfg).build(as_of=rounding['as_of'])
    assert_golden(cfg,rounding)
    # as_of clips current states; it does not reject a completed record merely
    # because completion occurred after the requested calculation cutoff.
    evolving=build_cases()['cases'][0]
    load_case(cfg,evolving)
    Runner(cfg).build(as_of='2026-11-19T10:30:00+08:00')
    assert scalar(cfg,'select sum(usage_seconds) from ads.library_dashboard')==1800
    assert scalar(cfg,'select count(*) from meta.dirty_dates')==0
    Runner(cfg).build('dirty',as_of='2026-11-19T10:45:00+08:00')
    assert scalar(cfg,'select sum(usage_seconds) from ads.library_dashboard')==2700


def test_03_repeat_and_failure_preserve_publication(cfg):
    normal=build_cases()['cases'][0]
    load_case(cfg,normal)
    Runner(cfg).build(as_of=normal['as_of'])
    before=signature(cfg)
    Runner(cfg).build(as_of=normal['as_of'])
    assert signature(cfg) == before
    snapshot_count=scalar(cfg,'select count(*) from dim.seat_daily_snapshot')
    before_meta=signature(cfg,metadata=True)
    late=build_cases()['cases'][-2]
    load_case(cfg,late)
    for fault in ('broken_model','before_commit'):
        def hook(stage, **ctx):
            if fault == 'broken_model' and stage == 'after_snapshot':
                ctx['conn'].execute(f"alter table {ctx['work']}.input_reservations drop column start_time")
            if fault == 'before_commit' and stage == 'before_commit':
                assert signature(cfg,metadata=True) == before_meta
                raise RuntimeError('injected before publication commit')
        with pytest.raises(RuntimeError):
            Runner(cfg,hook).build(as_of=late['as_of'])
        assert signature(cfg,metadata=True) == before_meta
        assert scalar(cfg,'select count(*) from meta.dirty_dates') > 0
    assert scalar(cfg,'select count(*) from dim.seat_daily_snapshot') == snapshot_count


def test_04_lock_dirty_versions_orphans_and_commit_confirmation(cfg):
    sample=build_cases()['cases'][0]
    load_case(cfg,sample)
    ingestion=IngestConfig.from_env()
    other_version=uuid4()
    with connect(cfg.target,admin=True) as conn:
        conn.execute("insert into meta.pipeline_runs(run_id,source_id,command,mode,status) values(%s,%s,'fixture','full','SUCCEEDED')",(other_version,cfg.source_id))
        conn.execute("insert into meta.dirty_dates(business_date,run_id) values('2026-11-18',%s) on conflict do nothing",(other_version,))
    def hook(stage, **context):
        if stage == 'after_build':
            with pytest.raises(BusyError):
                IngestRunner(ingestion).run()
            process=subprocess.run([sys.executable,'-m','modeling','build','--all'],capture_output=True,text=True)
            assert process.returncode == 2
            with connect(cfg.target,admin=True) as admin:
                admin.execute("update meta.dirty_dates set run_id=%s where business_date='2026-11-19'",(other_version,))
    Runner(cfg,hook).build('range','2026-11-19','2026-11-19',sample['as_of'])
    assert scalar(cfg,'select count(*) from meta.dirty_dates') == 2
    orphan=uuid4(); schema='m2_work_'+orphan.hex
    with connect(cfg.target) as conn:
        conn.execute(f'create schema {schema}')
        conn.execute("insert into meta.model_runs(run_id,source_id,mode,status,work_schema,artifacts) values(%s,%s,'all','RUNNING',%s,'test')",(orphan,cfg.source_id,schema))
    def after_commit(stage,**ctx):
        if stage == 'after_commit':
            ctx['conn'].close()
            raise psycopg.OperationalError('simulated missing commit acknowledgement')
    assert Runner(cfg,after_commit).build(as_of=sample['as_of'])['status'] == 'SUCCEEDED'
    assert scalar(cfg,'select status from meta.model_runs where run_id=%s',(orphan,)) == 'ABORTED'
    assert scalar(cfg,'select count(*) from pg_namespace where nspname like %s',('m2_work_%',)) == 0


def test_05_historical_backfill_deletion_and_dimension_changes(cfg):
    ingestion=IngestConfig.from_env()
    IngestRunner(ingestion).run('repair')
    Runner(cfg).build()
    first=date(2026,8,22); last=first+timedelta(days=6)
    other=signature(cfg,(first,last),metadata=True)
    old_seconds=scalar(cfg,'select sum(usage_seconds) from ads.library_dashboard where business_date=%s',(first,))
    with source_admin(ingestion) as conn:
        conn.execute("update reservations set completed_at=completed_at-interval '2 minutes' where reservation_id=%s",(uid('reservation/89'),))
    IngestRunner(ingestion).run(mode='incremental')
    Runner(cfg).build('range',first,last)
    assert scalar(cfg,'select sum(usage_seconds) from ads.library_dashboard where business_date=%s',(first,)) == old_seconds-120
    after=signature(cfg,(first,last),metadata=True)
    assert [(n,v) for (n,v),m in zip(other,MODELS) if m.partitioned] == [(n,v) for (n,v),m in zip(after,MODELS) if m.partitioned]
    before=signature(cfg)
    Runner(cfg).build('range',first,last)
    assert signature(cfg) == before
    deleted=first+timedelta(days=1)
    with source_admin(ingestion) as conn:
        conn.execute('delete from reservations where date=%s',(deleted,))
    IngestRunner(ingestion).run('repair')
    Runner(cfg).build('dirty')
    assert scalar(cfg,'select sum(root_reservation_count) from ads.library_dashboard where business_date=%s',(deleted,)) == 0
    with source_admin(ingestion) as conn:
        conn.execute('update seats set floor=2 where seat_id=%s',(uid('seat/0'),))
    IngestRunner(ingestion).run(mode='incremental')
    assert scalar(cfg,'select count(*) from meta.dirty_dates') >= 89
    Runner(cfg).build('dirty')
    assert scalar(cfg,'select min(floor) from dwd.reservation_segment where seat_id=%s',(uid('seat/0'),)) == 2
    assert scalar(cfg,'select count(*) from meta.dirty_dates') == 0
    # M1 recognizes v2 without resetting or reapplying its v1 DDL.
    assert initialize_m1(ingestion)['migration'] == 1
    assert initialize(cfg)['migration'] == 2


def test_06_scale_and_permissions(cfg):
    ingestion=IngestConfig.from_env()
    seed(ingestion,100000)
    IngestRunner(ingestion).run('repair')
    result=Runner(cfg).build()
    assert scalar(cfg,'select count(*) from dwd.reservation_segment') >= 100000
    assert scalar(cfg,'select count(*) from meta.model_partitions') == 90
    assert scalar(cfg,'select count(*) from meta.dirty_dates') == 0
    with connect(cfg.target) as conn:
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            conn.execute("update ods.libraries set name='forbidden'")
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            conn.execute('delete from meta.extract_watermarks')
        snapshot=conn.execute('select snapshot_date,observed_at from meta.dimension_snapshot_days order by snapshot_date limit 1').fetchone()
        assert snapshot[0] == snapshot[1].astimezone(__import__('zoneinfo').ZoneInfo('Asia/Shanghai')).date()
    print('M2_SCALE',json.dumps(result))
