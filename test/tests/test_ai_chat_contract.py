import json
import os
import time
from contextlib import ExitStack
from uuid import uuid4

import httpx
import pytest

from http_contract import OTHER_STUDENT_ID, STUDENT_ID, bearer, login, result


@pytest.fixture
def chat_enabled():
    if os.getenv("LIBSEAT_AI_CONTRACT_ENABLED") != "true":
        pytest.skip("Run with LIBSEAT_AI_CONTRACT_ENABLED=true and the loopback model fixture")


def headers(client, user="S202401001"):
    return bearer(login(client, user)["accessToken"]) | {"Accept-Language": "en-US"}


def ok(response):
    return result(response, "00000")["data"]


@pytest.fixture
def conversation(client, chat_enabled):
    created = []

    def create(user="S202401001"):
        auth = headers(client, user)
        value = ok(client.post("/ai/conversations", headers=auth))
        route = f"/ai/conversations/{value['id']}"
        created.append((route, user))
        return auth, route, value

    yield create

    for route, user in reversed(created):
        response = client.delete(route, headers=headers(client, user))
        assert response.json()["code"] in ("00000", "A0410")


def events(response, *, include_knowledge=False):
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/event-stream")
    pending = []
    kind = None
    for line in response.iter_lines():
        if not line and kind:
            data = json.loads("\n".join(pending))
            if include_knowledge or kind != "knowledge_sources":
                yield kind, data
            kind, pending = None, []
        elif line.startswith("event:"):
            kind = line[6:].strip()
        elif line.startswith("data:"):
            pending.append(line[5:].lstrip())


def answer(client, auth, route, message):
    with client.stream("POST", route + "/messages", headers=auth, json={"message": message}, timeout=14) as response:
        return list(events(response))


def test_chat_disabled_isolation_and_authentication(client):
    result(client.get("/ai/status"), "A0100")
    auth = headers(client)
    enabled = os.getenv("LIBSEAT_AI_CONTRACT_ENABLED") == "true"
    assert ok(client.get("/ai/status", headers=auth)) == {"enabled": enabled}
    if not enabled:
        result(client.post("/ai/conversations", headers=auth), "C0002")
        result(client.get(f"/ai/conversations/{uuid4()}", headers=auth), "C0002")
    assert ok(client.get("/users/me", headers=auth))["id"] == STUDENT_ID


def test_chat_lifecycle_and_history(client, conversation):
    auth, route, chat = conversation()
    assert chat["messages"] == [] and chat["actions"] == [] and not chat["generating"]
    for method in ["GET", "DELETE"]:
        result(client.request(method, route, headers=headers(client, "A000001")), "A0410")
    result(client.post(route + "/messages", headers=auth, json={"message": "  "}), "A0400")
    result(client.post(route + "/messages", headers=auth, json={"message": "x" * 2001}), "A0400")
    result(client.post(route + "/cancel", headers=auth, json={}), "A0400")
    result(client.post("/ai/conversations/no-uuid/messages", headers=auth, json={"message": "hi"}), "A0402")
    stream = answer(client, auth, route, "list libraries")
    assert [kind for kind, _ in stream] == ["start", "tool_result", "delta", "delta", "done"]
    assert stream[0][1]["conversationId"] == chat["id"] and stream[0][1]["requestId"]
    assert stream[1][1]["type"] == "listLibraries" and stream[1][1]["data"]["pageSize"] == 20
    assert stream[-1][1] == {"inputTokens": 30, "outputTokens": 6, "usageKnown": True}
    view = ok(client.get(route, headers=auth))
    assert not view["generating"]
    assert [turn["content"] for turn in view["messages"]] == ["list libraries", "Verified answer."]
    assert view["messages"][1]["results"] == [stream[1][1]]
    assert view["messages"][1]["knowledge"] is not None

    ok(client.post(route + "/cancel", headers=auth, json={"requestId": stream[0][1]["requestId"]}))
    no_usage = answer(client, auth, route, "unknown usage")
    assert no_usage[-1] == ("done", {"inputTokens": 0, "outputTokens": 0, "usageKnown": False})
    ok(client.delete(route, headers=auth))
    result(client.get(route, headers=auth), "A0410")


