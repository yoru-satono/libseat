import json
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
from threading import Barrier
from uuid import UUID, uuid4
from zoneinfo import ZoneInfo

import pytest

from http_contract import bearer, login, result


STUDENT_ID = "b0000000-0000-0000-0000-000000000011"
OTHER_STUDENT_ID = "b0000000-0000-0000-0000-000000000012"


@pytest.fixture
def tomorrow():
    return datetime.now(ZoneInfo("Asia/Shanghai")).date() + timedelta(days=1)


@pytest.fixture
def catalog(contract_db):
    library, first, second, disabled = map(str, (uuid4(), uuid4(), uuid4(), uuid4()))
    contract_db(f"""
        INSERT INTO libraries (library_id, name) VALUES ('{library}', 'Contract Library');
        INSERT INTO seats (seat_id, library_id, seat_no, floor, area, has_computer, has_power, has_window, status)
        VALUES ('{first}', '{library}', 'R-001', 1, 'QUIET', true, true, false, 'AVAILABLE'),
               ('{second}', '{library}', 'R-002', 2, 'DISCUSSION', false, true, true, 'AVAILABLE'),
               ('{disabled}', '{library}', 'R-003', 1, 'QUIET', true, true, false, 'UNAVAILABLE');
    """)
    try:
        yield library, first, second, disabled
    finally:
        contract_db(f"""
            DELETE FROM notifications WHERE related_id IN (
                SELECT reservation_id FROM reservations WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library}')
            );
            DELETE FROM waitlists WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library}');
            DELETE FROM reservations WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library}');
            DELETE FROM system_rules WHERE library_id = '{library}';
            DELETE FROM seats WHERE library_id = '{library}';
            DELETE FROM libraries WHERE library_id = '{library}';
        """)


def slot(seat_id, date, start="09:00", end="10:00"):
    return {"seatId": seat_id, "date": date.isoformat(), "startTime": start, "endTime": end}


def reserve(client, headers, payload, code="00000"):
    return result(client.post("/reservations", headers=headers, json=payload), code)


def query_seats(client, **params):
    return result(client.get("/seats", params=params), "00000")["data"]


def race_reservations(client, *requests):
    ready = Barrier(len(requests))

    def send(headers, body):
        ready.wait(timeout=5)
        return client.post("/reservations", headers=headers, json=body)

    with ThreadPoolExecutor(max_workers=len(requests)) as executor:
        jobs = [executor.submit(send, *request) for request in requests]
        return [job.result() for job in jobs]


def assert_committed_count(contract_db, library, count):
    row = contract_db(f"""
        SELECT count(DISTINCT r.reservation_id), count(n.notification_id)
        FROM reservations r JOIN seats s ON s.seat_id = r.seat_id
        LEFT JOIN notifications n ON n.related_id = r.reservation_id AND n.type = 'RESERVATION_SUCCESS'
        WHERE s.library_id = '{library}' AND r.status = 'ACTIVE';
    """)
    assert row == f"{count}|{count}"


def test_public_catalog_filters_pagination_and_disabled_details(client, catalog):
    library, first, second, disabled = catalog
    libraries = result(client.get("/libraries"), "00000")["data"]
    assert any(row["id"] == library and row["name"] == "Contract Library" for row in libraries)
    first_page = query_seats(client, libraryId=library, pageSize=1)
    assert (first_page["page"], first_page["pageSize"], first_page["total"], first_page["totalPages"]) == (1, 1, 2, 2)
    assert first_page["items"][0]["id"] == first
    assert first_page["items"][0]["availableForPeriod"] is None
    assert "qrToken" not in first_page["items"][0]
    assert query_seats(client, libraryId=library, pageSize=1, page=2)["items"][0]["id"] == second
    empty_page = query_seats(client, libraryId=library, pageSize=1, page=3)
    assert empty_page["items"] == [] and empty_page["total"] == 2
    filtered = query_seats(client, libraryId=library, floor=1, area="QUIET", hasComputer="yes", hasPower="1", hasWindow="off")
    assert [seat["id"] for seat in filtered["items"]] == [first]
    disabled_detail = result(client.get(f"/seats/{disabled}"), "00000")["data"]
    assert disabled_detail["status"] == "UNAVAILABLE"
    assert disabled_detail["availableForPeriod"] is None and "qrToken" not in disabled_detail
    result(client.get(f"/seats/{uuid4()}"), "A0410")


