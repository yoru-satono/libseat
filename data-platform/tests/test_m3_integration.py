from datetime import datetime,timedelta
from decimal import Decimal
import json
import os
from pathlib import Path
import time
from urllib.request import Request,urlopen
from zoneinfo import ZoneInfo
from uuid import uuid4

import pytest
import psycopg
from ingestion.config import Config as IngestConfig,connect
from ingestion.demo import source_admin,uid
from ingestion.runner import Runner as IngestRunner
from modeling.config import Config
from orchestration.client import Client
from orchestration.workflow import Workflow

pytestmark=pytest.mark.skipif(os.environ.get('M3_TEST_ENABLE')!='1',reason='Use scripts/verify-m3.ps1 for isolated scheduler/API tests')


@pytest.fixture(scope='module')
def cfg(): return Config.from_env()


def scalar(cfg,query,args=()):
    with connect(cfg.target,admin=True) as c: return c.execute(query,args).fetchone()[0]


def run(conf,success=True):
    c=Client(); created=c.trigger(conf); started=time.monotonic()
    result=c.wait(created['dag_run_id'])
    assert result['state']==('success' if success else 'failed'), result['dag_run_id']
    print('M3_RUN',json.dumps(dict(run_id=result['dag_run_id'],state=result['state'],seconds=round(time.monotonic()-started,3),conf=conf)),flush=True)
    return 'libseat_offline_daily:'+result['dag_run_id']


def snapshot(cfg):
    with connect(cfg.target,admin=True) as c:
        return c.execute('select business_date,run_id,input_run_id,as_of,quality_status from meta.model_partitions order by business_date').fetchall(),c.execute('select * from ads.library_dashboard order by library_id,business_date').fetchall()


def api(path,token=None):
    headers={'Authorization':'Bearer '+token} if token else {}
    with urlopen(Request('http://127.0.0.1:18081/api/v1'+path,headers=headers),timeout=15) as r: return json.load(r)


def test_00_bootstrap_scale(cfg):
    key=run({'mode':'all'})
    assert scalar(cfg,'select count(*) from dwd.reservation_segment')==100022
    assert scalar(cfg,'select count(*) from meta.model_partitions')==90
    assert scalar(cfg,'select count(*) from meta.dirty_dates')==0
    assert scalar(cfg,'select status from meta.orchestration_runs where workflow_id=%s',(key,))=='SUCCEEDED'
    assert scalar(cfg,'select sum(usage_seconds) from dws.library_hour')==scalar(cfg,'select sum(usage_seconds) from ads.library_dashboard')
    print('M3_SCALE',json.dumps({'rows':100022,'dates':90,'model_seconds':float(scalar(cfg,'select extract(epoch from (m.finished_at-m.started_at)) from meta.model_runs m join meta.orchestration_runs w on w.model_run_id=m.run_id where w.workflow_id=%s',(key,)))}),flush=True)


