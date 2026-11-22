from dataclasses import replace
from datetime import date,datetime,timedelta
import os
from uuid import uuid4
from zoneinfo import ZoneInfo

from ingestion.config import Config as IngestConfig,connect
from ingestion.runner import Runner as IngestRunner
from modeling.config import Config as ModelConfig
from modeling.runner import Runner as ModelRunner

ZONE=ZoneInfo('Asia/Shanghai')


def request(conf, interval_end):
    mode=conf.get('mode','daily')
    if mode not in ('daily','range','all'):
        raise ValueError('Unknown workflow mode')
    if mode=='range':
        first=date.fromisoformat(conf['date_from']); last=date.fromisoformat(conf['date_to'])
        if not 0 <= (last-first).days < 366:
            raise ValueError('Range must contain 1..366 days')
    elif mode=='daily':
        end=datetime.fromisoformat(interval_end)
        if end.utcoffset() is None:
            raise ValueError('Interval end must be timezone aware')
        first=last=date.fromisoformat(conf['business_date']) if conf.get('business_date') else end.astimezone(ZONE).date()-timedelta(days=1)
    else:
        first=last=None
    return dict(mode=mode,date_from=str(first) if first else None,date_to=str(last) if last else None)


class Workflow:
    def __init__(self):
        self.model=ModelConfig.from_env()
        target=dict(self.model.target,user=os.environ['M3_TARGET_USER'],password=os.environ['M3_TARGET_PASSWORD'])
        self.control=replace(self.model,target=target)

    def connection(self):
        conn=connect(self.control.target)
        if conn.execute('select source_id from meta.source_binding').fetchone() != (self.control.source_id,):
            conn.close()
            raise ValueError('Source identity mismatch')
        return conn

    def recover(self,client):
        from urllib.parse import quote
        recovered=0
        with self.connection() as conn:
            pending=conn.execute("select workflow_id from meta.orchestration_runs where status='RUNNING'").fetchall()
            for (key,) in pending:
                if ':' not in key:
                    continue
                dag,run=key.split(':',1)
                try:
                    state=client.call('/api/v2/dags/'+quote(dag,safe='')+'/dagRuns/'+quote(run,safe=''))['state']
                except RuntimeError as exc:
                    if 'HTTP 404' not in str(exc):
                        raise
                    state='missing'
                if state not in ('success','failed','missing'):
                    continue
                model=conn.execute("""select m.run_id from meta.orchestration_steps s join meta.model_runs m on m.run_id=s.model_run_id
                    where s.workflow_id=%s and m.status='SUCCEEDED' order by s.attempt desc limit 1""",(key,)).fetchone()
                status='SUCCEEDED' if state=='success' and model else 'ABORTED' if state=='missing' else 'FAILED'
                conn.execute("""update meta.orchestration_runs set status=%s,finished_at=clock_timestamp(),model_run_id=%s,
                    error_phase=case when %s='SUCCEEDED' then null else coalesce(error_phase,'recovery') end,
                    error_type=case when %s='SUCCEEDED' then null else coalesce(error_type,'CoordinatorTerminated') end
                    where workflow_id=%s and status='RUNNING'""",(status,model[0] if model else None,status,status,key))
                conn.execute("update meta.orchestration_steps set status='ABORTED',finished_at=clock_timestamp() where workflow_id=%s and status='RUNNING'",(key,))
                recovered+=1
        return {'recovered_workflows':recovered}

    def execute(self,phase,payload):
        workflow_id=payload['workflow_id']; attempt=int(payload.get('attempt',1))
        params=request(payload.get('conf',{}),payload['interval_end'])
        if phase not in ('extract','reconcile','model','finish'):
            raise ValueError('Unknown phase')
        with self.connection() as conn:
            conn.execute("""insert into meta.orchestration_runs(workflow_id,source_id,mode,date_from,date_to,status)
                values(%s,%s,%s,%s,%s,'RUNNING') on conflict(workflow_id) do nothing""",
                (workflow_id,self.control.source_id,params['mode'],params['date_from'],params['date_to']))
            existing=conn.execute('select mode,date_from::text,date_to::text from meta.orchestration_runs where workflow_id=%s',(workflow_id,)).fetchone()
            if existing != (params['mode'],params['date_from'],params['date_to']):
                raise ValueError('Workflow identity cannot change parameters')
            conn.execute("""update meta.orchestration_steps set status='ABORTED',finished_at=clock_timestamp()
                where workflow_id=%s and phase=%s and attempt<%s and status='RUNNING'""",(workflow_id,phase,attempt))
            conn.execute("""insert into meta.orchestration_steps(workflow_id,phase,attempt,status) values(%s,%s,%s,'RUNNING')
                on conflict(workflow_id,phase,attempt) do update set status='RUNNING',finished_at=null,error_type=null""",(workflow_id,phase,attempt))
        try:
            result=self.perform(phase,workflow_id,attempt,params,payload)
            with self.connection() as conn:
                conn.execute("""update meta.orchestration_steps set status='SUCCEEDED',finished_at=clock_timestamp(),
                    input_run_id=coalesce(%s,input_run_id),model_run_id=coalesce(%s,model_run_id)
                    where workflow_id=%s and phase=%s and attempt=%s""",(result.get('input_run_id'),result.get('model_run_id'),workflow_id,phase,attempt))
            return result
        except Exception as exc:
            with self.connection() as conn:
                conn.execute("""update meta.orchestration_steps set status='FAILED',finished_at=clock_timestamp(),error_type=%s
                    where workflow_id=%s and phase=%s and attempt=%s""",(type(exc).__name__,workflow_id,phase,attempt))
                conn.execute("update meta.orchestration_runs set error_phase=%s,error_type=%s where workflow_id=%s and (%s<>'finish' or error_phase is null)",(phase,type(exc).__name__,workflow_id,phase))
            raise

    def perform(self,phase,key,attempt,params,payload):
        if phase=='extract':
            result=IngestRunner(IngestConfig.from_env()).run(mode='full' if params['mode']=='all' else 'incremental')
            return {'input_run_id':result['run_id']}
        if phase=='reconcile':
            runner=IngestRunner(IngestConfig.from_env())
            result=runner.run('reconcile')
            repaired=False
            if result['differences']:
                runner.run('repair'); repaired=True
                result=runner.run('reconcile')
                if result['differences']:
                    raise RuntimeError('Source changed during repair; retry reconciliation')
            # Capture the verified watermark while excluding concurrent M1/M2 writes.
            with runner.locked() as conn:
                # Reconciliation and this read are separate lock acquisitions; ensure no intervening publication.
                checked=conn.execute('select started_at from meta.pipeline_runs where run_id=%s',(result['run_id'],)).fetchone()[0]
                rows=conn.execute('select distinct run_id from meta.extract_watermarks').fetchall()
                if len(rows)!=1 or conn.execute('select count(*) from meta.extract_watermarks').fetchone()[0]!=6:
                    raise RuntimeError('Inconsistent watermarks')
                input_id=rows[0][0]
                if conn.execute('select finished_at from meta.pipeline_runs where run_id=%s',(input_id,)).fetchone()[0] > checked:
                    raise RuntimeError('ODS advanced during reconciliation handoff')
            with self.connection() as conn:
                conn.execute('update meta.orchestration_runs set input_run_id=%s where workflow_id=%s',(input_id,key))
            return {'input_run_id':str(input_id),'repaired':repaired}
        if phase=='model':
            with self.connection() as conn:
                successful=conn.execute("""select m.run_id from meta.orchestration_steps s join meta.model_runs m on m.run_id=s.model_run_id
                    where s.workflow_id=%s and s.phase='model' and m.status='SUCCEEDED' order by s.attempt desc limit 1""",(key,)).fetchone()
                if successful:
                    return {'model_run_id':str(successful[0]),'recovered':True}
                input_id=conn.execute('select input_run_id from meta.orchestration_runs where workflow_id=%s',(key,)).fetchone()[0]
                if input_id is None:
                    raise ValueError('A verified input is required')
                model_id=uuid4()
                conn.execute('update meta.orchestration_steps set model_run_id=%s where workflow_id=%s and phase=%s and attempt=%s',(model_id,key,phase,attempt))
            def hook(stage,**context):
                if os.environ.get('M3_TEST_ENABLE')=='1' and payload.get('conf',{}).get('test_fail_phase')=='model' and stage=='before_commit':
                    raise RuntimeError('Injected pre-publication failure')
                if os.environ.get('M3_TEST_ENABLE')=='1' and payload.get('conf',{}).get('test_lost_ack') and stage=='after_commit':
                    context['conn'].close()
                    raise RuntimeError('Injected lost commit acknowledgement')
            result=ModelRunner(self.model,hook).build(params['mode'],params['date_from'],params['date_to'],
                business_date=params['date_from'],expected_input_run_id=input_id,run_id=model_id)
            if os.environ.get('M3_TEST_ENABLE')=='1' and payload.get('conf',{}).get('test_exit_after_publish') and attempt==1:
                os._exit(17)
            return {'model_run_id':result['run_id'],'input_run_id':str(input_id)}
        with self.connection() as conn:
            successful=conn.execute("""select m.run_id from meta.orchestration_steps s join meta.model_runs m on m.run_id=s.model_run_id
                where s.workflow_id=%s and s.phase='model' and m.status='SUCCEEDED' order by s.attempt desc limit 1""",(key,)).fetchone()
            conn.execute("""update meta.orchestration_runs set status=%s,finished_at=clock_timestamp(),model_run_id=%s,
                error_phase=case when %s then null else error_phase end,error_type=case when %s then null else error_type end where workflow_id=%s""",
                ('SUCCEEDED' if successful else 'FAILED',successful[0] if successful else None,bool(successful),bool(successful),key))
        if not successful:
            raise RuntimeError('Workflow did not publish')
        return {'status':'SUCCEEDED','model_run_id':str(successful[0])}