def test_all_six_read_tools_and_identity_isolation(client, contract_db, catalog, tomorrow, conversation):
    library, seat, free_seat, _ = catalog
    own, foreign, wait = (str(uuid4()) for _ in range(3))
    contract_db(f"""
        INSERT INTO reservations (reservation_id,user_id,seat_id,date,start_time,end_time)
        VALUES ('{own}','{STUDENT_ID}','{seat}','{tomorrow}','09:00','10:00'),
               ('{foreign}','{OTHER_STUDENT_ID}','{seat}','{tomorrow}','15:00','16:00');
        INSERT INTO waitlists (waitlist_id,user_id,seat_id,date,start_time,end_time,expires_at)
        VALUES ('{wait}','{STUDENT_ID}','{seat}','{tomorrow}','09:00','10:00',now() + interval '1 day');
    """)
    auth, route, _ = conversation()
    calls = [
        ["listLibraries", {"name": "CONTRACT LIBRARY"}],
        ["searchAvailableSeats", {"libraryId": library, "date": str(tomorrow), "startTime": "09:00", "endTime": "10:00"}],
        ["getEffectiveRules", {"libraryId": library}],
        ["listMyReservations", {"dateFrom": str(tomorrow), "dateTo": str(tomorrow)}],
        ["getMyReservation", {"reservationId": own}],
        ["listMyWaitlists", {}],
        ["getMyReservation", {"reservationId": foreign}],
        ["listMyReservations", {"ownerId": OTHER_STUDENT_ID}],
    ]
    stream = answer(client, auth, route, "tools:" + json.dumps(calls))
    assert stream[-1][0] == "done"
    tools = {data["type"]: data for kind, data in stream if kind == "tool_result"}
    assert len([kind for kind, _ in stream if kind == "tool_result"]) == 6
    assert tools["listLibraries"]["data"]["items"] == [{"id": library, "name": "Contract Library", "address": None}]
    available = tools["searchAvailableSeats"]["data"]
    assert available["pageSize"] == 5
    assert [item["id"] for item in available["items"]] == [free_seat]
    assert available["items"][0]["availableForPeriod"] and "qrToken" not in available["items"][0]
    rules = tools["getEffectiveRules"]["data"]
    assert (rules["requestedLibraryId"], rules["source"], rules["cancelBeforeMinutes"], rules["renewBeforeMinutes"]) == (library, "GLOBAL", 30, 15)
    assert [item["id"] for item in tools["listMyReservations"]["data"]["items"]] == [own]
    assert tools["getMyReservation"]["data"]["id"] == own
    assert wait in [item["id"] for item in tools["listMyWaitlists"]["data"]["items"]]
    # Consent and owner parameters are never taken from the model.
    assert foreign not in json.dumps(list(tools.values()))
    view = ok(client.get(route, headers=auth))
    assert len(view["messages"][-1]["results"]) == 6


@pytest.mark.parametrize(("message", "reason"), [("upstream failure", "AI_GENERATION_FAILED"), ("no answer", "AI_EMPTY_RESPONSE"),
                                               ("force timeout", "AI_RESPONSE_TIMEOUT")])
def test_failed_turns_do_not_enter_history(client, conversation, message, reason):
    auth, route, _ = conversation()
    stream = answer(client, auth, route, message)
    assert stream[0][0] == "start"
    assert stream[-1][0] == "error" and stream[-1][1]["reason"] == reason
    assert all(kind != "done" for kind, _ in stream)
    assert ok(client.get(route, headers=headers(client)))["messages"] == []