def test_01_auto_repair_daily_union_and_range(cfg):
    ingestion=IngestConfig.from_env()
    old=scalar(cfg,"select sum(usage_seconds) from ads.library_dashboard where business_date='2026-08-22'")
    with source_admin(ingestion) as c, c.transaction():
        c.execute('alter table reservations disable trigger trg_reservations_updated_at')
        c.execute("update reservations set completed_at=completed_at-interval '2 minutes',updated_at='2026-08-01' where reservation_id=%s",(uid('reservation/89'),))
        c.execute('alter table reservations enable trigger trg_reservations_updated_at')
        assert c.execute('select updated_at::date from reservations where reservation_id=%s',(uid('reservation/89'),)).fetchone()[0].isoformat()=='2026-08-01'
    key=run({'mode':'daily','business_date':'2026-11-21'})
    assert scalar(cfg,"select sum(usage_seconds) from ads.library_dashboard where business_date='2026-08-22'")==old-120
    assert scalar(cfg,"select count(*) from meta.model_partitions where business_date='2026-11-21'")==1
    assert scalar(cfg,'select count(*) from meta.reconciliation_differences')>0
    before=scalar(cfg,"select run_id from meta.model_partitions where business_date='2026-09-01'")
    signature=scalar(cfg,"select sum(usage_seconds) from ads.library_dashboard where business_date between '2026-08-22' and '2026-08-28'")
    run({'mode':'range','date_from':'2026-08-22','date_to':'2026-08-28'})
    assert scalar(cfg,"select run_id from meta.model_partitions where business_date='2026-09-01'")==before
    assert scalar(cfg,"select sum(usage_seconds) from ads.library_dashboard where business_date between '2026-08-22' and '2026-08-28'")==signature
    assert scalar(cfg,"select count(*) from meta.model_run_dates d join meta.orchestration_runs w on w.model_run_id=d.run_id where w.workflow_id=%s and d.business_date in ('2026-08-22','2026-11-21')",(key,))==2
    client=Client(); conf={'mode':'range','date_from':'2026-08-22','date_to':'2026-08-28'}
    first=client.trigger(conf); second=client.trigger(conf)
    a=client.wait(first['dag_run_id']); b=client.wait(second['dag_run_id'])
    assert a['state']==b['state']=='success'
    assert datetime.fromisoformat(a['end_date'])<=datetime.fromisoformat(b['start_date'])
    print('M3_SERIALIZED',json.dumps({'first':a['dag_run_id'],'second':b['dag_run_id'],'passed':True}),flush=True)


def test_02_scheduler_really_triggers(cfg):
    c=Client(); deadline=time.monotonic()+240; result=None
    c.call('/api/v2/dags/libseat_schedule_probe','PATCH',{'is_paused':False})
    while time.monotonic()<deadline:
        runs=c.call('/api/v2/dags/libseat_schedule_probe/dagRuns')['dag_runs']
        if runs:
            result=c.wait(runs[0]['dag_run_id'],dag='libseat_schedule_probe')
            break
        time.sleep(2)
    assert result and result['state']=='success'
    assert result['run_type']=='scheduled'
    print('M3_SCHEDULE',json.dumps({'run_id':result['dag_run_id'],'run_type':result['run_type'],'state':result['state']}),flush=True)
    c.call('/api/v2/dags/libseat_schedule_probe','PATCH',{'is_paused':True})


def test_04_commit_then_process_exit_recovers_without_republishing(cfg):
    key=run({'mode':'daily','business_date':'2026-11-21','test_exit_after_publish':True})
    assert scalar(cfg,"select count(distinct model_run_id) from meta.orchestration_steps where workflow_id=%s and phase='model'",(key,))==1
    assert scalar(cfg,"select count(*) from meta.orchestration_steps where workflow_id=%s and phase='model' and status='ABORTED'",(key,))==1
    assert scalar(cfg,"select count(*) from meta.orchestration_steps where workflow_id=%s and phase='model' and status='SUCCEEDED'",(key,))==1


def test_05_input_advancement_guard_and_reader_privileges(cfg):
    from ingestion.schema import initialize as initialize_m1
    from modeling.schema import initialize as initialize_m2
    from orchestration.schema import initialize as initialize_m3
    assert initialize_m1(IngestConfig.from_env())['migration']==1
    assert initialize_m2(cfg)['migration']==2
    assert initialize_m3(cfg)['migration']==3
    workflow=Workflow(); key='test-handoff-'+uuid4().hex
    payload=dict(workflow_id=key,attempt=1,interval_end='2026-11-22T03:30:00+08:00',conf={'mode':'daily'})
    workflow.execute('extract',payload); workflow.execute('reconcile',payload)
    IngestRunner(IngestConfig.from_env()).run(mode='incremental')
    before=snapshot(cfg)
    with pytest.raises(ValueError,match='ODS input changed'): workflow.execute('model',payload)
    with pytest.raises(RuntimeError): workflow.execute('finish',payload)
    assert snapshot(cfg)==before
    # A missing coordinator run is recovered only after checking the actual Airflow API.
    orphan='libseat_offline_daily:manual__missing_'+uuid4().hex
    with workflow.connection() as c:
        c.execute("insert into meta.orchestration_runs(workflow_id,source_id,mode,status) values(%s,%s,'all','RUNNING')",(orphan,cfg.source_id))
    assert workflow.recover(Client())['recovered_workflows']>=1
    assert scalar(cfg,'select status from meta.orchestration_runs where workflow_id=%s',(orphan,))=='ABORTED'
    endpoint=dict(cfg.target,user=os.environ['ANALYTICS_USER'],password=os.environ['ANALYTICS_PASSWORD'])
    with connect(endpoint) as c:
        for query in ('select * from ods.users','select * from dim.user_profile','delete from ads.library_dashboard','select * from meta.orchestration_steps'):
            with pytest.raises((psycopg.errors.InsufficientPrivilege,psycopg.errors.ReadOnlySqlTransaction)):
                c.execute(query)


