import gzip
import json
import os
import subprocess
import time
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from pathlib import Path
from uuid import uuid4

import pytest

from http_contract import result
from test_ai_chat_contract import headers, ok


ROUTE = "/admin/ai/reports"
FIXTURE = Path(__file__).parents[1] / "fixtures/reports/java-weekly-online-v2.json.gz"


@pytest.fixture
def reports_enabled():
    if os.getenv("LIBSEAT_AI_REPORT_CONTRACT_ENABLED") != "true":
        pytest.skip("Set LIBSEAT_AI_REPORT_CONTRACT_ENABLED with the model and analytics fixtures")


def admin(client, locale="en-US", user="A000001"):
    return headers(client, user) | {"Accept-Language": locale}


def wait_report(client, route, auth, timeout=12):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        response = client.get(route, headers=auth)
        if response.json()["code"] == "A0201":
            auth = admin(client)
            continue
        report = ok(response)
        if report["status"] != "GENERATING":
            return report
        time.sleep(0.12)
    pytest.fail("Report did not finish")


def pdf(client, route, auth, report, tmp_path):
    downloaded = client.get(route + "/pdf", headers=auth)
    assert downloaded.status_code == 200 and downloaded.headers["content-type"].startswith("application/pdf")
    assert f"libseat-weekly-{report['query']['weekStart']}-{report['id']}.pdf" in downloaded.headers["content-disposition"]
    assert "no-store" in downloaded.headers["cache-control"]
    target = tmp_path / f"{report['id']}.pdf"
    target.write_bytes(downloaded.content)
    assert downloaded.content.startswith(b"%PDF-")
    info = subprocess.check_output(["pdfinfo", str(target)], text=True)
    assert "A4" in info
    fonts = subprocess.check_output(["pdffonts", str(target)], text=True)
    assert any("yes" in line and "LibSeatReportSC" in line.replace(" ", "") for line in fonts.splitlines())
    text = subprocess.check_output(["pdftotext", str(target), "-"], text=True)
    assert all(series["title"] in text for series in report["document"]["trends"])
    return text


def insert_fixture(contract_db, row, owner, state=None):
    values = {}
    for name in ("query", "document", "selection"):
        values[name] = json.dumps(row[name], ensure_ascii=False).replace("'", "''")
    # These rows are published fixtures from the pinned Java baseline.
    id = row["id"]
    if state == "GENERATING":
        document, selection, completed = "NULL", "NULL", "NULL"
    else:
        document, selection, completed = f"'{values['document']}'", f"'{values['selection']}'", "now()"
    request = json.loads(values["query"])["requestId"]
    contract_db(f"""
        INSERT INTO ai_reports(report_id,owner_id,request_id,query,filter_hash,status,locale,document,selection,
            provider,model,prompt_version,template_version,completed_at)
        VALUES ('{id}','{owner}','{request}','{values['query']}','fixture','{state or row["status"]}','{row["locale"]}',{document},{selection},
            'deepseek','deepseek-flash','{row["promptVersion"]}','{row["templateVersion"]}',{completed})
    """)
    return f"{ROUTE}/{id}"


def test_report_idempotency_week_and_access(client, contract_db, reports_enabled, tmp_path):
    auth = admin(client)
    payload = {"requestId": str(uuid4())}
    result(client.get(ROUTE), "A0100")
    result(client.get(ROUTE, headers=headers(client)), "A0301")
    result(client.post(ROUTE, json=payload | {"weekStart": "2026-02-04"}, headers=auth), "A0400")
    result(client.get(ROUTE, params={"pageSize": 51}, headers=auth), "A0400")
    with ThreadPoolExecutor(max_workers=2) as pool:
        created = list(pool.map(lambda _: ok(client.post(ROUTE, json=payload, headers=auth)), range(2)))
    route = f"{ROUTE}/{created[0]['id']}"
    assert created[0]["id"] == created[1]["id"]
    try:
        reused = ok(client.post(ROUTE, json=payload, headers=admin(client, "zh-CN")))
        assert reused["locale"] == "en-US" and reused["id"] == created[0]["id"]
        result(client.post(ROUTE, json=payload | {"floor": 3}, headers=auth), "A0400")
        record = wait_report(client, route, auth)
        assert record["status"] == "READY", record["failureCode"]
        assert record["templateVersion"] == "weekly-online-v2" and record["promptVersion"] == "weekly-select-v2"
        document = record["document"]
        assert len(document["metrics"]) == 8 and len(document["trends"]) == 4
        assert all(len(document["evidence"][key]) == 8 for key in ("currentTrends", "previousTrends"))
        meta = document["evidence"]["metadata"]
        assert meta["metricVersion"] == "2.0"
        cutoff = datetime.fromisoformat(meta["asOf"])
        assert all(datetime.fromisoformat(item["metadata"]["asOf"]) == cutoff
                   for item in [*document["evidence"]["currentTrends"], document["evidence"]["previousWaitlist"]])
        fact_ids = {item["id"] for item in document["facts"]}
        assert all(id in fact_ids and len(id.rsplit("_", 1)[-1]) == 16 for id in record["selection"]["summaryFactIds"])
        items = ok(client.get(ROUTE, headers=auth))["items"]
        item = next(item for item in items if item["id"] == record["id"])
        assert item["document"] is None and item["selection"] is None
        assert "LibSeat Operations Weekly Report" in pdf(client, route, auth, record, tmp_path)
        other = ok(client.get("/users/me", headers=headers(client, "T202401")))["id"]
        try:
            contract_db(f"UPDATE users SET role='ADMIN' WHERE user_id='{other}'")
            result(client.get(route, headers=admin(client, user="T202401")), "A0410")
            result(client.delete(route, headers=admin(client, user="T202401")), "A0410")
        finally:
            contract_db(f"UPDATE users SET role='TEACHER' WHERE user_id='{other}'")
    finally:
        ok(client.delete(route, headers=admin(client)))


