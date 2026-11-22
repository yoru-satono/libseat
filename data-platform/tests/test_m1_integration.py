"""Real committed transactions against the verifier's dedicated demo databases."""
from datetime import timedelta
import json
import os
import subprocess
import sys
import time
from uuid import uuid4

import psycopg
import pytest

from ingestion.config import Config, connect
from ingestion.contract import LOCK_KEY, TABLES
from ingestion.demo import source_admin, seed, uid
from ingestion.runner import BusyError, Runner

pytestmark = pytest.mark.m1_integration


@pytest.fixture(scope="module")
def cfg():
    if os.environ.get("M1_TEST_ENABLE") != "1":
        pytest.skip("Use scripts/verify-m1.ps1 for isolated databases")
    config = Config.from_env()
    if not config.source_id.startswith("libseat-verify-"):
        pytest.fail("Integration tests require the verifier's source identity")
    return config


def scalar(cfg, query, params=(), admin=False):
    with connect(cfg.target, admin=admin) as c:
        return c.execute(query, params).fetchone()[0]


def signature(cfg):
    with connect(cfg.target) as c:
        return [(t.name, c.execute(f"select {t.pk},_row_hash,_last_changed_run_id from ods.{t.name} order by {t.pk}").fetchall()) for t in TABLES]


def watermark(cfg):
    with connect(cfg.target) as c:
        return c.execute("select * from meta.extract_watermarks order by table_name").fetchall()


def test_00_baseline_required_and_permissions(cfg):
    with pytest.raises(ValueError, match="baseline"):
        Runner(cfg).run(mode="incremental")
    with connect(cfg.source) as c:
        assert c.execute("show default_transaction_read_only").fetchone()[0] == "on"
        for query in ("select password_hash from users", "select qr_token from seats", "select token from email_tokens", "create table public.forbidden(id int)", "create temp table forbidden_temp(id int)", "update users set department='forbidden'"):
            with pytest.raises(psycopg.Error):
                c.execute(query)
        # Read-only GUC alone is not the permission boundary.
        c.execute("set default_transaction_read_only=off")
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            c.execute("update users set department='forbidden'")


def test_01_full_idempotence_zero_increment_and_archives(cfg):
    first = Runner(cfg).run()
    before = signature(cfg)
    second, third = Runner(cfg).run(), Runner(cfg).run()
    assert before == signature(cfg)
    for result in (second, third):
        assert all(s["inserted"] == s["updated"] == s["deleted"] == 0 for s in result["tables"].values())
    inc = Runner(cfg).run(mode="incremental")
    assert inc["tables"]["reservations"]["extracted"] == 0
    assert Runner(cfg).run("reconcile")["differences"] == 0
    with connect(cfg.target) as c:
        a, b = [c.execute("select manifest from meta.pipeline_runs where run_id=%s", (r["run_id"],)).fetchone()[0] for r in (first, second)]
    assert [f["sha256"] for f in a] == [f["sha256"] for f in b]
    assert a[3]["batches"] >= 2


def test_02_snapshot_does_not_mix_concurrent_commits(cfg):
    reservation_id = uid("reservation/0")
    with source_admin(cfg) as c:
        old = c.execute("select completed_at from reservations where reservation_id=%s", (reservation_id,)).fetchone()[0]
    def hook(stage, **_):
        if stage == "after_snapshot":
            with source_admin(cfg) as c:
                c.execute("update reservations set completed_at=completed_at-interval '5 minutes' where reservation_id=%s", (reservation_id,))
                c.execute("insert into libraries(library_id,name) values (%s,'concurrent')", (uid("concurrent-library"),))
    try:
        Runner(cfg, hook).run()
        assert scalar(cfg, "select completed_at from ods.reservations where reservation_id=%s", (reservation_id,)) == old
        assert scalar(cfg, "select count(*) from ods.libraries where library_id=%s", (uid("concurrent-library"),)) == 0
        Runner(cfg).run(mode="incremental")
        assert scalar(cfg, "select completed_at from ods.reservations where reservation_id=%s", (reservation_id,)) == old-timedelta(minutes=5)
        assert scalar(cfg, "select count(*) from ods.libraries where library_id=%s", (uid("concurrent-library"),)) == 1
    finally:
        with source_admin(cfg) as c:
            c.execute("update reservations set completed_at=%s where reservation_id=%s", (old, reservation_id))
            c.execute("delete from libraries where library_id=%s", (uid("concurrent-library"),))
        Runner(cfg).run("repair")


