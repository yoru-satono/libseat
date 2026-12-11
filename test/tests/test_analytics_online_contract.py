import os
import select
import subprocess
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from datetime import datetime, timedelta
from uuid import uuid4
from zoneinfo import ZoneInfo

import pytest

from http_contract import STUDENT_ID, bearer, login, reserve, result, slot


ADMIN_ID = "b0000000-0000-0000-0000-000000000001"
FILTERS = "/admin/analytics/filters"
DASHBOARD = "/admin/analytics/dashboard"
READER = "libseat_contract_reader"
SHANGHAI = ZoneInfo("Asia/Shanghai")


@pytest.fixture
def enabled():
    return os.getenv("LIBSEAT_ANALYTICS_ENABLED") == "true"


@pytest.fixture
def analytics_enabled(enabled):
    if not enabled:
        pytest.skip("Run with LIBSEAT_ANALYTICS_ENABLED=true and two enabled backends")


def admin(client, language="en-US"):
    return bearer(login(client, "A000001")["accessToken"]) | {"Accept-Language": language}


def ok(response):
    return result(response, "00000")["data"]


def book(client, catalog, tomorrow):
    headers = bearer(login(client)["accessToken"])
    booking = reserve(client, headers, slot(catalog[1], tomorrow))["data"]
    assert ok(client.get(f"/reservations/{booking['id']}", headers=headers))["status"] == "ACTIVE"


def test_analytics_authorization_and_feature_switch(client, enabled, catalog, tomorrow):
    params = {"dateFrom": tomorrow - timedelta(days=3), "dateTo": tomorrow - timedelta(days=3)}
    student = bearer(login(client)["accessToken"])
    for route, query in ((FILTERS, {}), (DASHBOARD, params)):
        result(client.get(route, params=query), "A0100")
        result(client.get(route, headers=student, params=query), "A0301")
        response = client.get(route, headers=admin(client), params=query)
        if enabled:
            ok(response)
        else:
            body = result(response, "C0002")
            assert body["reason"] == "ANALYTICS_DISABLED" and body["message"] == "Service temporarily unavailable"
    if not enabled:
        book(client, catalog, tomorrow)


