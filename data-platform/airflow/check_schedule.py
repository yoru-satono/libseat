"""Deterministic checks executed with the exact Airflow image used by the scheduler."""
from datetime import timedelta
import pendulum
from airflow.timetables.base import DataInterval,TimeRestriction
from airflow.timetables.interval import CronDataIntervalTimetable


def main():
    timetable=CronDataIntervalTimetable('30 3 * * *',timezone='Asia/Shanghai')
    for end in ('2026-01-01T03:30:00+08:00','2026-03-01T03:30:00+08:00','2026-11-22T03:30:00+08:00'):
        expected=pendulum.parse(end)
        previous=DataInterval(start=expected-timedelta(days=2),end=expected-timedelta(days=1))
        result=timetable.next_dagrun_info(last_automated_data_interval=previous,
            restriction=TimeRestriction(earliest=pendulum.datetime(2020,1,1,tz='Asia/Shanghai'),latest=None,catchup=True))
        assert result.run_after==expected
        assert result.data_interval.end.in_timezone('Asia/Shanghai').hour==3
        assert result.data_interval.end.in_timezone('Asia/Shanghai').minute==30
        assert result.data_interval.end.in_timezone('Asia/Shanghai').date()-timedelta(days=1)==expected.date()-timedelta(days=1)
    print('M3_TIMETABLE: 03:30 Shanghai, year/month boundaries PASS')


if __name__=='__main__':
    main()