@pytest.mark.parametrize(("query", "code"), [
    ({"page": 0}, "A0400"), ({"pageSize": 101}, "A0400"), ({"floor": 32768}, "A0402"),
    ({"area": "unknown"}, "A0402"), ({"date": "2026-12-10"}, "A0400"), ({"startTime": "9:00"}, "A0402"),
])
def test_catalog_validation(client, query, code):
    result(client.get("/seats", params=query), code)


def test_reservation_rules_and_structured_errors(client, contract_db, catalog, tomorrow):
    library, first, _, disabled = catalog
    headers = bearer(login(client)["accessToken"])
    suspended = bearer(login(client, "S202401005")["accessToken"])
    reserve(client, {}, slot(first, tomorrow), "A0100")
    reserve(client, suspended, slot(first, tomorrow), "A0602")
    reserve(client, headers, slot(disabled, tomorrow), "B0100")
    reserve(client, headers, slot(str(uuid4()), tomorrow), "A0410")
    reserve(client, headers, slot(first, tomorrow, "09:00:00.000000001"), "A0402")
    reserve(client, headers, slot(first, tomorrow, "10:00", "09:00"), "A0402")
    reserve(client, headers, slot(first, tomorrow - timedelta(days=2)), "A0400")
    reserve(client, headers, slot(first, tomorrow + timedelta(days=7)), "B0201")
    reserve(client, headers, slot(first, tomorrow, "06:00", "07:00"), "B0203")
    missing = reserve(client, headers, {"seatId": first, "date": "", "startTime": " "}, "A0400")
    assert {field["field"]: field["reason"] for field in missing["fieldErrors"]} == {
        "date": "REQUIRED", "startTime": "REQUIRED", "endTime": "REQUIRED",
    }
    for end, reason, details in (
        ("09:20", "RESERVATION_TOO_SHORT", {"minMinutes": 30}),
        ("13:01", "RESERVATION_TOO_LONG", {"maxMinutes": 240}),
    ):
        response = reserve(client, headers, slot(first, tomorrow, end=end), "B0202")
        assert response["reason"] == reason and response["details"] == details

    contract_db(f"INSERT INTO system_rules (library_id, single_min_minutes) VALUES ('{library}', 75);")
    override = reserve(client, headers, slot(first, tomorrow), "B0202")
    assert override["details"] == {"minMinutes": 75}
    trimmed = {field: f" {value} " for field, value in slot(first, tomorrow, end="10:15").items()}
    reserve(client, headers, trimmed)


def test_booking_converts_existing_waitlists_and_updates_availability(client, contract_db, catalog, tomorrow):
    library, first, _, _ = catalog
    waiting, notified, partial, other = map(str, (uuid4(), uuid4(), uuid4(), uuid4()))
    contract_db(f"""
        INSERT INTO waitlists (waitlist_id, user_id, seat_id, date, start_time, end_time, status,
                               offered_start_time, offered_end_time, notified_at, expires_at)
        VALUES ('{waiting}', '{STUDENT_ID}', '{first}', '{tomorrow}', '08:00', '10:00', 'WAITING', null, null, null, now()),
               ('{notified}', '{STUDENT_ID}', '{first}', '{tomorrow}', '09:00', '11:00', 'NOTIFIED', '09:00', '11:00', now(), now()),
               ('{partial}', '{STUDENT_ID}', '{first}', '{tomorrow}', '09:30', '11:00', 'WAITING', null, null, null, now()),
               ('{other}', '{OTHER_STUDENT_ID}', '{first}', '{tomorrow}', '09:00', '10:00', 'WAITING', null, null, null, now());
    """)
    headers = bearer(login(client)["accessToken"])
    created = reserve(client, headers, slot(first, tomorrow, "09:00:00", "10:00:00"))["data"]
    reservation_id = str(UUID(created["id"]))
    assert (created["seatId"], created["seatNo"], created["status"]) == (first, "R-001", "ACTIVE")
    assert created["startTime"].startswith("09:00") and created["endTime"].startswith("10:00")
    assert created["canCancel"] and not any(created[key] for key in ("canCheckin", "canRenew", "canCheckout"))
    assert datetime.fromisoformat(created["createdAt"]).utcoffset() is not None

    notification = json.loads(contract_db(f"SELECT template_args FROM notifications WHERE related_id = '{reservation_id}';"))
    assert notification == {"library": "Contract Library", "date": str(tomorrow), "start": "09:00", "end": "10:00", "seat": "R-001"}
    events = contract_db(f"""
        SELECT from_status, to_status, terminal_reason, conversion_source, notification_deadline IS NOT NULL
        FROM waitlist_events WHERE reservation_id = '{reservation_id}' ORDER BY from_status;
    """)
    assert events.splitlines() == ["NOTIFIED|CONVERTED|CONVERTED|RESERVATION_MATCH|t", "WAITING|CONVERTED|CONVERTED|RESERVATION_MATCH|f"]
    assert contract_db(f"SELECT count(*) FROM waitlists WHERE waitlist_id IN ('{partial}', '{other}') AND status = 'WAITING';") == "2"

    period = {"libraryId": library, "date": tomorrow.isoformat(), "startTime": "09:00:01", "endTime": "10:00:00"}
    assert first not in {seat["id"] for seat in query_seats(client, **period)["items"]}
    shown = {seat["id"]: seat["availableForPeriod"] for seat in query_seats(client, availableOnly="false", **period)["items"]}
    assert shown[first] is False
    reserve(client, headers, slot(first, tomorrow, "10:00", "11:00"))