def test_dashboard_contract(client, contract_db, catalog, tomorrow, analytics_enabled):
    library, first, second, _ = catalog
    today = tomorrow - timedelta(days=1)
    start = today - timedelta(days=(today.weekday() - 5) % 7 + 7)
    sunday, monday = start + timedelta(days=1), start + timedelta(days=2)
    contract_db(f"""
        INSERT INTO reservations (user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at)
        VALUES ('{STUDENT_ID}','{first}','{start}','09:00','10:00','COMPLETED','{start} 09:00+08','{start} 10:00+08'),
               ('{STUDENT_ID}','{first}','{sunday}','09:30','10:15','COMPLETED','{sunday} 09:30+08','{sunday} 10:15+08'),
               ('{STUDENT_ID}','{first}','{monday}','09:00','10:00','NO_SHOW',NULL,NULL),
               ('{STUDENT_ID}','{first}','{monday}','10:00','11:00','CANCELLED',NULL,NULL),
               ('{STUDENT_ID}','{second}','{monday}','09:00','10:00','ACTIVE',NULL,NULL);
        INSERT INTO waitlists (user_id,seat_id,date,start_time,end_time,status,expires_at)
        VALUES ('{STUDENT_ID}','{first}','{sunday}','12:00','13:00','CONVERTED',now()),
               ('{STUDENT_ID}','{first}','{sunday}','13:00','14:00','EXPIRED',now()),
               ('{STUDENT_ID}','{first}','{sunday}','14:00','15:00','WAITING',now());
    """)
    headers = admin(client)
    filters = ok(client.get(FILTERS, headers=headers))
    assert {"id": library, "name": "Contract Library"} in filters["libraries"]
    assert [location for location in filters["locations"] if location["libraryId"] == library] == [
        {"libraryId": library, "floor": 1, "area": "QUIET"},
        {"libraryId": library, "floor": 2, "area": "DISCUSSION"},
    ]
    query = {"dateFrom": start, "dateTo": monday, "libraryId": library, "floor": 1, "area": "QUIET",
             "granularity": "WEEK", "includeHours": "true", "asOf": "2000-01-01T00:00:00Z"}
    data = ok(client.get(DASHBOARD, headers=headers, params=query))
    meta = data["metadata"]
    assert (meta["contractVersion"], meta["metricVersion"], meta["source"], meta["timezone"]) == (
        "online-v1", "2.0", "BUSINESS_DB", "Asia/Shanghai")
    cutoff = datetime.fromisoformat(meta["asOf"])
    assert cutoff.astimezone(SHANGHAI).date() == today
    assert datetime.fromisoformat(meta["queriedAt"]) >= cutoff
    assert data["filter"] == {"libraryId": library, "libraryName": "Contract Library", "floor": 1, "area": "QUIET"}
    period = data["period"]
    assert (period["periodStatus"], period["dataStatus"], period["quality"], period["granularity"]) == (
        "COMPLETE", "HAS_RECORDS", {"status": "PASS", "issues": []}, "WEEK")
    assert period["summary"] == {
        "rootReservationCount": 4, "checkedRootCount": 2, "noShowRootCount": 1, "activeRootCount": 0,
        "cancelledRootCount": 1, "usageSeconds": 6300, "usageMinutes": 105, "convertedWaitlistCount": 1,
        "expiredWaitlistCount": 1, "pendingWaitlistCount": 1, "checkinNumerator": 2, "checkinDenominator": 3,
        "checkinRate": 0.66666667, "noShowNumerator": 1, "noShowDenominator": 3, "noShowRate": 0.33333333,
        "waitlistNumerator": 1, "waitlistDenominator": 2, "waitlistConversionRate": 0.5, "checkedInUserCount": 1,
        "usageMinutesPerCheckedInUser": 105, "rootCancellationNumerator": 1, "rootCancellationDenominator": 4,
        "rootCancellationRate": 0.25,
    }
    assert [day["metrics"]["checkedInUserCount"] for day in period["daily"]] == [1, 1, 0]
    assert [bucket["metrics"]["checkedInUserCount"] for bucket in period["buckets"]] == [1, 0]
    assert period["buckets"][0]["dateTo"] == str(sunday)
    assert len(data["hours"]) == 72 and sum(hour["usageSeconds"] for hour in data["hours"]) == 6300
    assert next(h for h in data["hours"] if h["businessDate"] == str(sunday) and h["hour"] == 10)["usageSeconds"] == 900
    empty = ok(client.get(DASHBOARD, headers=headers, params=query | {"dateFrom": today, "dateTo": today, "includeHours": "false"}))
    assert empty["period"]["periodStatus"] == "IN_PROGRESS" and empty["period"]["dataStatus"] == "EMPTY"
    assert empty["period"]["summary"]["checkinRate"] is None and empty["period"]["summary"]["rootCancellationRate"] is None
    assert empty["hours"] == []


def test_analytics_validation_and_data_quality(client, contract_db, catalog, tomorrow, analytics_enabled):
    library, seat, _, _ = catalog
    date = tomorrow - timedelta(days=7)
    query = {"dateFrom": date, "dateTo": date, "libraryId": library}
    headers = admin(client, "zh-CN")
    for patch in ({"dateFrom": None}, {"dateFrom": "bad"}, {"libraryId": "bad"}, {"floor": "bad"},
                  {"includeHours": "maybe"}, {"granularity": "YEAR"}):
        result(client.get(DASHBOARD, headers=headers, params=query | patch), "A0402")
    for patch in ({"dateTo": date - timedelta(days=1)}, {"dateFrom": date - timedelta(days=366)},
                  {"floor": -32769}, {"floor": 32768}, {"area": "QUIETISH"}, {"area": ""}):
        body = result(client.get(DASHBOARD, headers=headers, params=query | patch), "A0400")
        assert (body["reason"], body["message"]) == ("ANALYTICS_INVALID_QUERY", "请求参数校验失败")
    assert result(client.get(DASHBOARD, headers=headers, params=query | {"dateTo": tomorrow}), "A0400")["reason"] == "FUTURE_BUSINESS_DATE"
    assert result(client.get(DASHBOARD, headers=headers, params=query | {"libraryId": uuid4()}), "A0410")["reason"] == "LIBRARY_NOT_FOUND"
    contract_db(f"""
        INSERT INTO reservations (user_id,seat_id,date,start_time,end_time,status)
        VALUES ('{STUDENT_ID}','{seat}','{date}','11:00','10:00','ACTIVE');
    """)
    failed = result(client.get(DASHBOARD, headers=headers, params=query), "C0002")
    assert failed["reason"] == "ANALYTICS_DATA_INVALID" and failed["details"] == {"issues": {"INVALID_INTERVAL": 1}}


