import ipaddress
import re
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
from uuid import uuid4
from zoneinfo import ZoneInfo

import pytest

from http_contract import OTHER_STUDENT_ID, STUDENT_ID, bearer, login, reserve, result, slot


ADMIN_ID = "b0000000-0000-0000-0000-000000000001"
SHANGHAI = ZoneInfo("Asia/Shanghai")
RULE_FIELDS = (
    "openTimeStart", "openTimeEnd", "advanceDaysMax", "singleMinMinutes", "singleMaxHours",
    "dailyMaxHours", "checkinEarlyMinutes", "checkinLateMinutes", "noShowThreshold", "suspendDays",
)


def headers(client, user="A000001", language="en-US", password="password"):
    return bearer(login(client, user, password)["accessToken"]) | {"Accept-Language": language}


def ok(response):
    return result(response, "00000")["data"]


@pytest.fixture
def accounts(contract_db):
    first, second = (f"A{uuid4().hex[:12]}" for _ in range(2))
    ids = [str(uuid4()), str(uuid4())]
    contract_db(f"""
        INSERT INTO users (user_id, user_no, real_name, email, password_hash, status, department)
        SELECT v.id::uuid, v.user_no, v.real_name, v.user_no || '@example.test', u.password_hash, 'ACTIVE', v.department
        FROM users u CROSS JOIN (VALUES
            ('{ids[0]}', '{first}', 'Stage Seven One', NULL),
            ('{ids[1]}', '{second}', 'Stage Seven Two', 'Original department')
        ) v(id, user_no, real_name, department) WHERE u.user_id = '{STUDENT_ID}';
    """)
    yield (*ids, first, second)
    contract_db(f"""
        DELETE FROM audit_logs WHERE target_id IN (
            SELECT request_id::text FROM user_change_requests WHERE user_id IN ('{ids[0]}', '{ids[1]}')
        ) OR target_id IN ('{ids[0]}', '{ids[1]}');
        DELETE FROM user_change_requests WHERE user_id IN ('{ids[0]}', '{ids[1]}');
        DELETE FROM users WHERE user_id IN ('{ids[0]}', '{ids[1]}');
    """)


@pytest.fixture
def admin_library(client, contract_db):
    name = f"Stage Seven {uuid4().hex[:12]}"
    library = ok(client.post("/admin/libraries", headers=headers(client), json={"name": name, "address": "Test address"}))
    library_id = library["id"]
    yield library_id, name
    contract_db(f"""
        DELETE FROM audit_logs WHERE target_id = '{library_id}'
           OR (target_type = 'rule' AND target_id IN (SELECT rule_id::text FROM system_rules WHERE library_id = '{library_id}'))
           OR (target_type = 'reservation' AND target_id IN (
               SELECT reservation_id::text FROM reservations WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library_id}')
           ));
        DELETE FROM notifications WHERE related_id IN (
            SELECT reservation_id FROM reservations WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library_id}')
            UNION ALL SELECT waitlist_id FROM waitlists WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library_id}')
        );
        DELETE FROM waitlists WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library_id}');
        DELETE FROM reservations WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id = '{library_id}');
        DELETE FROM system_rules WHERE library_id = '{library_id}';
        DELETE FROM seats WHERE library_id = '{library_id}';
        DELETE FROM libraries WHERE library_id = '{library_id}';
    """)


def test_only_admin_can_read_or_write_management_endpoints(client):
    uid = str(uuid4())
    routes = [
        ("GET", "/admin/users"), ("GET", f"/admin/users/{uid}"), ("PATCH", f"/admin/users/{uid}"),
        ("GET", "/admin/libraries"), ("POST", "/admin/libraries"), ("GET", f"/admin/libraries/{uid}"),
        ("PUT", f"/admin/libraries/{uid}"), ("DELETE", f"/admin/libraries/{uid}"),
        ("GET", "/admin/seats"), ("GET", f"/admin/seats/{uid}/qr-token"),
        ("POST", "/seats"), ("PUT", f"/seats/{uid}"), ("DELETE", f"/seats/{uid}"),
        ("GET", "/admin/reservations"), ("GET", f"/admin/reservations/{uid}"),
        ("DELETE", f"/admin/reservations/{uid}"), ("GET", "/admin/reservations/export"),
        ("GET", "/admin/change-requests"), ("PATCH", f"/admin/change-requests/{uid}"),
        ("GET", "/admin/system-rules"), ("PUT", "/admin/system-rules"), ("GET", "/admin/audit-logs"),
    ] + [(method, f"/admin/libraries/{uid}/system-rules") for method in ("GET", "PUT", "DELETE")]
    student = headers(client, "S202401001")
    for method, path in routes:
        result(client.request(method, path), "A0100")
        result(client.request(method, path, headers=student), "A0301")


