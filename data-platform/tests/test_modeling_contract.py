from datetime import datetime
import pytest

from ingestion.contract import digest
from ingestion.schema import migration, validate_versions
from modeling.registry import MODELS
from modeling.runner import aware
from modeling.schema import migration as m2_migration


def test_v1_checksum_preserved_and_v2_is_append_only():
    assert digest(migration().encode()) == 'a3fc241b4522558e36c1d39bccff356ed55460418d72096d92d39f703084f7dc'
    validate_versions([(1,digest(migration().encode())),(2,digest(m2_migration().encode()))])
    with pytest.raises(ValueError):
        validate_versions([(1,'changed')])


def test_cutoff_requires_timezone():
    with pytest.raises(ValueError):
        aware('2026-11-19T10:00:00')
    assert aware('2026-11-19T10:00:00+08:00').hour == 2


def test_no_serving_model_targets_ods_or_m0():
    assert len({m.name for m in MODELS}) == len(MODELS)
    assert all(m.relation.split('.')[0] in {'dim','dwd','dws','ads'} for m in MODELS)
