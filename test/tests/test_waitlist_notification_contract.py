from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, time
from threading import Barrier
from uuid import uuid4
from zoneinfo import ZoneInfo

from http_contract import OTHER_STUDENT_ID, STUDENT_ID, bearer, login, reserve, result, slot


def join(client, headers, payload, code="00000"):
    return result(client.post("/waitlists", headers=headers, json=payload), code)["data"]


def test_waitlist_join_filter_and_cancel(client, contract_db, catalog, tomorrow):
    _, seat, _, disabled = catalog
    headers = bearer(login(client)["accessToken"])
    other = bearer(login(client, "S202401002")["accessToken"])
    result(client.get("/waitlists"), "A0100")
    join(client, headers, slot(disabled, tomorrow), "B0100")
    join(client, headers, slot(seat, tomorrow, "11:00", "10:00"), "A0402")
    too_short = result(client.post("/waitlists", headers=headers, json=slot(seat, tomorrow, "09:00", "09:15")), "B0202")
    assert too_short["reason"] == "RESERVATION_TOO_SHORT" and too_short["details"] == {"minMinutes": 30}
    entry = join(client, headers, slot(seat, tomorrow))
    identifier = entry["id"]
    assert (entry["seatId"], entry["floor"], entry["area"], entry["status"]) == (seat, 1, "QUIET", "WAITING")
    assert entry["offeredStartTime"] is None and entry["offeredEndTime"] is None and entry["notifiedAt"] is None
    assert datetime.fromisoformat(entry["expiresAt"]) == datetime.combine(tomorrow, time(9, 30), ZoneInfo("Asia/Shanghai"))
    join(client, headers, slot(seat, tomorrow), "B0600")
    assert contract_db(f"SELECT event_type FROM waitlist_events WHERE waitlist_id = '{identifier}';") == "CREATED"

    filtered = result(client.get("/waitlists", headers=headers, params={"status": "WAITING", "pageSize": 1}), "00000")["data"]
    assert filtered["items"][0]["id"] == identifier
    beyond = result(client.get("/waitlists", headers=headers, params={"status": "WAITING", "page": 99}), "00000")["data"]
    assert beyond["items"] == [] and beyond["total"] == filtered["total"]
    result(client.get("/waitlists?status=INVALID", headers=headers), "A0402")
    result(client.get("/waitlists?pageSize=101", headers=headers), "A0400")
    result(client.get("/waitlists?page=0", headers=headers), "A0400")
    result(client.post(f"/waitlists/{identifier}/convert", headers=headers), "A0400")
    result(client.delete(f"/waitlists/{identifier}", headers=other), "A0301")
    result(client.post(f"/waitlists/{identifier}/convert", headers=other), "A0301")
    result(client.delete(f"/waitlists/{uuid4()}", headers=headers), "A0410")

    next_entry = join(client, other, slot(seat, tomorrow))
    result(client.delete(f"/waitlists/{identifier}", headers=headers), "00000")
    result(client.delete(f"/waitlists/{identifier}", headers=headers), "B0601")
    assert contract_db(f"SELECT status::text FROM waitlists WHERE waitlist_id = '{next_entry['id']}';") == "WAITING"
    assert contract_db(f"SELECT terminal_reason FROM waitlist_events WHERE waitlist_id = '{identifier}' AND event_type = 'TERMINATED';") == "CANCELLED"


