from datetime import date
import pytest
from ingestion.config import Config,connection_values
from ingestion.contract import digest
from ingestion.schema import migration as v1,validate_versions
from modeling.schema import migration as v2
from orchestration.schema import migration as v3
from orchestration.workflow import request


@pytest.mark.parametrize('end,expected',[
    ('2026-12-31T19:30:00+00:00','2026-12-31'),
    ('2026-02-28T19:30:00+00:00','2026-02-28'),
    ('2026-11-22T03:30:00+08:00','2026-11-21'),
])
def test_business_day_uses_shanghai_interval_end(end,expected):
    assert request({},end)['date_from']==expected


def test_range_validation_and_append_only_migrations():
    with pytest.raises(ValueError): request({'mode':'range','date_from':'2026-01-02','date_to':'2026-01-01'},'2026-11-22T00:00:00Z')
    with pytest.raises(ValueError): request({},'2026-11-22T00:00:00')
    assert digest(v1().encode())=='a3fc241b4522558e36c1d39bccff356ed55460418d72096d92d39f703084f7dc'
    assert digest(v2().encode())=='af6d2a3a3696c0688b6744b3b67928e92d7525be444067d668ffe8a8abfa46f7'
    validate_versions([(n,digest(m().encode())) for n,m in enumerate((v1,v2,v3),1)])


def test_transport_does_not_change_logical_fingerprint(monkeypatch,tmp_path):
    for prefix,port in [('SOURCE','15433'),('TARGET','15434')]:
        for key,value in dict(HOST='127.0.0.1',PORT=port,DB='example',USER='reader',PASSWORD='test-only').items():
            monkeypatch.setenv('M1_'+prefix+'_'+key,value)
    monkeypatch.setenv('M1_SOURCE_ID','test-config')
    original=Config.from_env()
    monkeypatch.setenv('M1_SOURCE_CONNECT_HOST','host.docker.internal')
    monkeypatch.setenv('M1_SOURCE_CONNECT_PORT','15433')
    changed=Config.from_env()
    assert original.fingerprint==changed.fingerprint
    assert changed.source['host']=='127.0.0.1'
    assert connection_values(changed.source)['host']=='host.docker.internal'
    assert not any(k.startswith('_') for k in connection_values(changed.source))
