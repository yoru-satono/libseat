import os

import httpx
import pytest

from http_contract import result
from test_ai_chat_contract import chat_enabled, conversation, events, headers, ok


@pytest.fixture
def knowledge_enabled():
    if os.getenv("LIBSEAT_KNOWLEDGE_CONTRACT_ENABLED") != "true":
        pytest.skip("Enable the shared knowledge fixture and LIBSEAT_KNOWLEDGE_CONTRACT_ENABLED")


def read_source(client, auth, source):
    path = f"/ai/knowledge/sources/{source['sourceId']}/sections/{source['sectionId']}"
    return client.get(path, params={"version": source["version"]}, headers=auth)


def turn(client, auth, route, message):
    with client.stream("POST", route + "/messages", json={"message": message}, headers=auth) as response:
        stream = list(events(response, include_knowledge=True))
    assert stream[0][0] == "start"
    assert stream[1][0] == "knowledge_sources" and stream[-1][0] == "done"
    assert sum(kind == "knowledge_sources" for kind, _ in stream) == 1
    return stream


def test_bilingual_sources_and_history(knowledge_enabled, client, conversation):
    auth, route, _ = conversation()
    for english in (True, False):
        locale = auth | {"Accept-Language": "en-US" if english else "zh-CN"}
        evidence = turn(client, locale, route, "remember knowledge")[1][1]
        assert evidence["status"] == "available" and evidence["indexVersion"]
        sources = evidence["sources"]
        assert 1 <= len(sources) <= 5
        assert [source["number"] for source in sources] == list(range(1, len(sources) + 1))
        assert len({source["sectionId"] for source in sources}) == len(sources)
        assert {source["sourceId"] for source in sources} == ({"en-user-guide"} if english else {"user-guide"})
        source = sources[0]
        assert ok(client.get(route, headers=auth))["messages"][-1]["knowledge"] == evidence
        detail = ok(read_source(client, auth, source))
        assert detail["title"] == source["title"] and detail["heading"] == source["heading"]
        assert detail["version"] == source["version"] and detail["body"]
        result(read_source(client, {}, source), "A0100")
        result(read_source(client, auth, source | {"version": ""}), "A0410")
        result(read_source(client, auth, source | {"version": "retired"}), "A0410")
        assert source["url"] == f"/ai/knowledge/{source['sourceId']}/{source['sectionId']}?version={source['version']}"
    replay = turn(client, auth, route, "verify knowledge history")
    assert "".join(data["text"] for kind, data in replay if kind == "delta") == "History omitted."


def test_admin_evidence_and_role_revalidation(knowledge_enabled, client, conversation, contract_db):
    admin, admin_route, _ = conversation("A000001")
    student, student_route, _ = conversation()
    answer = turn(client, admin, admin_route, "admin evidence")[1][1]
    assert answer["status"] == "available"
    assert all(source["sourceId"] in {"en-admin-guide", "en-metrics-guide"} for source in answer["sources"])
    source = answer["sources"][0]
    assert ok(read_source(client, admin, source))["body"]
    result(read_source(client, student, source), "A0410")
    denied = turn(client, student, student_route, "admin evidence")[1][1]
    assert denied["status"] == "empty" and denied["sources"] == []

    admin_id = ok(client.get("/users/me", headers=admin))["id"]
    try:
        contract_db(f"UPDATE users SET role = 'STUDENT' WHERE user_id = '{admin_id}'")
        result(read_source(client, admin, source), "A0410")
        result(client.get(admin_route, headers=admin), "A0410")
    finally:
        contract_db(f"UPDATE users SET role = 'ADMIN' WHERE user_id = '{admin_id}'")
    result(client.get(admin_route, headers=headers(client, "A000001")), "A0410")


@pytest.mark.parametrize(("prompt", "status"), [("no matches list libraries", "empty"), ("slow embeddings list libraries", "unavailable")])
def test_queries_continue_when_knowledge_cannot_answer(knowledge_enabled, client, conversation, prompt, status):
    auth, route, _ = conversation()
    stream = turn(client, auth, route, prompt)
    evidence = stream[1][1]
    assert evidence["status"] == status and evidence["sources"] == []
    assert next(data for kind, data in stream if kind == "tool_result")["type"] == "listLibraries"


@pytest.mark.parametrize("env", ["LIBSEAT_KNOWLEDGE_DISABLED_BASE_URL", "LIBSEAT_KNOWLEDGE_OFFLINE_BASE_URL"])
def test_disabled_and_offline_fallback(env):
    url = os.getenv(env)
    if not url:
        pytest.skip(f"Set {env} to the alternate API instance")
    with httpx.Client(base_url=url, timeout=10) as client:
        auth = headers(client)
        result(read_source(client, auth, {"sourceId": "en-user-guide", "sectionId": "booking-time", "version": "test"}), "C0002")
        route = f"/ai/conversations/{ok(client.post('/ai/conversations', headers=auth))['id']}"
        try:
            stream = turn(client, auth, route, "list libraries")
            assert stream[1][1] == {"status": "unavailable", "indexVersion": None, "sources": []}
            assert any(kind == "tool_result" for kind, _ in stream)
        finally:
            ok(client.delete(route, headers=headers(client)))