def test_06_real_business_api_and_analytics(cfg):
    from ingestion.api_probe import account,main as source_probe
    source_probe()
    assert scalar(cfg,"select count(*) from meta.dirty_dates where business_date='2026-11-21'")==1
    user=account(); me=api('/users/me',user)['data']
    ingestion=IngestConfig.from_env()
    empty_library=uuid4()
    with source_admin(ingestion) as c:
        c.execute("update users set role='ADMIN' where user_id=%s",(me['id'],))
        c.execute("insert into libraries(library_id,name) values(%s,'M3 empty library')",(empty_library,))
    day=(datetime.now(ZoneInfo('Asia/Shanghai'))+timedelta(days=1)).date().isoformat()
    run({'mode':'daily','business_date':day})
    assert api('/admin/analytics/filters')['code']=='A0100'
    student=account()
    assert api('/admin/analytics/filters',student)['code']=='A0301'
    result=api('/admin/analytics/dashboard?dateFrom=2026-08-22&dateTo=2026-11-21',user)
    assert result['code']=='00000',result
    dashboard=result['data']; assert dashboard['coverage']=='PARTIAL'
    assert '2026-11-20' in dashboard['missingDates']
    with connect(cfg.target) as c:
        counts=c.execute("select sum(root_reservation_count),sum(usage_seconds),sum(checked_root_count),sum(no_show_root_count) from ads.library_dashboard where business_date between '2026-08-22' and '2026-11-21'").fetchone()
    s=dashboard['summary']
    assert (s['rootReservationCount'],s['usageSeconds'])==(int(counts[0]),int(counts[1]))
    assert s['usageSeconds']==sum(h['usageSeconds'] or 0 for h in dashboard['hours'])
    assert abs(Decimal(str(s['checkinRate']))-Decimal(counts[2])/Decimal(counts[2]+counts[3]))<Decimal('1e-8')
    assert api('/admin/analytics/dashboard?dateFrom=2026-11-22&dateTo=2026-01-01',user)['code']=='A0400'
    assert api('/admin/analytics/dashboard?dateFrom=2026-11-22&dateTo=2026-11-22&area=UNKNOWN',user)['code']=='A0400'
    assert api('/admin/analytics/dashboard?dateFrom=2026-11-22&dateTo=2026-11-22&libraryId=invalid',user)['code']=='A0402'
    none=api('/admin/analytics/dashboard?dateFrom=2030-01-01&dateTo=2030-01-01',user)['data']
    assert none['coverage']=='NONE' and none['summary'] is None
    assert len(none['hours'])==24 and all(h['usageSeconds'] is None for h in none['hours'])
    future=api('/admin/analytics/dashboard?dateFrom='+day+'&dateTo='+day,user)['data']
    assert future['summary']['usageSeconds']==0
    assert future['summary']['checkinRate'] is None
    assert future['summary']['waitlistConversionRate']==1
    options=api('/admin/analytics/filters',user)['data']
    assert str(empty_library) in {l['id'] for l in options['libraries']}
    empty=api('/admin/analytics/dashboard?dateFrom='+day+'&dateTo='+day+'&libraryId='+str(empty_library),user)['data']
    assert empty['summary']['rootReservationCount']==0 and empty['summary']['checkinRate'] is None
    assert all(h['usageSeconds']==0 for h in empty['hours'])
    library=options['libraries'][0]['id']
    filtered=api('/admin/analytics/dashboard?dateFrom=2026-08-22&dateTo=2026-11-21&libraryId='+library+'&floor=1&area=QUIET',user)['data']
    assert filtered['summary']['usageSeconds']==sum(h['usageSeconds'] or 0 for h in filtered['hours'])
    # Poll the real multi-query endpoint while a changed historical partition is published.
    with source_admin(ingestion) as c:
        c.execute("update reservations set completed_at=completed_at-interval '1 minute' where reservation_id=%s",(uid('reservation/89'),))
    client=Client(); created=client.trigger({'mode':'daily','business_date':'2026-11-21'})
    deadline=time.monotonic()+240; observed=set(); samples=0
    while time.monotonic()<deadline:
        view=api('/admin/analytics/dashboard?dateFrom=2026-08-22&dateTo=2026-11-21',user)['data']
        total=view['summary']['usageSeconds']; observed.add(total); samples+=1
        assert total==sum(h['usageSeconds'] or 0 for h in view['hours'])
        assert total==sum(d.get('usageSeconds',0) for d in view['daily'])
        state=client.call('/api/v2/dags/libseat_offline_daily/dagRuns/'+created['dag_run_id'])['state']
        if state in ('success','failed'):
            assert client.wait(created['dag_run_id'])['state']=='success'
            final=api('/admin/analytics/dashboard?dateFrom=2026-08-22&dateTo=2026-11-21',user)['data']
            observed.add(final['summary']['usageSeconds'])
            assert final['summary']['usageSeconds']==sum(h['usageSeconds'] or 0 for h in final['hours'])
            break
        time.sleep(.5)
    else:
        raise TimeoutError('Concurrent publication did not finish')
    assert observed=={s['usageSeconds'],s['usageSeconds']-60}
    print('M3_READ_SNAPSHOT',json.dumps({'samples':samples,'versions':sorted(observed),'passed':True}),flush=True)
    root=Path(os.environ['M3_VERIFY_ROOT'])
    (root/'browser-auth.json').write_text(json.dumps({'adminToken':user,'studentToken':student,'futureDate':day}),encoding='utf-8')
    (root/'api-result.json').write_text(json.dumps(dashboard),encoding='utf-8')
    print('M3_API',json.dumps({'passed':True,'roots':s['rootReservationCount'],'seconds':s['usageSeconds'],'coverage':dashboard['coverage']}),flush=True)


def test_07_retries_preserve_published_data_and_report_failure(cfg):
    before=snapshot(cfg)
    key=run({'mode':'daily','business_date':'2026-11-21','test_fail_phase':'model'},success=False)
    assert snapshot(cfg)==before
    assert scalar(cfg,"select count(*) from meta.orchestration_steps where workflow_id=%s and phase='model' and status='FAILED'",(key,))==3
    assert scalar(cfg,'select status from meta.orchestration_runs where workflow_id=%s',(key,))=='FAILED'
    assert scalar(cfg,'select error_phase from meta.orchestration_runs where workflow_id=%s',(key,))=='model'
    token=json.loads((Path(os.environ['M3_VERIFY_ROOT'])/'browser-auth.json').read_text())['adminToken']
    result=api('/admin/analytics/dashboard?dateFrom=2026-08-22&dateTo=2026-11-21',token)['data']
    assert result['recentRuns'][0]['status']=='FAILED'
    assert result['summary']['usageSeconds']==int(scalar(cfg,"select sum(usage_seconds) from ads.library_dashboard where business_date between '2026-08-22' and '2026-11-21'"))
