"""Local Airflow API control; credentials are read only from the environment."""
import argparse
from datetime import datetime,timezone
import json
import os
import sys
import time
from urllib.request import Request,urlopen
from urllib.error import HTTPError
from uuid import uuid4


class Client:
    def __init__(self):
        self.url=os.environ.get('M3_AIRFLOW_URL','http://127.0.0.1:18080').rstrip('/')
        self.token=None

    def call(self,path,method='GET',data=None):
        if not self.token and path!='/auth/token':
            self.token=self.call('/auth/token','POST',{'username':'admin','password':os.environ['M3_AIRFLOW_PASSWORD']})['access_token']
        headers={'Content-Type':'application/json'}
        if self.token:
            headers['Authorization']='Bearer '+self.token
        req=Request(self.url+path,data=json.dumps(data).encode() if data is not None else None,headers=headers,method=method)
        try:
            with urlopen(req,timeout=20) as response:
                return json.load(response)
        except HTTPError as exc:
            raise RuntimeError('Airflow API returned HTTP '+str(exc.code)) from None

    def trigger(self,conf,dag='libseat_offline_daily'):
        run_id='manual__libseat_'+uuid4().hex
        return self.call('/api/v2/dags/'+dag+'/dagRuns','POST',{'dag_run_id':run_id,'logical_date':datetime.now(timezone.utc).isoformat(),'conf':conf})

    def wait(self,run_id,dag='libseat_offline_daily',timeout=1800):
        deadline=time.monotonic()+timeout
        while time.monotonic()<deadline:
            result=self.call('/api/v2/dags/'+dag+'/dagRuns/'+run_id)
            if result['state'] in ('success','failed'):
                if result['state']=='success':
                    tasks=self.call('/api/v2/dags/'+dag+'/dagRuns/'+run_id+'/taskInstances')['task_instances']
                    if len(tasks)!=4 or any(t['state']!='success' for t in tasks):
                        raise RuntimeError('Airflow reported success without four successful pipeline tasks')
                return result
            time.sleep(2)
        raise TimeoutError('Airflow run is still pending; inspect its run ID before retrying')


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('command',choices=('trigger','status'))
    parser.add_argument('--date'); parser.add_argument('--from',dest='first'); parser.add_argument('--to',dest='last')
    parser.add_argument('--all',action='store_true'); parser.add_argument('--wait',action='store_true')
    args=parser.parse_args()
    try:
        client=Client()
        if args.command=='status':
            result=client.call('/api/v2/dags/libseat_offline_daily/dagRuns?limit=10&order_by=-run_after')
        else:
            if args.all:
                if args.date or args.first or args.last: raise ValueError('Choose one execution range')
                conf={'mode':'all'}
            elif args.first or args.last:
                if not args.first or not args.last or args.date: raise ValueError('Specify a complete range')
                conf={'mode':'range','date_from':args.first,'date_to':args.last}
            else:
                conf={'mode':'daily'}
                if args.date: conf['business_date']=args.date
            from .workflow import request
            request(conf,datetime.now(timezone.utc).isoformat())
            result=client.trigger(conf)
            print(json.dumps({'dag_run_id':result['dag_run_id'],'state':result['state']}),flush=True)
            if args.wait:
                result=client.wait(result['dag_run_id'])
                print(json.dumps({'dag_run_id':result['dag_run_id'],'state':result['state']}))
                return 0 if result['state']=='success' else 1
            return 0
        print(json.dumps(result))
        return 0
    except Exception as exc:
        print(json.dumps({'error_type':type(exc).__name__,'message':str(exc)}),file=sys.stderr)
        return 1


if __name__=='__main__':
    sys.exit(main())