def test_user_updates_filters_and_audit_date_boundaries(client, backend, contract_db, accounts):
    first, second, first_no, _ = accounts
    contract_db(f"""
        UPDATE users SET status = 'LOCKED', no_show_count = 3, failed_login_count = 5,
            locked_until = now() + interval '1 day', suspended_until = now() + interval '2 days'
        WHERE user_id = '{first}';
    """)
    admin = headers(client)
    found = ok(client.get("/admin/users", headers=admin,
                          params={"keyword": f"  {first_no.lower()} ", "role": "STUDENT", "status": "LOCKED", "pageSize": 1}))
    assert (found["total"], found["page"], found["pageSize"], found["totalPages"]) == (1, 1, 1, 1)
    assert found["items"][0]["id"] == first
    params = {"keyword": "stage seven", "page": 2, "pageSize": 1}
    page = ok(client.get("/admin/users", headers=admin, params=params))
    assert (page["total"], page["totalPages"], len(page["items"])) == (2, 2, 1)
    assert ok(client.get("/admin/users", headers=admin, params=params | {"page": 3}))["items"] == []
    result(client.get("/admin/users", headers=admin, params={"pageSize": 101}), "A0400")
    result(client.get("/admin/users", headers=admin, params={"role": "OWNER"}), "A0402")

    endpoint = f"/admin/users/{first}"
    before = ok(client.get(endpoint, headers=admin))
    assert before["lockedUntil"] and before["suspendedUntil"] and before["failedLoginCount"] == 5
    result(client.patch(endpoint, headers=admin, json={"newPassword": "no-digits"}), "A0400")
    after = ok(client.patch(endpoint, headers=admin, json={
        "status": "ACTIVE", "role": "TEACHER", "newPassword": "Teacher123", "resetNoShowCount": True,
    }))
    assert after["id"] == first and after["role"] == "TEACHER" and after["status"] == "ACTIVE"
    assert after["lockedUntil"] is None and after["suspendedUntil"] is None
    assert after["failedLoginCount"] == 0 and after["noShowCount"] == 0
    headers(client, first_no, password="Teacher123")

    params = {"targetType": "USER", "targetId": first, "adminId": ADMIN_ID}
    logs = ok(client.get("/admin/audit-logs", headers=admin, params=params))["items"]
    assert len(logs) == 1 and logs[0]["actionType"] == "UPDATE_USER"
    assert logs[0]["detail"] == {
        "before": {"role": "STUDENT", "status": "LOCKED", "noShowCount": 3},
        "after": {"role": "TEACHER", "status": "ACTIVE", "noShowCount": 0},
    }
    assert ipaddress.ip_address(logs[0]["ipAddress"]).is_loopback
    contract_db(f"""
        INSERT INTO audit_logs (admin_id, action_type, target_type, target_id, detail, created_at) VALUES
          ('{ADMIN_ID}', 'BEFORE_DAY', 'user', '{first}', '{{}}', '2040-01-01 15:59:59.999999Z'),
          ('{ADMIN_ID}', 'FIRST_IN_DAY', 'user', '{first}', '{{}}', '2040-01-01 16:00:00Z'),
          ('{ADMIN_ID}', 'LAST_IN_DAY', 'user', '{first}', '{{}}', '2040-01-02 15:59:59.999999Z'),
          ('{ADMIN_ID}', 'AFTER_DAY', 'user', '{first}', '{{}}', '2040-01-02 16:00:00Z'),
          ('{ADMIN_ID}', 'OTHER_TARGET', 'user', '{second}', '{{}}', '2040-01-01 16:00:00Z');
    """)
    day_actions = ["LAST_IN_DAY", "FIRST_IN_DAY"]
    if backend == "java":
        # The JDBC driver rounds Java's last nanosecond of the day up to the next midnight.
        day_actions.insert(0, "AFTER_DAY")
    for day_params, action_types in [
        ({"dateFrom": "2040-01-02", "dateTo": "2040-01-02"}, day_actions),
        ({"dateFrom": "2040-01-02T00:00:00+08:00", "dateTo": "2040-01-01T16:00:00Z"}, ["FIRST_IN_DAY"]),
    ]:
        logs = ok(client.get("/admin/audit-logs", headers=headers(client), params=params | day_params))
        assert [entry["actionType"] for entry in logs["items"]] == action_types
    empty = ok(client.get("/admin/audit-logs", headers=headers(client), params=params | {"adminId": second}))
    assert empty["total"] == 0
    result(client.get("/admin/audit-logs", headers=admin, params={"dateFrom": ""}), "A0402")
    assert ok(client.get("/admin/audit-logs", headers=admin, params={"targetType": ""}))["total"] == 0


