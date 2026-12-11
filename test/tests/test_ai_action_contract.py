import json
import os
from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4

import pytest

from http_contract import OTHER_STUDENT_ID, STUDENT_ID, result
from test_ai_chat_contract import answer, chat_enabled, conversation, events, headers, ok


@pytest.fixture
def action_enabled():
    if os.getenv("LIBSEAT_AI_ACTION_CONTRACT_ENABLED") != "true":
        pytest.skip("Set LIBSEAT_AI_ACTION_CONTRACT_ENABLED with the AI fixture enabled")


def seats(client, auth, route, library, day):
    query = {"date": str(day), "libraryId": library, "startTime": "09:00", "endTime": "10:00"}
    return next(data for kind, data in answer(client, auth, route, "tools:" + json.dumps([["searchAvailableSeats", query]]))
                if kind == "tool_result")


def prepare(client, auth, route, source, target, kind="CREATE"):
    return client.post(route + "/actions", headers=auth, json={
        "type": kind, "targetId": target, "sourceResultId": source
    })


def action_path(view):
    return "/ai/actions/" + view["id"]


def test_two_actions_concurrent_confirmation_and_receipts(action_enabled, client, catalog, tomorrow, conversation, contract_db):
    library, seat, _, _ = catalog
    auth, route, _ = conversation()
    other = headers(client, "S202401002")
    source = seats(client, auth, route, library, tomorrow)
    result(prepare(client, auth, route, str(uuid4()), seat), "A0400")
    result(prepare(client, auth, route, source["id"], str(uuid4())), "A0400")
    result(prepare(client, other, route, source["id"], seat), "A0410")
    proposal = ok(prepare(client, auth, route, source["id"], seat))
    assert proposal["status"] == "PENDING" and proposal["target"]["seat"]["id"] == seat
    assert ok(prepare(client, auth, route, source["id"], seat)) == proposal
    assert contract_db(f"SELECT count(*) FROM reservations WHERE seat_id='{seat}'") == "0"
    path = action_path(proposal)
    result(client.get(path, headers=other), "A0410")
    result(client.post(path + "/confirm", headers=other), "A0410")
    result(client.delete(path, headers=other), "A0410")
    result(client.post(path + "/confirm", headers=auth, json={"seatId": seat}), "A0400")

    with ThreadPoolExecutor(max_workers=2) as pool:
        receipts = list(pool.map(lambda _: ok(client.post(path + "/confirm", headers=auth, json={})), range(2)))
    assert receipts[0] == receipts[1] and receipts[0]["status"] == "SUCCEEDED"
    rid = receipts[0]["result"]["id"]
    assert contract_db(f"SELECT count(*) FROM reservations WHERE seat_id='{seat}'") == "1"
    assert contract_db(f"SELECT count(*) FROM notifications WHERE related_id='{rid}'") == "1"
    assert ok(client.delete(path, headers=auth)) == receipts[0]

    auth = headers(client)
    reservation = next(data for kind, data in answer(client, auth, route, "tools:" + json.dumps(
        [["getMyReservation", {"reservationId": rid}]])) if kind == "tool_result")
    cancel = ok(prepare(client, auth, route, reservation["id"], rid, "CANCEL"))
    cancelled = ok(client.post(action_path(cancel) + "/confirm", headers=auth))
    assert cancelled["status"] == "SUCCEEDED" and cancelled["result"]["status"] == "CANCELLED"
    assert ok(client.get(action_path(cancel), headers=auth)) == cancelled
    assert [item["id"] for item in ok(client.get(route, headers=auth))["actions"]] == [proposal["id"], cancel["id"]]


