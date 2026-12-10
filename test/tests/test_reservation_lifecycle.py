from datetime import datetime, timedelta
from uuid import UUID, uuid4
from zoneinfo import ZoneInfo

import pytest

from http_contract import OTHER_STUDENT_ID, STUDENT_ID, bearer, login, reserve, result, slot


def test_personal_list_detail_and_cancellation(client, contract_db, catalog, tomorrow):
    _, first, second, _ = catalog
    headers = bearer(login(client)["accessToken"])
    other = bearer(login(client, "S202401002")["accessToken"])
    record = reserve(client, headers, slot(first, tomorrow))["data"]
    newer = reserve(client, headers, slot(second, tomorrow))["data"]
    reserve(client, other, slot(first, tomorrow, "11:00", "12:00"))
    first_path = f"/reservations/{record['id']}"
    second_path = f"/reservations/{newer['id']}"

    filtered = {"status": "ACTIVE", "dateFrom": str(tomorrow), "dateTo": str(tomorrow), "pageSize": 1}
    page = result(client.get("/reservations", headers=headers, params=filtered), "00000")["data"]
    assert page["total"] == 2 and page["totalPages"] == 2 and page["items"][0]["id"] == newer["id"]
    page = result(client.get("/reservations", headers=headers, params={**filtered, "page": 2}), "00000")["data"]
    assert page["items"][0]["id"] == record["id"]
    for params, code in (({"page": 0}, "A0400"), ({"pageSize": 101}, "A0400"),
                         ({"dateFrom": "invalid"}, "A0402"), ({"status": "UNKNOWN"}, "A0402")):
        result(client.get("/reservations", headers=headers, params=params), code)

    result(client.get(first_path), "A0100")
    result(client.get(first_path, headers=other), "A0301")
    result(client.delete(first_path, headers=other), "A0301")
    result(client.get(f"/reservations/{uuid4()}", headers=headers), "A0410")
    result(client.get("/reservations/invalid", headers=headers), "A0402")
    detail = result(client.get(first_path, headers=headers), "00000")["data"]
    assert detail["status"] == "ACTIVE" and detail["canCancel"]

    long_reason = result(client.request("DELETE", first_path, headers={**headers, "Accept-Language": "en-US"},
                                        json={"cancelReason": "a" * 201}), "A0400")
    assert long_reason["fieldErrors"][0]["reason"] == "SIZE_OUT_OF_RANGE"
    assert long_reason["fieldErrors"][0]["details"] == {"minLength": 0, "maxLength": 200}
    result(client.request("DELETE", first_path, headers=headers, json={"cancelReason": "Change of plans"}), "00000")
    result(client.delete(second_path, headers=headers), "00000")
    detail = result(client.get(first_path, headers=headers), "00000")["data"]
    assert (detail["status"], detail["cancelReason"], detail["cancelReasonType"], detail["canCancel"]) == (
        "CANCELLED", "Change of plans", "USER", False,
    )
    result(client.delete(first_path, headers=headers), "B0300")
    assert contract_db(f"""
        SELECT count(*) FROM notifications WHERE related_id IN ('{record['id']}', '{newer['id']}')
        AND template_id = 'RESERVATION_CANCELLED:v1';
    """) == "2"