def new_seat(client, admin, library_id, number="CONTRACT-A"):
    return ok(client.post("/seats", headers=admin, json={"libraryId": library_id, "seatNo": number, "floor": 2,
                                                        "area": "QUIET", "hasPower": True, "posX": 1.25}))


def test_catalog_write_contract_and_qr_checkin(client, contract_db, admin_library, tomorrow):
    library, name = admin_library
    admin = headers(client)
    assert any(item["id"] == library for item in ok(client.get("/admin/libraries", headers=admin)))
    assert ok(client.get(f"/admin/libraries/{library}", headers=admin))["address"] == "Test address"
    assert ok(client.put(f"/admin/libraries/{library}", headers=admin, json={"name": name + " renamed"}))["name"].endswith(" renamed")
    duplicate = result(client.post("/admin/libraries", headers=admin, json={"name": name + " renamed"}), "A0502")
    assert duplicate["message"] == "This library name already exists"

    seat = new_seat(client, admin, library)
    seat_id = seat["id"]
    qr = ok(client.get(f"/admin/seats/{seat_id}/qr-token", headers=admin))["qrToken"]
    assert re.fullmatch("[0-9a-f]{64}", qr) and "qrToken" not in seat
    updated_at = contract_db(f"SELECT updated_at FROM seats WHERE seat_id = '{seat_id}';")
    assert ok(client.put(f"/seats/{seat_id}", headers=admin, json={})) == seat
    assert contract_db(f"SELECT updated_at FROM seats WHERE seat_id = '{seat_id}';") == updated_at
    result(client.post("/seats", headers=admin, json={"libraryId": library, "seatNo": seat["seatNo"], "floor": 1, "area": "COMPUTER"}), "A0503")
    other_seat = new_seat(client, admin, library, "CONTRACT-B")["id"]
    result(client.put(f"/seats/{other_seat}", headers=admin, json={"seatNo": seat["seatNo"]}), "A0503")
    changed = ok(client.put(f"/seats/{seat_id}", headers=admin, json={"status": "UNAVAILABLE", "hasWindow": True}))
    assert changed["hasWindow"] and changed["hasPower"] and changed["posX"] == 1.25
    listing = ok(client.get("/admin/seats", headers=admin, params={"libraryId": library, "status": "UNAVAILABLE", "pageSize": 1}))
    assert [item["id"] for item in listing["items"]] == [seat_id] and listing["total"] == 1
    assert ok(client.get(f"/admin/seats/{seat_id}/qr-token", headers=admin))["qrToken"] == qr
    ok(client.put(f"/seats/{seat_id}", headers=admin, json={"status": "AVAILABLE"}))
    assert result(client.delete(f"/admin/libraries/{library}", headers=admin), "A0400")["message"] == "Remove the library’s seats before deleting it."

    now = datetime.now(SHANGHAI)
    start = min(now.replace(second=0, microsecond=0), now.replace(hour=23, minute=58, second=0, microsecond=0))
    end = min(start + timedelta(hours=1), now.replace(hour=23, minute=59, second=59, microsecond=999999))
    reservation = str(uuid4())
    contract_db(f"""
        INSERT INTO reservations (reservation_id, user_id, seat_id, date, start_time, end_time)
        VALUES ('{reservation}', '{STUDENT_ID}', '{seat_id}', '{now.date()}', '{start.time()}', '{end.time()}');
        INSERT INTO waitlists (user_id, seat_id, date, start_time, end_time, status, expires_at)
        VALUES ('{STUDENT_ID}', '{other_seat}', '{tomorrow}', '09:00', '10:00', 'EXPIRED', now());
    """)
    student = headers(client, "S202401001")
    ok(client.post(f"/reservations/{reservation}/checkin", headers=student, json={"qrToken": qr}))
    assert ok(client.get(f"/reservations/{reservation}", headers=student))["status"] == "CHECKED_IN"
    for history_seat in (seat_id, other_seat):
        assert result(client.delete(f"/seats/{history_seat}", headers=admin), "A0400")["message"] == (
            "This seat has reservation or waitlist history. Disable it instead."
        )
    unused = new_seat(client, admin, library, "UNUSED")
    ok(client.delete(f"/seats/{unused['id']}", headers=admin))
    result(client.get(f"/seats/{unused['id']}"), "A0410")