def test_confirm_waitlist_is_atomic_on_conflict_and_under_race(client, contract_db, catalog, tomorrow):
    _, seat, _, _ = catalog
    owner = bearer(login(client)["accessToken"])
    waiter = bearer(login(client, "S202401002")["accessToken"])
    requested = slot(seat, tomorrow)
    booking = reserve(client, owner, requested)["data"]
    offer = join(client, waiter, requested)["id"]
    covering = join(client, waiter, slot(seat, tomorrow, "08:30", "10:30"))["id"]
    result(client.delete(f"/reservations/{booking['id']}", headers=owner), "00000")
    assert contract_db(f"SELECT status::text FROM waitlists WHERE waitlist_id = '{offer}';") == "NOTIFIED"

    taken = reserve(client, owner, requested)["data"]  # An offer does not hold the seat.
    path = f"/waitlists/{offer}/convert"
    result(client.post(path, headers=waiter), "B0200")
    assert contract_db(f"SELECT status::text FROM waitlists WHERE waitlist_id = '{offer}';") == "NOTIFIED"
    assert contract_db(f"SELECT count(*) FROM waitlist_events WHERE waitlist_id IN ('{offer}', '{covering}') AND event_type = 'TERMINATED';") == "0"
    assert contract_db(f"SELECT count(*) FROM reservations WHERE seat_id = '{seat}' AND user_id = '{OTHER_STUDENT_ID}';") == "0"
    result(client.delete(f"/reservations/{taken['id']}", headers=owner), "00000")

    ready = Barrier(2)

    def confirm():
        ready.wait(timeout=5)
        return client.post(path, headers=waiter)

    with ThreadPoolExecutor(max_workers=2) as pool:
        replies = [job.result() for job in (pool.submit(confirm), pool.submit(confirm))]
    assert sorted(reply.json()["code"] for reply in replies) == ["00000", "A0400"]
    assert all(reply.status_code == 200 for reply in replies)
    booking_id = next(reply.json()["data"]["id"] for reply in replies if reply.json()["code"] == "00000")
    assert contract_db(f"SELECT count(*) FROM reservations WHERE seat_id = '{seat}' AND user_id = '{OTHER_STUDENT_ID}';") == "1"
    assert contract_db(f"""
        SELECT from_status, to_status, conversion_source FROM waitlist_events
        WHERE reservation_id = '{booking_id}' ORDER BY conversion_source;
    """) == "WAITING|CONVERTED|RESERVATION_MATCH\nNOTIFIED|CONVERTED|WAITLIST_CONFIRM"
    assert contract_db(f"SELECT count(*) FROM notifications WHERE related_id = '{booking_id}' AND template_id = 'RESERVATION_SUCCESS:v1';") == "1"


def test_cancel_notified_waiter_notifies_next(client, contract_db, catalog, tomorrow):
    _, seat, _, _ = catalog
    owner = bearer(login(client)["accessToken"])
    other = bearer(login(client, "S202401002")["accessToken"])
    requested = slot(seat, tomorrow)
    booking = reserve(client, owner, requested)["data"]
    first = join(client, other, requested)["id"]
    next_entry = join(client, owner, requested)["id"]
    result(client.delete(f"/reservations/{booking['id']}", headers=owner), "00000")
    result(client.delete(f"/waitlists/{first}", headers=other), "00000")
    assert contract_db(f"SELECT terminal_reason FROM waitlist_events WHERE waitlist_id = '{first}' AND event_type = 'TERMINATED';") == "CANCELLED"
    assert contract_db(f"SELECT status::text FROM waitlists WHERE waitlist_id = '{next_entry}';") == "NOTIFIED"
    assert contract_db(f"SELECT count(*) FROM notifications WHERE related_id = '{next_entry}' AND type = 'WAITLIST_AVAILABLE';") == "1"


def test_failed_confirmation_event_rolls_back_booking_and_success_notice(client, contract_db, catalog, tomorrow):
    _, seat, _, _ = catalog
    headers = bearer(login(client)["accessToken"])
    entry = join(client, headers, slot(seat, tomorrow))["id"]
    # A historical terminal row forces the unique event constraint to reject conversion after the booking insert.
    contract_db(f"""
        UPDATE waitlists SET status = 'NOTIFIED', offered_start_time = '09:00', offered_end_time = '10:00',
            notified_at = now(), expires_at = now() + interval '5 minutes' WHERE waitlist_id = '{entry}';
        INSERT INTO waitlist_events (waitlist_id, occurred_at, from_status, to_status, event_type, terminal_reason)
        VALUES ('{entry}', now(), 'WAITING', 'EXPIRED', 'TERMINATED', 'CANCELLED');
    """)
    reply = client.post(f"/waitlists/{entry}/convert", headers=headers)
    assert reply.status_code == 200 and reply.json()["code"] != "00000"
    assert contract_db(f"SELECT status::text FROM waitlists WHERE waitlist_id = '{entry}';") == "NOTIFIED"
    assert contract_db(f"SELECT count(*) FROM reservations WHERE seat_id = '{seat}';") == "0"
    assert contract_db(f"SELECT count(*) FROM waitlist_events WHERE waitlist_id = '{entry}' AND conversion_source IS NOT NULL;") == "0"
    assert contract_db(f"""
        SELECT count(*) FROM notifications WHERE user_id = '{STUDENT_ID}' AND template_id = 'RESERVATION_SUCCESS:v1'
        AND template_args->>'library' = 'Contract Library';
    """) == "0"