def test_concurrent_requests_for_same_seat(client, contract_db, catalog, tomorrow):
    library, first, _, _ = catalog
    users = [bearer(login(client, user)["accessToken"]) for user in ("S202401001", "S202401002")]
    responses = race_reservations(client, *((headers, slot(first, tomorrow)) for headers in users))
    assert sorted(result(response, response.json()["code"])["code"] for response in responses) == ["00000", "B0200"]
    assert_committed_count(contract_db, library, 1)


def test_failed_waitlist_event_rolls_back_booking(client, contract_db, catalog, tomorrow):
    library, first, _, _ = catalog
    waitlist_id = str(uuid4())
    # An existing terminal event forces the conversion write to fail on the unique index.
    contract_db(f"""
        INSERT INTO waitlists (waitlist_id, user_id, seat_id, date, start_time, end_time, expires_at)
        VALUES ('{waitlist_id}', '{STUDENT_ID}', '{first}', '{tomorrow}', '09:00', '10:00', now());
        INSERT INTO waitlist_events (waitlist_id, occurred_at, from_status, to_status, event_type, terminal_reason)
        VALUES ('{waitlist_id}', now(), 'WAITING', 'EXPIRED', 'TERMINATED', 'CANCELLED');
    """)
    headers = bearer(login(client)["accessToken"])
    response = client.post("/reservations", headers=headers, json=slot(first, tomorrow))
    assert response.status_code == 200 and response.json()["code"] != "00000"
    assert contract_db(f"SELECT status FROM waitlists WHERE waitlist_id = '{waitlist_id}';") == "WAITING"
    assert_committed_count(contract_db, library, 0)
    assert contract_db(f"""
        SELECT count(*) FROM notifications WHERE user_id = '{STUDENT_ID}'
        AND template_id = 'RESERVATION_SUCCESS:v1' AND template_args->>'library' = 'Contract Library';
    """) == "0"


def test_concurrent_requests_share_daily_quota(client, contract_db, catalog, tomorrow):
    library, first, second, _ = catalog
    contract_db(f"""
        INSERT INTO system_rules (library_id, daily_max_hours) VALUES ('{library}', 2);
        INSERT INTO reservations (user_id, seat_id, date, start_time, end_time, status, completed_at)
        VALUES ('{STUDENT_ID}', '{first}', '{tomorrow}', '07:00', '10:00', 'COMPLETED', '{tomorrow} 08:00+08:00'),
               ('{STUDENT_ID}', '{second}', '{tomorrow}', '15:00', '16:00', 'CANCELLED', null),
               ('{STUDENT_ID}', '{second}', '{tomorrow}', '16:00', '17:00', 'NO_SHOW', null);
    """)
    headers = bearer(login(client)["accessToken"])
    responses = race_reservations(client, (headers, slot(first, tomorrow, "14:00", "15:00")),
                                  (headers, slot(second, tomorrow, "15:00", "16:00")))
    assert sorted(result(response, response.json()["code"])["code"] for response in responses) == ["00000", "B0210"]
    assert_committed_count(contract_db, library, 1)