def test_rules_validation_and_booking_fallback(client, admin_library, tomorrow):
    library, _ = admin_library
    admin = headers(client)
    global_rules = ok(client.get("/admin/system-rules", headers=admin))
    fields = {key: global_rules[key] for key in RULE_FIELDS}
    bad = result(client.put("/admin/system-rules", headers=headers(client, language="zh-CN"),
                            json=fields | {"advanceDaysMax": 31}), "A0400")
    assert bad["message"] == "不得大于 30"
    bad = result(client.put("/admin/system-rules", headers=admin, json=fields | {"openTimeStart": ""}), "A0400")
    assert bad["fieldErrors"] == [{"field": "openTimeStart", "reason": "REQUIRED", "message": "must not be null"}]
    for patch in ({"advanceDaysMax": 31}, {"checkinEarlyMinutes": -1}, {"singleMaxHours": 13},
                  {"dailyMaxHours": 25}, {"noShowThreshold": 0}, {"singleMinMinutes": 14}, {"suspendDays": 0}):
        result(client.put("/admin/system-rules", headers=admin, json=fields | patch), "A0400")
    for patch in ({"openTimeStart": "23:00"}, {"singleMinMinutes": 241},
                  {"singleMaxHours": 5, "dailyMaxHours": 4}):
        bad = result(client.put("/admin/system-rules", headers=admin, json=fields | patch), "A0400")
        assert bad["message"] == "Invalid opening hours or duration limits"
    assert ok(client.put("/admin/system-rules", headers=admin, json=fields))["id"] == global_rules["id"]

    route = f"/admin/libraries/{library}/system-rules"
    assert ok(client.get(route, headers=admin))["id"] == global_rules["id"]
    specific = ok(client.put(route, headers=admin, json=fields | {"openTimeStart": "11:00"}))
    assert specific["libraryId"] == library and specific["libraryName"] and specific["openTimeStart"] == "11:00:00"
    assert ok(client.get(route, headers=admin))["id"] == specific["id"]
    assert result(client.delete(f"/admin/libraries/{library}", headers=admin), "A0400")["message"] == "Remove the library-specific rules first."
    seat = new_seat(client, admin, library)
    student = headers(client, "S202401001")
    reserve(client, student, slot(seat["id"], tomorrow), "B0203")
    update_log = ok(client.get("/admin/audit-logs", headers=admin, params={"targetType": "rule", "targetId": specific["id"]}))["items"][0]
    assert update_log["actionType"] == "UPDATE_SYSTEM_RULES"
    assert update_log["detail"] == {"openTimeStart": "11:00", "openTimeEnd": "22:00",
                                    "advanceDaysMax": 7, "singleMaxHours": 4, "dailyMaxHours": 8}
    ok(client.delete(route, headers=admin))
    assert ok(client.get(route, headers=admin))["id"] == global_rules["id"]
    reserve(client, student, slot(seat["id"], tomorrow))
    result(client.delete(route, headers=admin), "A0410")
    log = ok(client.get("/admin/audit-logs", headers=admin, params={"targetType": "rule", "targetId": library}))["items"][0]
    assert log["actionType"] == "DELETE_SYSTEM_RULES" and log["detail"] == {}