def test_cancellation_offers_earliest_free_gap_and_keeps_one_live_offer(client, contract_db, catalog, tomorrow):
    _, seat, _, _ = catalog
    headers = bearer(login(client)["accessToken"])
    booking = reserve(client, headers, slot(seat, tomorrow))["data"]
    ineligible, next_in_queue, later = (str(uuid4()) for _ in range(3))
    contract_db(f"""
        INSERT INTO reservations (user_id, seat_id, date, start_time, end_time, status)
        VALUES ('{OTHER_STUDENT_ID}', '{seat}', '{tomorrow}', '09:15', '09:30', 'ACTIVE');
        INSERT INTO waitlists (waitlist_id, user_id, seat_id, date, start_time, end_time, expires_at, created_at)
        VALUES ('{ineligible}', 'b0000000-0000-0000-0000-000000000013', '{seat}', '{tomorrow}', '09:00', '10:00', now(), now() - interval '3 minutes'),
               ('{next_in_queue}', '{OTHER_STUDENT_ID}', '{seat}', '{tomorrow}', '09:00', '10:00', now(), now() - interval '2 minutes'),
               ('{later}', '{STUDENT_ID}', '{seat}', '{tomorrow}', '09:00', '10:00', now(), now() - interval '1 minute');
    """)
    result(client.delete(f"/reservations/{booking['id']}", headers=headers), "00000")
    assert contract_db(f"""
        SELECT from_status, to_status, event_type, offered_start_time, offered_end_time, notification_deadline IS NOT NULL
        FROM waitlist_events WHERE waitlist_id = '{next_in_queue}';
    """) == "WAITING|NOTIFIED|NOTIFIED|09:30:00|10:00:00|t"
    assert contract_db(f"SELECT terminal_reason FROM waitlist_events WHERE waitlist_id = '{ineligible}';") == "INELIGIBLE"
    assert contract_db(f"SELECT status::text FROM waitlists WHERE waitlist_id = '{later}';") == "WAITING"
    assert contract_db(f"SELECT count(*) FROM notifications WHERE related_id = '{next_in_queue}' AND template_id = 'WAITLIST_AVAILABLE:v1';") == "1"

    overlap = str(uuid4())
    contract_db(f"""
        INSERT INTO reservations (reservation_id, user_id, seat_id, date, start_time, end_time, status)
        VALUES ('{overlap}', '{STUDENT_ID}', '{seat}', '{tomorrow}', '09:30', '10:00', 'ACTIVE');
    """)
    result(client.delete(f"/reservations/{overlap}", headers=headers), "00000")
    assert contract_db(f"SELECT status::text FROM waitlists WHERE waitlist_id = '{later}';") == "WAITING"


def test_checkin_renewal_and_checkout(client, contract_db, catalog):
    library, seat, _, _ = catalog
    local = datetime.now(ZoneInfo("Asia/Shanghai")).replace(second=0, microsecond=0)
    if (local + timedelta(minutes=8)).date() != local.date():
        pytest.skip("The cross-backend renewal fixture needs both appointment segments before midnight")

    headers = bearer(login(client)["accessToken"])
    day = local.date()
    start = max(local - timedelta(minutes=3), local.replace(hour=0, minute=0))
    end = local + timedelta(minutes=5)
    new_end = end + timedelta(minutes=3)
    reservation_id, conflict_id = str(uuid4()), str(uuid4())
    qr = UUID(seat).hex.ljust(64, "0")
    def hm(value):
        return value.strftime("%H:%M")

    contract_db(f"""
        UPDATE seats SET qr_token = '{qr}' WHERE seat_id = '{seat}';
        INSERT INTO system_rules (library_id, open_time_start, open_time_end, single_min_minutes)
        VALUES ('{library}', '00:00', '23:59', 1);
        INSERT INTO reservations (reservation_id, user_id, seat_id, date, start_time, end_time)
        VALUES ('{reservation_id}', '{STUDENT_ID}', '{seat}', '{day}', '{hm(start)}', '{hm(end)}'),
               ('{conflict_id}', '{OTHER_STUDENT_ID}', '{seat}', '{day}', '{hm(end)}', '{hm(new_end)}');
    """)
    path = f"/reservations/{reservation_id}"
    result(client.post(path + "/checkin", headers=headers, json={"qrToken": "wrong"}), "A0400")
    result(client.post(path + "/checkin", headers=headers, json={"qrToken": qr}), "00000")
    result(client.post(path + "/checkin", headers=headers, json={"qrToken": qr}), "B0400")
    renew_args = {"newEndTime": hm(new_end)}
    result(client.post(path + "/renew", headers=headers, json=renew_args), "B0500")
    contract_db(f"DELETE FROM reservations WHERE reservation_id = '{conflict_id}';")
    child = result(client.post(path + "/renew", headers=headers, json=renew_args), "00000")["data"]
    assert child["parentId"] == reservation_id and child["status"] == "CHECKED_IN"
    assert child["startTime"].startswith(hm(end)) and child["endTime"].startswith(hm(new_end))
    result(client.post(path + "/renew", headers=headers, json=renew_args), "B0501")
    child_path = f"/reservations/{child['id']}"
    result(client.post(child_path + "/checkout", headers=headers), "B0700")
    completed = result(client.post(path + "/checkout", headers=headers), "00000")["data"]
    assert completed["status"] == "COMPLETED" and completed["completedAt"]
    assert result(client.post(path + "/checkout", headers=headers), "00000")["data"]["completedAt"] == completed["completedAt"]
    canceled = result(client.get(child_path, headers={**headers, "Accept-Language": "en-US"}), "00000")["data"]
    assert (canceled["status"], canceled["cancelReason"], canceled["cancelReasonType"]) == (
        "CANCELLED", "Unused extension canceled on checkout", "CHECKOUT_UNUSED_RENEWAL",
    )
