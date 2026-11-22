"""Daily / range / bootstrap use one serialized DAG and the same production runners."""
from datetime import timedelta
import json
import os
import subprocess

import pendulum
from airflow.sdk import DAG,task,get_current_context
from airflow.timetables.interval import CronDataIntervalTimetable


def invoke(phase):
    ctx=get_current_context()
    end=ctx.get('data_interval_end') or ctx['dag_run'].logical_date or pendulum.now('UTC')
    payload=dict(workflow_id=ctx['dag'].dag_id+':'+ctx['run_id'],attempt=ctx['ti'].try_number,
                 interval_end=end.isoformat(),conf=ctx['dag_run'].conf or {})
    result=subprocess.run([os.environ['LIBSEAT_PYTHON'],'-m','orchestration',phase],
                          input=json.dumps(payload),text=True,capture_output=True,cwd='/opt/libseat',timeout=600)
    if result.returncode:
        # Only controlled phase/type summaries leave the data tool process.
        raise RuntimeError(result.stderr.strip()[-500:] or 'Data tool failed')
    return json.loads(result.stdout)


def create_dag(dag_id='libseat_offline_daily',schedule='30 3 * * *',start_date=None):
    if schedule=='30 3 * * *':
        schedule=CronDataIntervalTimetable(schedule,timezone='Asia/Shanghai')
    with DAG(dag_id,schedule=schedule,start_date=start_date or pendulum.parse(os.environ.get('M3_DAG_START_AT','2026-11-22T00:00:00+08:00')),
             catchup=False,max_active_runs=1,default_args=dict(retries=2,retry_delay=timedelta(minutes=1),
             pool='libseat_serial',execution_timeout=timedelta(minutes=11)),tags=['libseat','offline']) as dag:
        @task
        def extract():
            return invoke('extract')
        @task
        def reconcile():
            return invoke('reconcile')
        @task
        def model():
            return invoke('model')
        @task(trigger_rule='all_done',retries=0)
        def finish():
            return invoke('finish')
        extract() >> reconcile() >> model() >> finish()
    return dag


dag=create_dag()
# The verifier installs a once-only timetable using the identical task factory.
if os.environ.get('M3_TEST_ENABLE')=='1' and os.environ.get('M3_TEST_SCHEDULE_AT'):
    scheduled_probe=create_dag('libseat_schedule_probe','@once',pendulum.parse(os.environ['M3_TEST_SCHEDULE_AT']))