def test_report_invalid_selection_and_shared_admission(client, reports_enabled):
    auth = admin(client)
    invalid = ok(client.post(ROUTE, headers=auth, json={"requestId": str(uuid4()), "weekStart": "2026-01-05"}))
    path = f"{ROUTE}/{invalid['id']}"
    report = wait_report(client, path, auth)
    assert report["status"] == "FAILED" and report["failureCode"] == "INVALID_OUTPUT"
    result(client.get(path + "/pdf", headers=auth), "A0400")
    ok(client.delete(path, headers=auth))

    auth = admin(client)
    conversation = "/admin/ai/conversations/" + ok(client.post("/admin/ai/conversations", headers=auth))["id"]
    held = ok(client.post(ROUTE, headers=auth, json={"requestId": str(uuid4()), "weekStart": "2026-01-12"}))
    path = f"{ROUTE}/{held['id']}"
    try:
        conflict = result(client.post(conversation + "/messages", headers=auth, json={"message": "test admission"}), "C0002")
        assert conflict["reason"] == "AI_OWNER_BUSY"
        result(client.delete(path, headers=auth), "A0400")
        timeout = wait_report(client, path, auth)
        assert timeout["status"] == "FAILED" and timeout["failureCode"] == "TIMEOUT"
    finally:
        ok(client.delete(conversation, headers=admin(client)))
        ok(client.delete(path, headers=admin(client)))


def test_java_snapshots_pdf_use_original_language(client, contract_db, reports_enabled, tmp_path):
    auth = admin(client)
    owner = ok(client.get("/users/me", headers=auth))["id"]
    records = json.loads(gzip.decompress(FIXTURE.read_bytes()))
    for record in records:
        route = insert_fixture(contract_db, record, owner)
        try:
            view = ok(client.get(route, headers=auth))
            assert view["locale"] == record["locale"]
            assert view["summary"] == record["summary"]
            title = "LibSeat Operations Weekly Report" if record["locale"] == "en-US" else "LibSeat 运营周报"
            assert title in pdf(client, route, auth, view, tmp_path).replace("\u200b", "")
        finally:
            ok(client.delete(route, headers=auth))


def test_report_downgrade_blocks_terminal_publication(client, contract_db, reports_enabled):
    auth = admin(client)
    owner = ok(client.get("/users/me", headers=auth))["id"]
    report = ok(client.post(ROUTE, headers=auth, json={"requestId": str(uuid4()), "weekStart": "2026-01-19"}))
    id = report["id"]
    route = f"{ROUTE}/{id}"
    try:
        for _ in range(30):
            if contract_db(f"SELECT document IS NOT NULL FROM ai_reports WHERE report_id='{id}'") == "t":
                break
            time.sleep(0.05)
        else:
            pytest.fail("Report did not take its evidence snapshot")
        contract_db(f"UPDATE users SET role='STUDENT' WHERE user_id='{owner}'")
        result(client.get(route, headers=auth), "A0301")
        for _ in range(60):
            if contract_db(f"SELECT status FROM ai_reports WHERE report_id='{id}'") != "GENERATING":
                break
            time.sleep(0.08)
        assert contract_db(f"SELECT failure_code FROM ai_reports WHERE report_id='{id}'") == "ACCESS_OR_INPUT"
    finally:
        contract_db(f"UPDATE users SET role='ADMIN' WHERE user_id='{owner}'")
        ok(client.delete(route, headers=admin(client)))


def test_report_startup_recovers_interrupted_when_disabled(client):
    id = os.getenv("LIBSEAT_REPORT_RECOVERY_ID")
    if not id:
        pytest.skip("Requires a seeded interrupted row and a restart with generation disabled")
    auth = admin(client)
    state = ok(client.get("/admin/ai/status", headers=auth))
    assert not state["enabled"] and not state["analyticsEnabled"]
    route = f"{ROUTE}/{id}"
    try:
        report = ok(client.get(route, headers=auth))
        assert report["status"] == "FAILED" and report["failureCode"] == "INTERRUPTED"
        assert report["completedAt"]
        assert ok(client.post(ROUTE, headers=auth, json=report["query"]))["id"] == id
        result(client.post(ROUTE, headers=auth, json={"requestId": str(uuid4())}), "C0002")
    finally:
        ok(client.delete(route, headers=auth))
