"""Correlate diagnostic resources and timestamped writes, without changing acceptance."""
import collections
import json
import math
import pathlib
import statistics
import sys

from analyze_online_resources import cpu, delta, kv, process_delta, process_ticks

WRITE_OPERATIONS = {'create', 'cancel', 'checkin', 'checkout', 'renew', 'checkoutRenewalRoot',
                    'joinWaitlist', 'releaseAndNotify', 'waitlistConfirm', 'reservationMatch'}

def identity(row, pid):
    """Reject identities whose PID was reused during the multi-file snapshot."""
    details = row.get('hostProcessIdentity', {}).get(pid)
    if not details:
        return None
    before = process_ticks(row.get('hostProcesses', {}).get(pid, 'UNAVAILABLE:Missing'))
    after = process_ticks(details.get('statAfterIdentity', 'UNAVAILABLE:Missing'))
    return {k: details[k] for k in ['executable', 'cgroup']} if before and after and before[0] == after[0] else None


def percentile(values, fraction=.95):
    return sorted(values)[max(0, math.ceil(len(values) * fraction) - 1)] if values else None


def pressure(text, kind='some'):
    for line in text.splitlines():
        if line.startswith(kind + ' '):
            return int(line.split('total=')[-1])
    return None


def intervals(rows):
    result = []
    for a, b in zip(rows, rows[1:]):
        if a['phase'] != b['phase']:
            continue
        seconds = (b['nanoTime'] - a['nanoTime']) / 1e9
        if seconds <= 0:
            continue
        ca, cb = cpu(a['host/stat']), cpu(b['host/stat'])
        diffs = [delta(x, y) for x, y in zip(ca['cpu'], cb['cpu'])]
        if None in diffs or not sum(diffs):
            continue
        cores = len(cb) - 1
        busy = (sum(diffs) - diffs[3] - diffs[4]) / sum(diffs) * cores
        pa, pb = kv(a['cgroup/cpu.stat']), kv(b['cgroup/cpu.stat'])
        pg = delta(pa.get('usage_usec'), pb.get('usage_usec'))
        jvm = process_delta(a['processes'][str(a['jvmPid'])]['stat'], b['processes'][str(b['jvmPid'])]['stat']) if a['jvmPid'] == b['jvmPid'] else None
        row = {'phase': b['phase'], 'at': b['at'], 'nanoTime': b['nanoTime'], 'hostCores': busy,
               'residualCores': busy - pg / seconds / 1e6 - jvm / seconds / b['clockTicks'] if pg is not None and jvm is not None else None,
               'pgCores': pg / seconds / 1e6 if pg is not None else None,
               'samplerMs': b['samplerMs'], 'hostProcessSamplerMs': b.get('hostProcessSamplerMs')}
        available = kv(b['host/meminfo']).get('MemAvailable')
        row['memAvailableGiB'] = available / 1024**2 if available is not None else None
        for name in ['cpu', 'io', 'memory']:
            amount = delta(pressure(a['host/pressure/' + name]), pressure(b['host/pressure/' + name]))
            row[name + 'PressurePct'] = amount / seconds / 10000 if amount is not None else None
        vm_a, vm_b = kv(a['host/vmstat']), kv(b['host/vmstat'])
        for name in ['pswpin', 'pswpout']:
            amount = delta(vm_a.get(name), vm_b.get(name))
            row[name + 'PagesPerSecond'] = amount / seconds if amount is not None else None
        top, identities = {}, {}
        for pid, stat in b.get('hostProcesses', {}).items():
            old = a.get('hostProcesses', {}).get(pid)
            if not old or pid in b['processes'] or pid in a['processes']:
                continue
            ticks = process_delta(old, stat)
            if ticks is not None and ticks > 0:
                start, _ = process_ticks(stat)
                name = stat[stat.find('(') + 1:stat.rfind(')')]
                key = f'{pid}:{start}:{name}'
                top[key] = ticks / seconds / b['clockTicks']
                details = identity(b, pid)
                if details:
                    identities[key] = details
        row['externalProcessesCores'] = top
        row['externalProcessIdentity'] = identities
        row['waits'] = dict(collections.Counter(
            ('reader' if x.get('usename') == 'online_test_reader' else 'writer' if 'usename' in x else 'reader') + ':' +
            (x.get('wait_event_type') or 'CPU_OR_RUNNABLE') + ':' + (x.get('wait_event') or 'NONE')
            for x in b.get('activity', []) if x['state'] == 'active'))
        row['blockedSessions'] = sum(x['blockers'] > 0 for x in b['activity']) if 'activity' in b and all('blockers' in x for x in b['activity']) else None
        gc_a = {x['name']: x['timeMs'] for x in a.get('gc', [])}
        gc_b = {x['name']: x['timeMs'] for x in b.get('gc', [])}
        gc_deltas = [delta(gc_a.get(name), value) if value >= 0 and gc_a.get(name, -1) >= 0 else None for name, value in gc_b.items()]
        row['gcTimeMs'] = sum(gc_deltas) if gc_deltas and gc_a.keys() == gc_b.keys() and None not in gc_deltas else None
        result.append(row)
    return result


