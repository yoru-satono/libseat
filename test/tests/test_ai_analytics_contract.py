import json
import os
from datetime import datetime, timedelta
from uuid import uuid4
from zoneinfo import ZoneInfo

import httpx
import pytest

from http_contract import STUDENT_ID, result
from test_ai_chat_contract import events, headers, ok


@pytest.fixture
def analytics_ai():
    if os.getenv("LIBSEAT_AI_ANALYTICS_CONTRACT_ENABLED") != "true":
        pytest.skip("Set LIBSEAT_AI_ANALYTICS_CONTRACT_ENABLED with the AI and analytics fixtures enabled")


@pytest.fixture
def operations(client, analytics_ai):
    sessions = []

    def open_chat(user="A000001"):
        auth = headers(client, user)
        id = ok(client.post("/admin/ai/conversations", headers=auth))["id"]
        route = f"/admin/ai/conversations/{id}"
        sessions.append((route, user))
        return auth, route

    yield open_chat

    for route, user in reversed(sessions):
        response = client.delete(route, headers=headers(client, user))
        assert response.json()["code"] in ("00000", "A0410", "A0301")


def stream(client, auth, route, calls, hold=False):
    prompt = ("ops-hold:" if hold else "ops:") + json.dumps(calls)
    return client.stream("POST", route + "/messages", headers=auth, json={"message": prompt}, timeout=10)


def history(client, auth, route):
    return ok(client.get(route, headers=auth))["messages"]


def test_admin_scope_and_session_ownership(client, operations, contract_db):
    result(client.get("/admin/ai/status"), "A0100")
    result(client.get("/admin/ai/status", headers=headers(client)), "A0301")
    auth, route = operations()
    assert ok(client.get("/admin/ai/status", headers=auth)) == {
        "enabled": True, "analyticsEnabled": True, "analyticsMode": "online"
    }
    personal = "/ai/conversations/" + ok(client.post("/ai/conversations", headers=auth))["id"]
    result(client.get(route.removeprefix("/admin"), headers=auth), "A0410")
    result(client.get("/admin" + personal, headers=auth), "A0410")
    result(client.delete(route.removeprefix("/admin"), headers=auth), "A0410")
    result(client.get(route, headers=headers(client)), "A0301")
    assert not ok(client.get(route, headers=auth))["actions"]
    other = ok(client.get("/users/me", headers=headers(client, "T202401")))["id"]
    try:
        contract_db(f"UPDATE users SET role='ADMIN' WHERE user_id='{other}'")
        different_admin = headers(client, "T202401")
        for method in ("GET", "DELETE"):
            result(client.request(method, route, headers=different_admin), "A0410")
    finally:
        contract_db(f"UPDATE users SET role='TEACHER' WHERE user_id='{other}'")
        ok(client.delete(personal, headers=headers(client, "A000001")))


def test_six_tools_match_dashboard_and_replace_unverified_text(client, operations, catalog, contract_db):
    library, seat, _, _ = catalog
    today = datetime.now(ZoneInfo("Asia/Shanghai")).date()
    day = today - timedelta(days=2)
    previous = day - timedelta(days=1)
    contract_db(f"""
        INSERT INTO reservations(reservation_id,user_id,seat_id,date,start_time,end_time,status)
        VALUES ('{uuid4()}','{STUDENT_ID}','{seat}','{day}','09:00','10:00','CANCELLED');
    """)
    auth, route = operations()
    scope = {"dateFrom": str(day), "dateTo": str(day), "libraryId": library, "floor": 1, "area": "QUIET"}
    calls = [
        ["getAnalyticsFilters", {"name": "Contract Library"}],
        ["queryMetrics", {"libraryId": library}],
        ["comparePeriods", scope | {"groupBy": "LIBRARY"}],
        ["getAnalyticsStatus", {}],
        ["getWaitlistProcess", scope],
        ["queryTrends", scope | {"dateFrom": str(previous)}],
    ]
    with stream(client, auth, route, calls) as response:
        feed = list(events(response, include_knowledge=True))
    assert [kind for kind, _ in feed] == ["start", "knowledge_sources", *(["tool_result"] * 6), "delta", "done"]
    outputs = {data["type"]: data for kind, data in feed if kind == "tool_result"}
    assert set(outputs) == {name for name, _ in calls}
    assert outputs["getAnalyticsFilters"]["data"]["items"] == [{"id": library, "name": "Contract Library"}]
    assert outputs["getAnalyticsStatus"]["data"] == {
        "kind": "STATUS", "mode": "online", "enabled": True, "available": True, "reason": None
    }
    metrics = outputs["queryMetrics"]["data"]
    assert metrics["current"]["dateFrom"] == str(today - timedelta(days=7)) and metrics["current"]["dateTo"] == str(today - timedelta(days=1))
    dashboard = ok(client.get("/admin/analytics/dashboard", params=scope, headers=auth))
    comparison = outputs["comparePeriods"]["data"]
    assert comparison["current"]["summary"] == dashboard["period"]["summary"]
    assert comparison["current"]["summary"]["rootReservationCount"] == 1
    assert comparison["previous"]["dateFrom"] == str(previous)
    assert comparison["ranking"][0]["libraryId"] == library and comparison["ranking"][0]["value"] == 1
    process = outputs["getWaitlistProcess"]["data"]
    assert process == ok(client.get("/admin/analytics/waitlist-process", params=scope, headers=auth)) | {"metadata": process["metadata"]}
    trend = outputs["queryTrends"]["data"]
    assert len(trend["period"]["daily"]) == 2
    for name in ("queryMetrics", "comparePeriods", "getWaitlistProcess", "queryTrends"):
        item = outputs[name]
        assert datetime.fromisoformat(item["queriedAt"]) == datetime.fromisoformat(item["data"]["metadata"]["queriedAt"])
    text = feed[-2][1]["text"]
    assert "999999" not in text and "MODEL_CLAIM" not in text
    assert library not in text and "Contract Library" in text and f"[{outputs['comparePeriods']['id']}]" in text
    assert all(f"[{fact['id']}]" in text for fact in trend["facts"])
    turn = history(client, auth, route)[-1]
    assert turn["content"] == text and len(turn["results"]) == 6
    with client.stream("POST", route + "/messages", headers=headers(client, "A000001"),
                       json={"message": "verify ops history"}) as response:
        replay = list(events(response))
    assert replay[-2:] == [("delta", {"text": "Operations history compact."}),
                           ("done", {"inputTokens": 5, "outputTokens": 3, "usageKnown": True})]