def test_cancel_stale_request_and_disconnect(client, conversation):
    auth, route, _ = conversation()
    with client.stream("POST", route + "/messages", headers=auth, json={"message": "hold stream"}, timeout=12) as response:
        feed = events(response)
        request = next(feed)[1]["requestId"]
        assert next(feed)[0] == "delta"
        assert ok(client.get(route, headers=auth))["generating"]
        ok(client.post(route + "/cancel", headers=auth, json={"requestId": request}))
        assert all(kind != "done" for kind, _ in feed)
    assert not ok(client.get(route, headers=auth))["generating"]
    with client.stream("POST", route + "/messages", headers=auth, json={"message": "open stream then disconnect"}, timeout=12) as response:
        feed = events(response)
        assert next(feed)[0] == "start"
        assert next(feed)[0] == "delta"
        ok(client.post(route + "/cancel", headers=auth, json={"requestId": request}))
        assert ok(client.get(route, headers=auth))["generating"]

    deadline = time.monotonic() + 8
    while time.monotonic() < deadline:
        view = ok(client.get(route, headers=headers(client)))
        if not view["generating"]:
            break
        time.sleep(0.1)
    else:
        pytest.fail("Disconnected conversation did not release its active request")
    assert view["messages"] == []
    assert answer(client, headers(client), route, "hello")[-1][0] == "done"


def test_delete_active_conversation_releases_owner(client, conversation):
    auth, route, _ = conversation()
    _, next_route, _ = conversation()
    with client.stream("POST", route + "/messages", headers=auth, json={"message": "hold stream"}, timeout=12) as response:
        feed = events(response)
        assert next(feed)[0] == "start"
        assert next(feed)[0] == "delta"
        ok(client.delete(route, headers=auth))
        assert all(kind != "done" for kind, _ in feed)
    auth = headers(client)
    result(client.get(route, headers=auth), "A0410")
    assert answer(client, auth, next_route, "hello")[-1][0] == "done"


@pytest.mark.parametrize(("message", "count"), [("exhaust model rounds", 6), ("exhaust tool calls", 8),
                                               ("broken stream", 0)])
def test_incomplete_provider_rounds_do_not_commit(client, backend, conversation, message, count):
    if backend != "dotnet":
        pytest.skip("Verify native .NET adapter budgets and upstream completion detection")
    auth, route, _ = conversation()
    stream = answer(client, auth, route, message)
    assert stream[0][0] == "start"
    assert stream[-1][0] == "error" and stream[-1][1]["reason"] == "AI_GENERATION_FAILED"
    assert sum(kind == "tool_result" for kind, _ in stream) == count
    assert ok(client.get(route, headers=auth))["messages"] == []


def test_admission_reason_and_stream_releases_owner(client, conversation):
    users = ["A000001", "T202401", "T202402", "S202401001", "S202401002"]
    sessions = [conversation(user)[:2] for user in users]
    active = []
    with ExitStack() as stack:
        for auth, route in sessions[:4]:
            response = stack.enter_context(client.stream("POST", route + "/messages", headers=auth, json={"message": "hold stream"}, timeout=12))
            assert response.status_code == 200
            feed = events(response)
            request = next(feed)[1]["requestId"]
            active.append((auth, route, request, feed))
        auth, route = sessions[4]
        rejected = result(client.post(route + "/messages", headers=auth, json={"message": "hello"}), "C0002")
        assert rejected["reason"] == "AI_CONCURRENCY_LIMIT"
        auth, route = sessions[0]
        rejected = result(client.post(route + "/messages", headers=auth, json={"message": "hello"}), "C0002")
        assert rejected["reason"] == "AI_OWNER_BUSY"
        for auth, route, request, feed in active:
            ok(client.post(route + "/cancel", headers=auth, json={"requestId": request}))
            assert all(kind != "done" for kind, _ in feed)
    assert answer(client, *sessions[0], "hello")[-1][0] == "done"


def test_gemini_replays_tool_signatures_and_usage():
    base = os.getenv("LIBSEAT_DOTNET_GEMINI_BASE_URL")
    if not base:
        pytest.skip("Set LIBSEAT_DOTNET_GEMINI_BASE_URL to the backend using the Gemini fixture")
    with httpx.Client(base_url=base, timeout=12) as client:
        auth = headers(client)
        route = f"/ai/conversations/{ok(client.post('/ai/conversations', headers=auth))['id']}"
        try:
            stream = answer(client, auth, route, 'tools:[["listLibraries",{}],["listMyWaitlists",{}]]')
            assert [kind for kind, _ in stream] == ["start", "tool_result", "tool_result", "delta", "done"]
            assert stream[-2][1] == {"text": "Verified answer."}
            assert stream[-1][1] == {"inputTokens": 30, "outputTokens": 10, "usageKnown": True}
        finally:
            client.delete(route, headers=auth)
