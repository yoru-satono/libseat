import copy
import json
import pathlib
import tempfile
import unittest

from analyze_online_write_impact import WRITE_OPERATIONS, analyze, identity, intervals, percentile, pressure


def stat(start, ticks):
    values = ['0'] * 20
    values[11], values[19] = str(ticks), str(start)
    return '12 (worker name) ' + ' '.join(values)


class WriteImpactAnalysis(unittest.TestCase):
    def test_process_identity_rejects_pid_reuse_during_capture(self):
        row = {'hostProcesses': {'12': stat(1, 10)}, 'hostProcessIdentity': {
            '12': {'executable': '/usr/bin/worker', 'cgroup': '0::/fixture', 'statAfterIdentity': stat(1, 11)}}}
        self.assertEqual(identity(row, '12'), {'executable': '/usr/bin/worker', 'cgroup': '0::/fixture'})
        row['hostProcessIdentity']['12']['statAfterIdentity'] = stat(2, 11)
        self.assertIsNone(identity(row, '12'))
        self.assertIsNone(identity(row, '20'))

    def rows(self):
        a = {'phase': 'mixed@4:sample', 'nanoTime': 0, 'at': 'a', 'jvmPid': 12, 'clockTicks': 100,
             'host/stat': 'cpu 100 0 0 100 0 0 0 0\ncpu0 50 0 0 50 0 0 0 0\ncpu1 50 0 0 50 0 0 0 0',
             'cgroup/cpu.stat': 'usage_usec 1000000', 'processes': {'12': {'stat': stat(1, 10)}},
             'samplerMs': 10, 'host/meminfo': 'MemAvailable: 1048576 kB', 'host/vmstat': 'pswpin 0\npswpout 0',
             'host/pressure/cpu': 'some avg10=0 total=0', 'host/pressure/io': 'some avg10=0 total=0',
             'host/pressure/memory': 'some avg10=0 total=0'}
        b = copy.deepcopy(a)
        b.update(nanoTime=10**9, at='b')
        b['host/stat'] = a['host/stat'].replace('cpu 100 0 0 100', 'cpu 200 0 0 200')
        b['cgroup/cpu.stat'] = 'usage_usec 1500000'
        b['processes']['12']['stat'] = stat(1, 20)
        return a, b

    def test_cpu_residual_units_and_unknown_details(self):
        row = intervals(self.rows())[0]
        self.assertAlmostEqual(row['hostCores'], 1)
        self.assertAlmostEqual(row['pgCores'], .5)
        self.assertAlmostEqual(row['residualCores'], .4)
        self.assertIsNone(row['gcTimeMs'])
        self.assertIsNone(row['blockedSessions'])
        self.assertEqual(row['memAvailableGiB'], 1)

    def test_resets_restarts_and_missing_memory_stay_unknown(self):
        a, b = self.rows()
        b['cgroup/cpu.stat'] = 'usage_usec 1'
        b['processes']['12']['stat'] = stat(2, 100)
        b['host/meminfo'] = 'UNAVAILABLE:Denied'
        row = intervals([a, b])[0]
        self.assertIsNone(row['pgCores'])
        self.assertIsNone(row['residualCores'])
        self.assertIsNone(row['memAvailableGiB'])

    def test_no_delta_across_phases_and_nonpositive_time(self):
        a, b = self.rows()
        b['phase'] = 'other'
        self.assertEqual(intervals([a, b]), [])
        b['phase'], b['nanoTime'] = a['phase'], 0
        self.assertEqual(intervals([a, b]), [])

    def test_process_reuse_gc_reset_and_wait_scope(self):
        a, b = self.rows()
        a['hostProcesses'] = {'12': stat(1, 10), '20': stat(1, 10), '30': stat(1, 10)}
        b['hostProcesses'] = {'12': stat(1, 20), '20': stat(2, 100), '30': stat(1, 40)}
        a['gc'], b['gc'] = [{'name': 'gc', 'timeMs': 5}], [{'name': 'gc', 'timeMs': 1}]
        b['activity'] = [
            {'usename': 'online_test_reader', 'state': 'active', 'wait_event_type': None, 'wait_event': None, 'blockers': 0},
            {'usename': 'writer', 'state': 'active', 'wait_event_type': 'Lock', 'wait_event': 'transactionid', 'blockers': 1}]
        row = intervals([a, b])[0]
        self.assertEqual(row['externalProcessesCores'], {'30:1:worker name': .3})
        self.assertIsNone(row['gcTimeMs'])
        self.assertEqual(row['blockedSessions'], 1)
        self.assertEqual(row['waits'], {'reader:CPU_OR_RUNNABLE:NONE': 1, 'writer:Lock:transactionid': 1})

    def test_counter_and_percentile_conventions(self):
        self.assertEqual(percentile(list(range(1, 101))), 95)
        self.assertIsNone(percentile([]))
        self.assertEqual(pressure('some avg10=0 total=123\nfull avg10=0 total=456'), 123)
        self.assertIsNone(pressure('UNAVAILABLE:Denied'))

    def test_write_events_match_http_counts_without_including_analysis(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = pathlib.Path(temporary)
            (directory / 'resources.jsonl').write_text('\n'.join(json.dumps(r) for r in self.rows()))
            report = {'protocol': {'sampleSeconds': 30}}
            markers, events = [], []
            markers.append({'phase': 'analysis@4:sample', 'nanoTime': 0})
            for label in ['writes', 'mixed@4', 'mixed@8']:
                markers.append({'phase': label + ':sample', 'nanoTime': 0})
                report[label] = {op: {'attempts': 1, 'errors': 0, 'successful': {'p95Ms': 1}} for op in WRITE_OPERATIONS}
                events.extend({'phase': label + ':sample', 'operation': op, 'startNano': 0, 'endNano': 1000000, 'millis': 1, 'success': True} for op in WRITE_OPERATIONS)
            report['mixed@4']['annualDAY'] = {'attempts': 24, 'errors': 0, 'successful': {'p95Ms': 500}}
            (directory / 'phase-markers.json').write_text(json.dumps(markers))
            (directory / 'result.json').write_text(json.dumps(report))
            path = directory / 'write-events.jsonl'
            path.write_text('\n'.join(json.dumps(e) for e in events))
            self.assertTrue(analyze(directory)['writeCountersAndP95Matched'])
            path.write_text('\n'.join(json.dumps(e) for e in events[1:]))
            with self.assertRaises(AssertionError):
                analyze(directory)


if __name__ == '__main__':
    unittest.main()