def test_downgrade_during_generation_stops_delivery(client, operations, contract_db):
    auth, route = operations()
    admin_id = ok(client.get("/users/me", headers=auth))["id"]
    try:
        with stream(client, auth, route, [["queryMetrics", {}]], hold=True) as response:
            feed = events(response)
            assert next(feed)[0] == "start"
            assert next(feed)[0] == "tool_result"
            contract_db(f"UPDATE users SET role='STUDENT' WHERE user_id='{admin_id}'")
            assert all(kind not in ("delta", "done") for kind, _ in feed)
    finally:
        contract_db(f"UPDATE users SET role='ADMIN' WHERE user_id='{admin_id}'")
    result(client.get(route, headers=headers(client, "A000001")), "A0410")


def test_reader_failure_returns_reason_and_recovers(client, operations, contract_db):
    auth, route = operations()
    calls = [["getAnalyticsFilters", {}]]
    contract_db("REVOKE libseat_analytics_reader FROM libseat_contract_reader")
    try:
        with stream(client, auth, route, calls) as response:
            feed = list(events(response))
        assert feed[-1][0] == "error" and feed[-1][1]["reason"] == "ANALYTICS_UNAVAILABLE"
        assert history(client, auth, route) == []
    finally:
        contract_db("GRANT libseat_analytics_reader TO libseat_contract_reader")
    with stream(client, headers(client, "A000001"), route, calls) as response:
        recovered = list(events(response))
    assert recovered[-1][0] == "done" and any(kind == "tool_result" for kind, _ in recovered)


def test_disabled_analytics_preserves_conversation(analytics_ai):
    url = os.getenv("LIBSEAT_AI_ANALYTICS_DISABLED_BASE_URL")
    if not url:
        pytest.skip("Set LIBSEAT_AI_ANALYTICS_DISABLED_BASE_URL for the disabled analytics case")
    with httpx.Client(base_url=url, timeout=10) as client:
        auth = headers(client, "A000001")
        status = ok(client.get("/admin/ai/status", headers=auth))
        assert status["enabled"] and not status["analyticsEnabled"]
        route = "/admin/ai/conversations/" + ok(client.post("/admin/ai/conversations", headers=auth))["id"]
        try:
            with stream(client, auth, route, [["queryMetrics", {}]]) as response:
                feed = list(events(response))
            assert feed[-1] == ("error", {"code": "C0002", "message": "Analytics is unavailable. Please retry later.",
                                         "reason": "ANALYTICS_DISABLED"})
            assert history(client, auth, route) == []
            with stream(client, auth, route, [["getAnalyticsStatus", {}]]) as response:
                feed = list(events(response))
            state = next(data["data"] for kind, data in feed if kind == "tool_result")
            assert state == {"kind": "STATUS", "mode": "online", "enabled": False, "available": False, "reason": "ANALYTICS_DISABLED"}
            assert feed[-1][0] == "done"
        finally:
            ok(client.delete(route, headers=headers(client, "A000001")))