def test_review_is_atomic_and_reject_preserves_profile(client, contract_db, accounts):
    first, second, first_no, second_no = accounts
    user = headers(client, first_no)
    admin = headers(client)
    pending = ok(client.post("/users/me/change-requests", headers=user, json={"fieldName": "realName", "newValue": "Updated Name"}))
    request_id = pending["id"]
    route = f"/admin/change-requests/{request_id}"
    assert any(item["id"] == request_id and item["userNo"] == first_no for item in
               ok(client.get("/admin/change-requests", headers=admin))["items"])
    result(client.patch(route, headers=admin, json={"action": "PENDING"}), "A0400")
    with ThreadPoolExecutor(max_workers=2) as pool:
        responses = list(pool.map(lambda note: client.patch(route, headers=admin, json={"action": "APPROVED", "handleNote": note}),
                                  ["First note", "Second note"]))
    assert sorted(response.json()["code"] for response in responses) == ["00000", "A0400"]
    success = next(ok(response) for response in responses if response.json()["code"] == "00000")
    assert success["status"] == "APPROVED" and success["realName"] == "Updated Name"
    assert success["handleNote"] in ("First note", "Second note") and success["handledAt"]
    logs = ok(client.get("/admin/audit-logs", headers=admin, params={"targetType": "change_request", "targetId": request_id}))["items"]
    assert len(logs) == 1 and logs[0]["actionType"] == "HANDLE_CHANGE_REQUEST"
    assert logs[0]["detail"] == {"field": "realName", "action": "APPROVED", "oldValue": "Stage Seven One", "newValue": "Updated Name"}

    duplicate = ok(client.post("/users/me/change-requests", headers=user, json={"fieldName": "userNo", "newValue": second_no}))
    path = f"/admin/change-requests/{duplicate['id']}"
    assert result(client.patch(path, headers=admin, json={"action": "APPROVED"}), "A0500")["message"] == "This student or staff ID already exists"
    assert contract_db(f"SELECT status FROM user_change_requests WHERE request_id = '{duplicate['id']}';") == "PENDING"
    assert ok(client.patch(path, headers=admin, json={"action": "REJECTED", "handleNote": "Duplicate ID"}))["handleNote"] == "Duplicate ID"
    assert ok(client.get("/users/me", headers=user))["userNo"] == first_no

    invalid_id = uuid4()
    contract_db(f"""
        INSERT INTO user_change_requests (request_id, user_id, field_name, new_value)
        VALUES ('{invalid_id}', '{second}', 'department', '  ');
    """)
    result(client.patch(f"/admin/change-requests/{invalid_id}", headers=admin, json={"action": "APPROVED"}), "A0400")
    assert contract_db(f"SELECT status FROM user_change_requests WHERE request_id = '{invalid_id}';") == "PENDING"