def test_replacement_expiry_business_failure_and_delete(action_enabled, client, catalog, tomorrow, conversation, contract_db):
    library, seat, other, _ = catalog
    auth, route, _ = conversation()
    source = seats(client, auth, route, library, tomorrow)
    first = ok(prepare(client, auth, route, source["id"], seat))
    second = ok(prepare(client, auth, route, source["id"], other))
    assert ok(client.get(action_path(first), headers=auth))["status"] == "CANCELLED"
    contract_db(f"""
        UPDATE ai_actions SET created_at=now()-interval '10 minutes',expires_at=now()-interval '5 minutes'
        WHERE action_id='{second['id']}';
    """)
    expired = ok(client.post(action_path(second) + "/confirm", headers=auth))
    assert expired["status"] == "EXPIRED"
    third = ok(prepare(client, auth, route, source["id"], seat))
    contract_db(f"""
        INSERT INTO reservations(reservation_id,user_id,seat_id,date,start_time,end_time)
        VALUES ('{uuid4()}','{OTHER_STUDENT_ID}','{seat}','{tomorrow}','09:00','10:00');
    """)
    conflict = ok(client.post(action_path(third) + "/confirm", headers=auth))
    assert conflict["status"] == "FAILED" and conflict["error"]["code"] == "B0200"
    assert ok(client.post(action_path(third) + "/confirm", headers=auth)) == conflict
    fourth = ok(prepare(client, auth, route, source["id"], other))
    ok(client.delete(route, headers=auth))
    assert ok(client.get(action_path(fourth), headers=auth))["status"] == "CANCELLED"


def test_proposal_survives_stream_abort(action_enabled, client, catalog, tomorrow, conversation):
    library, _, _, _ = catalog
    auth, route, _ = conversation()
    query = {"date": str(tomorrow), "libraryId": library, "startTime": "09:00", "endTime": "10:00"}
    prompt = "propose:" + json.dumps({"query": query, "hold": True})
    with client.stream("POST", route + "/messages", headers=auth, json={"message": prompt}) as response:
        feed = events(response)
        assert next(feed)[0] == "start"
        assert next(feed)[0] == "tool_result"
        event, proposal = next(feed)
        assert event == "action_proposed" and proposal["status"] == "PENDING"
    receipt = ok(client.post(action_path(proposal) + "/confirm", headers=auth))
    assert receipt["status"] == "SUCCEEDED"
    assert ok(client.get(route, headers=auth))["messages"] == []


def test_receipt_failure_rolls_back_cancellation(action_enabled, client, catalog, tomorrow, conversation, contract_db):
    _, seat, _, _ = catalog
    auth, route, _ = conversation()
    rid, wait = str(uuid4()), str(uuid4())
    contract_db(f"""
        INSERT INTO reservations(reservation_id,user_id,seat_id,date,start_time,end_time)
        VALUES ('{rid}','{STUDENT_ID}','{seat}','{tomorrow}','09:00','10:00');
        INSERT INTO waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,expires_at)
        VALUES ('{wait}','{OTHER_STUDENT_ID}','{seat}','{tomorrow}','09:00','10:00',now()+interval '1 day');
    """)
    snapshot = next(data for kind, data in answer(client, auth, route, "tools:" + json.dumps(
        [["getMyReservation", {"reservationId": rid}]])) if kind == "tool_result")
    pending = ok(prepare(client, auth, route, snapshot["id"], rid, "CANCEL"))
    path = action_path(pending)
    contract_db("""
        CREATE FUNCTION contract_fail_ai_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN
            IF NEW.status='SUCCEEDED' THEN RAISE EXCEPTION 'contract receipt failure'; END IF;
            RETURN NEW;
        END $$;
        CREATE TRIGGER contract_fail_ai_receipt BEFORE UPDATE ON ai_actions
        FOR EACH ROW EXECUTE FUNCTION contract_fail_ai_receipt();
    """)
    try:
        result(client.post(path + "/confirm", headers=auth), "C0001")
        assert ok(client.get(path, headers=auth))["status"] == "PENDING"
        assert contract_db(f"SELECT status FROM reservations WHERE reservation_id='{rid}'") == "ACTIVE"
        assert contract_db(f"SELECT status FROM waitlists WHERE waitlist_id='{wait}'") == "WAITING"
        assert contract_db(f"SELECT count(*) FROM notifications WHERE related_id IN ('{rid}','{wait}')") == "0"
    finally:
        contract_db("DROP TRIGGER contract_fail_ai_receipt ON ai_actions; DROP FUNCTION contract_fail_ai_receipt();")
    assert ok(client.post(path + "/confirm", headers=headers(client)))["status"] == "SUCCEEDED"
    assert contract_db(f"SELECT status FROM waitlists WHERE waitlist_id='{wait}'") == "NOTIFIED"
