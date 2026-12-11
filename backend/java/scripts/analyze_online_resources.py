"""Summarize raw diagnostic counters; unavailable/reset/restarted samples stay unknown."""
import collections,json,pathlib,sys

def delta(a,b):
    if a is None or b is None or b<a:return None
    return b-a

def cpu(text):
    return {s.split()[0]:list(map(int,s.split()[1:9])) for s in text.splitlines() if s.startswith('cpu')}

def process_ticks(text):
    if text.startswith('UNAVAILABLE:'):return None
    s=text[text.rfind(')')+2:].split()
    return int(s[19]),int(s[11])+int(s[12])

def process_delta(a,b):
    x,y=process_ticks(a),process_ticks(b)
    return delta(x[1],y[1]) if x and y and x[0]==y[0] else None

def kv(text):
    out={}
    for s in text.splitlines():
        x=s.replace(':','').split()
        if len(x)>1 and x[1].isdigit():out[x[0]]=int(x[1])
    return out

def missing(value,prefix=''):
    if isinstance(value,str):return collections.Counter({prefix:1}) if value.startswith('UNAVAILABLE:') else collections.Counter()
    if isinstance(value,dict):return sum((missing(v,prefix+'/'+('*' if str(k).isdigit() else str(k))) for k,v in value.items()),collections.Counter())
    if isinstance(value,list):return sum((missing(v,prefix+'/*') for v in value),collections.Counter())
    return collections.Counter()

def summarize(path):
    rows=[json.loads(s) for s in pathlib.Path(path).read_text().splitlines()];phases=collections.defaultdict(list)
    for a,b in zip(rows,rows[1:]):
        if a['phase']!=b['phase']:continue
        seconds=(b['nanoTime']-a['nanoTime'])/1e9
        if seconds<=0:continue
        values={'seconds':seconds,'samplerMs':b['samplerMs']};ca,cb=cpu(a['host/stat']),cpu(b['host/stat']);cores=[]
        for name,items in cb.items():
            if name not in ca:continue
            d=[delta(x,y) for x,y in zip(ca[name],items)]
            if None in d or sum(d)==0:continue
            busy=100*(sum(d)-d[3]-d[4])/sum(d)
            if name=='cpu':values.update(hostCpuPct=busy,iowaitPct=100*d[4]/sum(d),stealPct=100*d[7]/sum(d))
            else:cores.append(busy)
        if cores:values['busiestCorePct']=max(cores)
        mem=kv(b['host/meminfo']);values['memAvailableKiB']=mem.get('MemAvailable')
        values['jvmRssKiB']=kv(b['processes'].get(str(b['jvmPid']),{}).get('status','')).get('VmRSS')
        mem=b.get('cgroup/memory.current','');values['postgresMemoryBytes']=int(mem.strip()) if mem.strip().isdigit() else None
        va,vb=kv(a['host/vmstat']),kv(b['host/vmstat'])
        for name in ['pswpin','pswpout']:values[name]=delta(va.get(name),vb.get(name))
        for name,pids in [('jvm',[str(b['jvmPid'])]),('postgres',[p for p in b['processes'] if p!=str(b['jvmPid'])])]:
            ticks=[]
            for pid in pids:
                if pid not in a['processes']:ticks.append(None);continue
                ticks.append(process_delta(a['processes'][pid]['stat'],b['processes'][pid]['stat']))
            if name=='postgres' and set(a['processes'])!=set(b['processes']):ticks.append(None)
            values[name+'CorePct']=sum(ticks)/b['clockTicks']/seconds*100 if ticks and None not in ticks else None
        xa,xb=kv(a.get('cgroup/cpu.stat','')),kv(b.get('cgroup/cpu.stat',''))
        usage=delta(xa.get('usage_usec'),xb.get('usage_usec'));values['postgresCgroupCorePct']=usage/seconds/10000 if usage is not None else None
        values['throttledUsec']=delta(xa.get('throttled_usec'),xb.get('throttled_usec'))
        waits=collections.Counter((x.get('wait_event_type') or 'CPU_OR_RUNNABLE')+':'+(x.get('wait_event') or 'NONE') for x in b.get('activity',[]) if x['state']=='active')
        values['activeWaits']=dict(waits)
        for key in ['temp_bytes','temp_files','blk_read_time','blk_write_time']:
            x,y=a.get('database',[]),b.get('database',[])
            values[key]=delta(x[0].get(key),y[0].get(key)) if x and y and x[0]['stats_reset']==y[0]['stats_reset'] else None
        phases[b['phase']].append(values)
    result={}
    for phase,data in phases.items():
        fields={k for row in data for k,v in row.items() if isinstance(v,(int,float))}
        result[phase]={'samples':len(data),'metrics':{k:{'mean':sum(v)/len(v),'min':min(v),'max':max(v),'valid':len(v)} for k in fields if (v:=[r[k] for r in data if isinstance(r.get(k),(int,float))])},'waits':dict(sum((collections.Counter(x['activeWaits']) for x in data),collections.Counter()))}
    return {'cpuConvention':'process 100%=one logical CPU; host percentage normalized to all cores','phases':result,'missingRawCounters':dict(sum((missing(row) for row in rows),collections.Counter()))}
if __name__=='__main__':
    out=summarize(sys.argv[1]);print(json.dumps(out,indent=2))