def test_reader_fault_does_not_block_booking(client, contract_db, catalog, tomorrow, analytics_enabled):
    contract_db(f"REVOKE libseat_analytics_reader FROM {READER};")
    try:
        response = result(client.get(FILTERS, headers=admin(client)), "C0002")
        assert response["reason"] == "ANALYTICS_UNAVAILABLE"
        book(client, catalog, tomorrow)
    finally:
        contract_db(f"GRANT libseat_analytics_reader TO {READER};")
    ok(client.get(FILTERS, headers=admin(client)))


@contextmanager
def block_dashboard(backend):
    with subprocess.Popen(["docker", "exec", "-i", f"libseat-contract-{backend}-db", "psql", "-U", "libseat",
                           "-d", "libseat", "-XqAt", "-v", "ON_ERROR_STOP=1"],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as psql:
        psql.stdin.write("BEGIN; LOCK TABLE reservations IN ACCESS EXCLUSIVE MODE; SELECT 'locked';\n")
        psql.stdin.flush()
        try:
            assert select.select([psql.stdout], [], [], 5)[0] and psql.stdout.readline().strip() == "locked"
            yield
        finally:
            psql.stdin.write("ROLLBACK;\n")
            psql.stdin.close()
            psql.wait(timeout=5)


def test_analytics_rechecks_admin_after_read(client, backend, contract_db, catalog, tomorrow, analytics_enabled):
    params = {"dateFrom": tomorrow - timedelta(days=1), "dateTo": tomorrow - timedelta(days=1), "libraryId": catalog[0]}
    headers = admin(client)
    try:
        with ThreadPoolExecutor(max_workers=1) as pool:
            with block_dashboard(backend):
                response = pool.submit(client.get, DASHBOARD, headers=headers, params=params, timeout=8)
                deadline = time.monotonic() + 3
                while time.monotonic() < deadline:
                    if contract_db(f"""
                        SELECT EXISTS (SELECT FROM pg_stat_activity WHERE usename = '{READER}' AND wait_event_type = 'Lock');
                    """) == "t":
                        break
                    time.sleep(0.03)
                else:
                    pytest.fail("Analytics did not reach its SQL snapshot before the role change")
                contract_db(f"UPDATE users SET role = 'STUDENT' WHERE user_id = '{ADMIN_ID}';")
            result(response.result(timeout=5), "A0301")
    finally:
        contract_db(f"UPDATE users SET role = 'ADMIN' WHERE user_id = '{ADMIN_ID}';")


def test_analytics_timeout_returns_failure_and_recovers(client, backend, catalog, tomorrow, analytics_enabled):
    params = {"dateFrom": tomorrow - timedelta(days=1), "dateTo": tomorrow - timedelta(days=1), "libraryId": catalog[0]}
    with block_dashboard(backend):
        failed = result(client.get(DASHBOARD, headers=admin(client), params=params, timeout=10), "C0002")
        assert failed["reason"] == "ANALYTICS_TIMEOUT"
    ok(client.get(DASHBOARD, headers=admin(client), params=params))
    book(client, catalog, tomorrow)