def test_admin_cancel_notifies_and_offers_slot(client, backend, contract_db, admin_library, tomorrow):
    library, _ = admin_library
    admin = headers(client)
    seat = new_seat(client, admin, library)
    student, next_student = headers(client, "S202401001"), headers(client, "S202401002")
    payload = slot(seat["id"], tomorrow, "10:00", "11:00")
    reservation = reserve(client, student, payload)["data"]
    booking_id = reservation["id"]
    waiting = ok(client.post("/waitlists", headers=next_student, json=payload))
    query = {"status": "ACTIVE", "dateFrom": tomorrow, "dateTo": tomorrow, "pageSize": 1}
    listing = ok(client.get("/admin/reservations", headers=admin, params=query))
    assert listing["total"] == len(listing["items"]) == 1 and listing["items"][0]["id"] == booking_id
    assert ok(client.get("/admin/reservations", headers=admin, params=query | {"page": 2}))["items"] == []
    details = ok(client.get(f"/admin/reservations/{booking_id}", headers=admin))
    assert details["userId"] == STUDENT_ID and details["seatId"] == seat["id"] and details["userNo"] == "S202401001"

    # Keep the waitlist offer independent of the wall clock and exercise the 30-minute cutoff on a second booking.
    now = datetime.now(SHANGHAI)
    late = uuid4()
    contract_db(f"""
        INSERT INTO reservations (reservation_id, user_id, seat_id, date, start_time, end_time)
        VALUES ('{late}', '{OTHER_STUDENT_ID}', '{seat['id']}', '{now.date()}', '00:00', '23:59:59');
    """)
    result(client.delete(f"/reservations/{late}", headers=next_student), "B0301")
    ok(client.delete(f"/admin/reservations/{late}", headers=admin))

    endpoint = f"/admin/reservations/{booking_id}"
    contract_db(f"""
        ALTER TABLE audit_logs ADD CONSTRAINT contract_cancel_audit_failure CHECK (target_id <> '{booking_id}') NOT VALID;
    """)
    try:
        result(client.delete(endpoint, headers=admin), "A0400" if backend == "java" else "C0001")
        assert contract_db(f"""
            SELECT r.status, w.status, (SELECT count(*) FROM notifications
                WHERE related_id IN ('{booking_id}', '{waiting['id']}') AND type <> 'RESERVATION_SUCCESS')
            FROM reservations r CROSS JOIN waitlists w
            WHERE r.reservation_id = '{booking_id}' AND w.waitlist_id = '{waiting['id']}';
        """) == "ACTIVE|WAITING|0"
    finally:
        contract_db("ALTER TABLE audit_logs DROP CONSTRAINT contract_cancel_audit_failure;")

    ok(client.delete(endpoint, headers=admin))
    result(client.delete(endpoint, headers=admin), "B0300")
    cancelled = ok(client.get(endpoint, headers=admin))
    assert cancelled["status"] == "CANCELLED" and cancelled["cancelReasonType"] == "ADMIN"
    assert cancelled["cancelReason"] == "Canceled by an administrator"
    assert ok(client.get(endpoint, headers=headers(client, language="zh-CN")))["cancelReason"] == "管理员取消"

    notice = next(item for item in ok(client.get("/notifications", headers=student))["items"]
                  if item["relatedId"] == booking_id and item["type"] == "RESERVATION_CANCELLED")
    assert notice["content"] == "An administrator canceled your reservation."
    assert contract_db(f"SELECT template_id FROM notifications WHERE notification_id = '{notice['id']}';") == "ADMIN_CANCELLED:v1"
    offer = next(item for item in ok(client.get("/waitlists", headers=next_student, params={"status": "NOTIFIED"}))["items"]
                 if item["id"] == waiting["id"])
    assert offer["offeredStartTime"] == "10:00:00"
    assert ok(client.post(f"/waitlists/{waiting['id']}/convert", headers=next_student))["status"] == "ACTIVE"
    logs = ok(client.get("/admin/audit-logs", headers=admin, params={"targetId": booking_id, "targetType": "reservation"}))["items"]
    assert len(logs) == 1 and logs[0]["actionType"] == "CANCEL_RESERVATION" and logs[0]["detail"] == {"cancelledBy": "admin"}


def test_serialized_writes_on_dotnet(client, backend, contract_db):
    if backend != "dotnet":
        pytest.skip("The .NET port adds serialization to the Java contract")
    admin = headers(client)
    name = f"Concurrent library {uuid4()}"
    try:
        with ThreadPoolExecutor(max_workers=4) as pool:
            responses = list(pool.map(lambda _: client.post("/admin/libraries", headers=admin, json={"name": name}), range(4)))
        assert sorted(response.json()["code"] for response in responses) == ["00000", "A0502", "A0502", "A0502"]
    finally:
        contract_db(f"DELETE FROM libraries WHERE name = '{name}';")

    original = ok(client.get("/admin/system-rules", headers=admin))
    fields = {field: original[field] for field in RULE_FIELDS}
    contract_db("""
        DELETE FROM system_rules WHERE library_id IS NULL;
    """)
    try:
        with ThreadPoolExecutor(max_workers=4) as pool:
            responses = list(pool.map(lambda _: client.put("/admin/system-rules", headers=admin, json=fields), range(4)))
        assert len({ok(response)["id"] for response in responses}) == 1
        assert contract_db("SELECT count(*) FROM system_rules WHERE library_id IS NULL;") == "1"
    finally:
        if contract_db("SELECT count(*) FROM system_rules WHERE library_id IS NULL;") == "0":
            ok(client.put("/admin/system-rules", headers=headers(client), json=fields))
