from datetime import datetime, timezone, timedelta
from uuid import UUID

import pytest

from ingestion.archive import safe_file
from ingestion.config import Config
from ingestion.contract import TABLES, canonical, digest


def test_canonical_types_and_equivalent_timezones():
    instant = datetime(2026, 11, 19, 10, 0, 30, tzinfo=timezone(timedelta(hours=8)))
    first = canonical({"at": instant, "id": UUID(int=1), "flag": True, "empty": None})
    second = canonical({"empty": None, "flag": True, "id": UUID(int=1), "at": instant.astimezone(timezone.utc)})
    assert first == second
    assert b"02:00:30.000000+00:00" in first
    assert digest(first) == digest(second)


def test_naive_datetimes_rejected():
    with pytest.raises(ValueError, match="Naive"):
        canonical({"at": datetime(2026, 11, 19)})


def test_archive_root_escape_and_root_directory(tmp_path):
    root = tmp_path / "raw"
    root.mkdir()
    with pytest.raises(ValueError, match="escapes"):
        safe_file(root, root / "../outside.jsonl.gz")
    with pytest.raises(ValueError):
        safe_file(root, root)


def test_whitelist_matches_m0_and_excludes_sensitive_fields():
    source_columns = {c for t in TABLES for c in t.columns}
    assert len(TABLES) == 6
    assert not source_columns.intersection({"password_hash", "email", "phone", "real_name", "qr_token", "cancel_reason", "token"})
    assert "updated_at" not in next(t for t in TABLES if t.name == "waitlists").columns


def test_config_has_no_database_fallback(monkeypatch, tmp_path):
    example = Config("safe", {"password": "fixture-secret"}, {"password": "fixture-secret"}, tmp_path)
    assert "fixture-secret" not in repr(example)
    monkeypatch.delenv("M1_SOURCE_ID", raising=False)
    with pytest.raises(ValueError):
        Config.from_env()


def test_migration_checksum_is_stable():
    from ingestion.schema import migration
    assert digest(migration().encode()) == digest(migration().encode())
    assert "create table ods.reservations" in migration()