def test_03_equal_timestamps_multiple_pages_and_waitlist_updates(cfg):
    with source_admin(cfg) as c, c.transaction():
        c.execute("update reservations set completed_at=completed_at-interval '1 minute' where reservation_id in (select reservation_id from reservations order by reservation_id limit 1001)")
        c.execute("update waitlists set status='EXPIRED' where status in ('WAITING','NOTIFIED')")
    result = Runner(cfg).run(mode="incremental")
    assert result["tables"]["reservations"]["updated"] == 1001
    assert result["tables"]["waitlists"]["updated"] >= 2
    assert Runner(cfg).run("reconcile")["differences"] == 0


def test_incremental_lower_bound_is_inclusive(cfg):
    boundary = watermark(cfg)[0][1]-timedelta(hours=48)
    with source_admin(cfg) as c, c.transaction():
        c.execute("set local session_replication_role=replica")
        c.execute("update reservations set completed_at=completed_at-interval '1 second',updated_at=%s where reservation_id=%s", (boundary, uid("reservation/10")))
    Runner(cfg).run(mode="incremental")
    assert scalar(cfg, "select updated_at from ods.reservations where reservation_id=%s", (uid("reservation/10"),)) == boundary


def test_corrupt_archive_blocks_publication(cfg):
    before, w = signature(cfg), watermark(cfg)
    def hook(stage, **context):
        if stage == "after_archive":
            path = context["manifests"][0]["path"]
            with open(path, "ab") as stream:
                stream.write(b"corruption")
    with pytest.raises(ValueError, match="checksum"):
        Runner(cfg, hook).run(mode="incremental")
    assert signature(cfg) == before
    assert watermark(cfg) == w


@pytest.mark.parametrize("fault", ["extraction_batch", "before_archive_finish", "after_staging", "before_commit"])
def test_04_failure_does_not_publish_or_advance(cfg, fault):
    before, w = signature(cfg), watermark(cfg)
    library_id = uid("library/0")
    with source_admin(cfg) as c:
        c.execute("update libraries set name='pending fault test' where library_id=%s", (library_id,))
    def hook(stage, **_):
        if stage == fault:
            if stage == "before_commit":
                assert signature(cfg) == before  # another reader still sees old published rows
            raise RuntimeError("injected "+fault)
    try:
        with pytest.raises(RuntimeError, match="injected"):
            Runner(cfg, hook).run(mode="incremental")
        assert signature(cfg) == before
        assert watermark(cfg) == w
        assert scalar(cfg, "select status from meta.pipeline_runs order by started_at desc limit 1") == "FAILED"
        Runner(cfg).run(mode="incremental")
        assert scalar(cfg, "select name from ods.libraries where library_id=%s", (library_id,)) == "pending fault test"
    finally:
        with source_admin(cfg) as c:
            c.execute("update libraries set name='M1 Library 0' where library_id=%s", (library_id,))
        Runner(cfg).run("repair")


def test_05_reconcile_rehashes_fields_and_repair_uses_fresh_source(cfg):
    library_id = uid("library/0")
    with connect(cfg.target) as c:
        c.execute("update ods.libraries set name='corrupt without updating hash' where library_id=%s", (library_id,))
    result = Runner(cfg).run("reconcile")
    assert result["differences"] == 1
    cli = subprocess.run([sys.executable, "-m", "ingestion", "reconcile"], capture_output=True, text=True)
    assert cli.returncode == 3
    with source_admin(cfg) as c:
        c.execute("update libraries set name='newer than reconciliation' where library_id=%s", (library_id,))
    Runner(cfg).run("repair")
    assert scalar(cfg, "select name from ods.libraries where library_id=%s", (library_id,)) == "newer than reconciliation"
    assert Runner(cfg).run("reconcile")["differences"] == 0


def test_06_deletion_and_old_timestamp_late_commit(cfg):
    reservation_id = uid("reservation/0")
    with source_admin(cfg) as c:
        before = c.execute("select completed_at from reservations where reservation_id=%s", (reservation_id,)).fetchone()[0]
    late = source_admin(cfg)
    try:
        late.execute("begin")
        late.execute("set local session_replication_role=replica")
        late.execute("update reservations set completed_at=completed_at-interval '2 minutes',updated_at=clock_timestamp()-interval '72 hours' where reservation_id=%s", (reservation_id,))
        def hook(stage, **_):
            if stage == "after_snapshot":
                late.execute("commit")
        Runner(cfg, hook).run()
        Runner(cfg).run(mode="incremental")
        assert scalar(cfg, "select completed_at from ods.reservations where reservation_id=%s", (reservation_id,)) == before
        assert Runner(cfg).run("reconcile")["differences"] >= 1
        Runner(cfg).run("repair")
        assert scalar(cfg, "select completed_at from ods.reservations where reservation_id=%s", (reservation_id,)) == before-timedelta(minutes=2)
    finally:
        late.close()
    with source_admin(cfg) as c:
        c.execute("delete from reservations where reservation_id=%s", (uid("reservation/5"),))
    Runner(cfg).run(mode="incremental")
    assert scalar(cfg, "select count(*) from ods.reservations where reservation_id=%s", (uid("reservation/5"),)) == 1
    assert Runner(cfg).run("reconcile")["differences"] >= 1
    Runner(cfg).run("repair")
    assert scalar(cfg, "select count(*) from ods.reservations where reservation_id=%s", (uid("reservation/5"),)) == 0