def summarize(data):
    result = {}
    for phase in sorted({r['phase'] for r in data}):
        values = [r for r in data if r['phase'] == phase]
        metrics = {}
        for name in values[0]:
            numbers = [r[name] for r in values if isinstance(r.get(name), (int, float))]
            if numbers and name != 'nanoTime':
                metrics[name] = {'mean': statistics.mean(numbers), 'p95': percentile(numbers), 'max': max(numbers), 'valid': len(numbers)}
        top = sum((collections.Counter(r['externalProcessesCores']) for r in values), collections.Counter())
        identities = {}
        for key, _ in top.most_common(10):
            identities[key] = [json.loads(text) for text in sorted({json.dumps(r['externalProcessIdentity'][key], sort_keys=True) for r in values if key in r['externalProcessIdentity']})]
        result[phase] = {'intervals': len(values), 'metrics': metrics,
                         'activeWaitSamples': dict(sum((collections.Counter(r['waits']) for r in values), collections.Counter())),
                         'topVisibleExternalProcessIdentity': identities,
                         'topVisibleExternalProcessesMeanCores': {k: v / len(values) for k, v in top.most_common(10)}}
    return result


def analyze(directory):
    directory = pathlib.Path(directory)
    raw = [json.loads(s) for s in (directory / 'resources.jsonl').read_text().splitlines()]
    data = intervals(raw)
    result = {'resourcePhases': summarize(data), 'limitations': [
        'Residual CPU is host busy minus measured PostgreSQL cgroup and test JVM, not exact process ownership.',
        'One-second database snapshots can miss brief waits; absent samples do not exclude all contention.',
        'Visible external process counters miss short-lived/inaccessible processes; no command lines collected.',
        'Short diagnostic results do not replace the original full-profile failure or establish capacity acceptance.']}
    events_path = directory / 'write-events.jsonl'
    if not events_path.exists():
        result['writeTimelineAvailable'] = False
        return result
    events = [json.loads(s) for s in events_path.read_text().splitlines()]
    measured = json.loads((directory / 'result.json').read_text())
    markers = json.loads((directory / 'phase-markers.json').read_text())
    labels = [m['phase'][:-7] for m in markers if m['phase'].endswith(':sample') and (m['phase'] == 'writes:sample' or m['phase'].startswith('mixed@'))]
    assert labels and len(labels) == len(set(labels))
    assert all(e['phase'] in [label + ':sample' for label in labels] and e['endNano'] >= e['startNano'] and
               e['millis'] == (e['endNano'] - e['startNano']) / 1e6 for e in events)
    windows = []
    for label in labels:
        phase = label + ':sample'
        selected = [e for e in events if e['phase'] == phase]
        assert {e['operation'] for e in selected} == WRITE_OPERATIONS
        for op in {e['operation'] for e in selected}:
            batch = [e for e in selected if e['operation'] == op]
            report = measured[label][op]
            assert len(batch) == report['attempts']
            assert sum(not e['success'] for e in batch) == report['errors']
            assert percentile([e['millis'] for e in batch if e['success']]) == report['successful']['p95Ms']
        start = next(m['nanoTime'] for m in markers if m['phase'] == phase)
        for offset in range(0, measured['protocol']['sampleSeconds'], 30):
            lower, upper = start + offset * 10**9, start + (offset + 30) * 10**9
            rs = [r for r in data if r['phase'] == phase and lower <= r['nanoTime'] < upper]
            es = [e for e in selected if lower <= e['startNano'] < upper]
            resource_summary = summarize(rs).get(phase, {})
            windows.append({'phase': phase, 'offsetSeconds': offset, 'writes': len(es),
                            'resourceMetrics': resource_summary.get('metrics', {}),
                            'topVisibleExternalProcessesMeanCores': resource_summary.get('topVisibleExternalProcessesMeanCores', {}),
                            'topVisibleExternalProcessIdentity': resource_summary.get('topVisibleExternalProcessIdentity', {}),
                            'writeP95Ms': {op: percentile([e['millis'] for e in es if e['operation'] == op and e['success']]) for op in sorted({e['operation'] for e in es})}})
    result.update(writeTimelineAvailable=True, writeEventCount=len(events), writeCountersAndP95Matched=True, windows=windows)
    return result


if __name__ == '__main__':
    print(json.dumps(analyze(sys.argv[1]), indent=2))