def test_notification_locale_read_and_delete_contract(client, contract_db):
    user, valid, malformed, legacy = map(str, (uuid4(), uuid4(), uuid4(), uuid4()))
    user_no = user.replace("-", "")[:18]
    contract_db(f"""
        INSERT INTO users (user_id, user_no, real_name, email, password_hash, status)
        SELECT '{user}', '{user_no}', 'Contract Test', '{user}@example.test', password_hash, 'ACTIVE'
        FROM users WHERE user_id = '{STUDENT_ID}';
        INSERT INTO notifications (notification_id, user_id, type, title, content, template_id, template_args, created_at)
        VALUES ('{valid}', '{user}', 'ACCOUNT_LOCKED', 'old title', 'old body', 'ACCOUNT_LOCKED:v1',
                    '{{"attempts":"5","minutes":"30"}}', now()),
               ('{malformed}', '{user}', 'ACCOUNT_LOCKED', 'fallback title', 'fallback body', 'ACCOUNT_LOCKED:v1',
                    '{{"attempts":"invalid","minutes":"30"}}', now() - interval '1 minute'),
               ('{legacy}', '{user}', 'SYSTEM', 'legacy title', 'legacy body', 'UNKNOWN:v2', NULL, now() - interval '2 minutes');
    """)
    try:
        headers = bearer(login(client, user_no)["accessToken"])
        en = {**headers, "Accept-Language": "en-US"}
        other = bearer(login(client)["accessToken"])
        first_page = result(client.get("/notifications?isRead=off&pageSize=1", headers=en), "00000")["data"]
        assert first_page["total"] == 3 and first_page["totalPages"] == 3 and first_page["items"][0]["id"] == valid
        assert first_page["items"][0]["title"] == "Account locked"
        assert first_page["items"][0]["content"] == "Your account was locked for 5 failed sign-in attempts in a row. Try again in 30 minutes."
        rows = result(client.get("/notifications", headers=headers), "00000")["data"]["items"]
        assert [(row["title"], row["content"]) for row in rows] == [
            ("账号已被锁定", "您的账号因连续 5 次密码错误已被锁定 30 分钟，请稍后重试。"),
            ("fallback title", "fallback body"), ("legacy title", "legacy body"),
        ]
        assert result(client.get("/notifications/unread-count", headers=headers), "00000")["data"] == {"count": 3}
        result(client.get("/notifications?isRead=bad", headers=headers), "A0402")
        result(client.get("/notifications?page=0", headers=headers), "A0400")
        result(client.patch(f"/notifications/{valid}/read", headers=other), "A0301")
        result(client.delete(f"/notifications/{valid}", headers=other), "A0301")
        result(client.patch(f"/notifications/{valid}/read", headers=headers), "00000")
        read_at = result(client.get("/notifications?isRead=true", headers=headers), "00000")["data"]["items"][0]["readAt"]
        assert read_at is not None
        assert result(client.get("/notifications/unread-count", headers=headers), "00000")["data"] == {"count": 2}
        result(client.patch(f"/notifications/{valid}/read", headers=headers), "00000")
        result(client.patch("/notifications/read-all", headers=headers), "00000")
        read = result(client.get("/notifications?isRead=true", headers=headers), "00000")["data"]
        assert read["total"] == 3 and read["items"][0]["readAt"] == read_at
        assert result(client.get("/notifications/unread-count", headers=headers), "00000")["data"] == {"count": 0}
        result(client.delete(f"/notifications/{valid}", headers=headers), "00000")
        result(client.delete(f"/notifications/{valid}", headers=headers), "A0410")
        result(client.patch(f"/notifications/{valid}/read", headers=headers), "A0410")
    finally:
        contract_db(f"DELETE FROM users WHERE user_id = '{user}';")