def test_07_lock_orphan_and_unknown_commit_ack(cfg):
    with connect(cfg.target) as c:
        c.execute("select pg_advisory_lock(%s,%s)", LOCK_KEY)
        with pytest.raises(BusyError):
            Runner(cfg).run()
        cli = subprocess.run([sys.executable, "-m", "ingestion", "run"], capture_output=True, text=True)
        assert cli.returncode == 2
    orphan = uuid4()
    with connect(cfg.target) as c:
        c.execute("insert into meta.pipeline_runs(run_id,source_id,command,mode,status) values (%s,%s,'run','full','RUNNING')", (orphan, cfg.source_id))
    def hook(stage, **context):
        if stage == "after_commit":
            context["target"].close()
            raise psycopg.OperationalError("simulated lost commit acknowledgement")
    result = Runner(cfg, hook).run(mode="incremental")
    assert result["status"] == "SUCCEEDED"
    assert scalar(cfg, "select status from meta.pipeline_runs where run_id=%s", (orphan,)) == "ABORTED"
    assert scalar(cfg, "select status from meta.pipeline_runs where run_id=%s", (result["run_id"],)) == "SUCCEEDED"


def test_08_retention_preserves_running_and_recent_batches(cfg):
    old, running = uuid4(), uuid4()
    for run_id, status in ((old, "FAILED"), (running, "RUNNING")):
        path = cfg.archive_root / cfg.source_id / str(run_id) / "libraries.jsonl.gz"
        path.parent.mkdir(parents=True)
        path.write_bytes(b"retention example")
        with connect(cfg.target) as c:
            c.execute("insert into meta.pipeline_runs(run_id,source_id,command,mode,status,finished_at) values (%s,%s,'run','full',%s,clock_timestamp()-interval '8 days')", (run_id, cfg.source_id, status))
    result = Runner(cfg).prune()
    assert result["removed_files"] == 1
    assert not (cfg.archive_root/cfg.source_id/str(old)/"libraries.jsonl.gz").exists()
    assert (cfg.archive_root/cfg.source_id/str(running)/"libraries.jsonl.gz").exists()


def test_09_migration_and_source_binding_guards(cfg):
    from dataclasses import replace
    from ingestion.schema import initialize
    assert initialize(cfg)["migration"] == 1
    with pytest.raises(ValueError, match="identity"):
        Runner(replace(cfg, source_id="another-source")).run()
    alias_source = {**cfg.target, "host": "localhost"}
    with pytest.raises(ValueError, match="same physical database"):
        initialize(replace(cfg, source=alias_source))
    with connect(cfg.target, admin=True) as c:
        original = c.execute("select checksum from meta.schema_migrations").fetchone()[0]
        c.execute("update meta.schema_migrations set checksum='changed'")
        try:
            with pytest.raises(ValueError, match="migration"):
                initialize(cfg)
        finally:
            c.execute("update meta.schema_migrations set checksum=%s", (original,))


def test_10_scale_100k_over_90_dates(cfg):
    start = time.monotonic()
    seed(cfg, 100000)
    result = Runner(cfg).run()
    assert scalar(cfg, "select count(*) from ods.reservations") >= 100000
    assert scalar(cfg, "select count(distinct date) from ods.reservations") == 90
    assert result["tables"]["reservations"]["extracted"] >= 100000
    assert Runner(cfg).run("reconcile")["differences"] == 0
    for t in TABLES:
        with connect(cfg.target) as c:
            columns = [r[0] for r in c.execute("select column_name from information_schema.columns where table_schema='ods' and table_name=%s", (t.name,))]
        assert set(columns) == set(t.columns) | {"_source_id", "_row_hash", "_last_changed_run_id", "_loaded_at"}
    print("M1_SCALE", json.dumps({**result, "including_seed_seconds": round(time.monotonic()-start, 3)}))
