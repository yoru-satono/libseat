"""HTTP contract regression tests; use an isolated database and Mailpit."""
import os
import re
from datetime import datetime, timedelta, timezone
from urllib.parse import urlparse, parse_qs
from uuid import uuid4


import httpx
import pytest


def ok(response):
    body = response.json()
    assert body["code"] == "00000", body
    return body["data"]


@pytest.fixture
def players(admin, anon):
    clients = []
    for _ in range(2):
        user_no = f"R{uuid4().hex[:16]}"
        ok(anon.post("/auth/register", json={"userNo": user_no, "realName": "回归测试", "email": f"{user_no}@example.test", "password": "Password123"}))
        listing = ok(admin.get("/admin/users", params={"keyword": user_no}))
        profile = next(user for user in listing["items"] if user["userNo"] == user_no)
        ok(admin.patch(f"/admin/users/{profile['id']}", json={"status": "ACTIVE"}))
        token = ok(anon.post("/auth/login", json={"userNo": user_no, "password": "Password123"}))["accessToken"]
        clients.append(httpx.Client(base_url=str(anon.base_url), headers={"Authorization": f"Bearer {token}"}))
    try:
        yield clients
    finally:
        for client in clients:
            client.close()


@pytest.fixture
def private_seat(admin):
    library = ok(admin.post("/admin/libraries", json={"name": f"api-{uuid4()}"}))
    seat = ok(admin.post("/seats", json={"libraryId": library["id"], "seatNo": "API-01", "floor": 1, "area": "QUIET", "hasWindow": True}))
    return library, seat


def test_seat_writes_require_admin(user1, private_seat):
    _, seat = private_seat
    assert user1.patch("/admin/users/" + str(uuid4()), json={}).json()["code"] == "A0301"
    for method, path in [("POST", "/seats"), ("PUT", f"/seats/{seat['id']}"), ("DELETE", f"/seats/{seat['id']}")]:
        assert user1.request(method, path, json={}).json()["code"] == "A0301"


def test_admin_seat_token_filters_and_disabled_listing(admin, anon, private_seat):
    library, seat = private_seat
    token = ok(admin.get(f"/admin/seats/{seat['id']}/qr-token"))["qrToken"]
    assert re.fullmatch("[0-9a-f]{64}", token)
    public = ok(anon.get(f"/seats/{seat['id']}"))
    assert "qrToken" not in public
    filtered = ok(anon.get("/seats", params={"libraryId": library["id"], "hasWindow": True}))
    assert [s["id"] for s in filtered["items"]] == [seat["id"]]
    assert ok(anon.get("/seats", params={"libraryId": library["id"], "hasWindow": False}))["items"] == []
    ok(admin.put(f"/seats/{seat['id']}", json={"status": "UNAVAILABLE"}))
    assert ok(anon.get("/seats", params={"libraryId": library["id"]}))["items"] == []
    assert ok(admin.get("/admin/seats", params={"libraryId": library["id"], "status": "UNAVAILABLE"}))["items"][0]["id"] == seat["id"]


def test_rules_scope_and_audit_dates(admin, private_seat):
    library, _ = private_seat
    fields = ["openTimeStart", "openTimeEnd", "advanceDaysMax", "singleMinMinutes", "singleMaxHours", "dailyMaxHours", "checkinEarlyMinutes", "checkinLateMinutes", "noShowThreshold", "suspendDays"]
    global_rules = ok(admin.get("/admin/system-rules"))
    data = {field: global_rules[field] for field in fields}
    invalid = {**data, "openTimeStart": "22:00", "openTimeEnd": "08:00"}
    assert admin.put("/admin/system-rules", json=invalid).json()["code"] == "A0400"
    route = f"/admin/libraries/{library['id']}/system-rules"
    ok(admin.put(route, json=data))
    assert ok(admin.get(route))["libraryId"] == library["id"]
    ok(admin.delete(route))
    assert ok(admin.get(route))["libraryId"] is None
    day = datetime.now(timezone(timedelta(hours=8))).date().isoformat()
    assert "items" in ok(admin.get("/admin/audit-logs", params={"dateFrom": day, "dateTo": day}))
    assert admin.patch(f"/admin/change-requests/{uuid4()}", json={"action": "PENDING"}).json()["code"] == "A0400"


def test_checkout_http_contract(admin, players, anon, private_seat):
    user1, user2 = players
    library, seat = private_seat
    # Allow the test at any daytime hour, without changing global rules.
    rules = ok(admin.get("/admin/system-rules"))
    fields = ["advanceDaysMax", "singleMinMinutes", "singleMaxHours", "dailyMaxHours", "checkinEarlyMinutes", "checkinLateMinutes", "noShowThreshold", "suspendDays"]
    payload = {field: rules[field] for field in fields}
    payload.update(openTimeStart="00:00", openTimeEnd="23:59", singleMinMinutes=15, checkinEarlyMinutes=60)
    ok(admin.put(f"/admin/libraries/{library['id']}/system-rules", json=payload))
    start = (datetime.now(timezone(timedelta(hours=8))) + timedelta(minutes=1)).replace(second=0, microsecond=0)
    end = start + timedelta(minutes=30)
    if start.date() != end.date():
        start = datetime.combine(end.date(), datetime.min.time(), tzinfo=start.tzinfo) + timedelta(minutes=1)
        end = start + timedelta(minutes=30)
    slot = {"seatId": seat["id"], "date": start.date().isoformat(), "startTime": start.strftime("%H:%M"), "endTime": end.strftime("%H:%M")}
    r = ok(user1.post("/reservations", json=slot))
    endpoint = f"/reservations/{r['id']}/checkout"
    assert anon.post(endpoint).json()["code"] == "A0100"
    assert user2.post(endpoint).json()["code"] == "A0301"
    assert user1.post(endpoint).json()["code"] == "B0700"
    token = ok(admin.get(f"/admin/seats/{seat['id']}/qr-token"))["qrToken"]
    assert ok(user1.post(f"/reservations/{r['id']}/checkin", json={"qrToken": token})) is None
    done = ok(user1.post(endpoint))
    assert done["status"] == "COMPLETED" and done["completedAt"]
    assert done["startTime"] == r["startTime"] and done["endTime"] == r["endTime"]
    assert ok(user1.post(endpoint))["completedAt"] == done["completedAt"]
    assert ok(user2.post("/reservations", json=slot))["status"] == "ACTIVE"


def test_admin_cancel_notifies_and_converts_waitlist(admin, players, private_seat):
    user1, user2 = players
    _, seat = private_seat
    day = (datetime.now(timezone(timedelta(hours=8))) + timedelta(days=1)).date().isoformat()
    slot = {"seatId": seat["id"], "date": day, "startTime": "10:00", "endTime": "11:00"}
    reservation = ok(user1.post("/reservations", json=slot))
    waiting = ok(user2.post("/waitlists", json=slot))
    ok(admin.delete(f"/admin/reservations/{reservation['id']}"))
    entries = ok(user2.get("/waitlists", params={"status": "NOTIFIED"}))["items"]
    entry = next(item for item in entries if item["id"] == waiting["id"])
    assert entry["offeredStartTime"] == "10:00:00"
    assert ok(user2.post(f"/waitlists/{waiting['id']}/convert"))["status"] == "ACTIVE"
    assert user2.post(f"/waitlists/{waiting['id']}/convert").json()["code"] == "A0400"


@pytest.mark.parametrize("path", ["/seats", "/reservations", "/notifications", "/waitlists", "/users/me/change-requests"])
def test_pagination_limits_are_business_errors(user1, path):
    assert user1.get(path, params={"page": 0}).json()["code"] == "A0400"
    assert user1.get(path, params={"pageSize": 101}).json()["code"] == "A0400"


def test_mail_links_and_email_tokens_are_bound_to_target(anon):
    mailpit = os.getenv("MAILPIT_BASE_URL", "http://localhost:8025")
    suffix = uuid4().hex[:12]
    mailbox = f"activate-{suffix}@example.test"
    user_no = f"T{suffix}"
    ok(anon.post("/auth/register", json={"userNo": user_no, "realName": "API测试", "email": mailbox, "password": "Password123"}))

    def email_link(address):
        messages = httpx.get(f"{mailpit}/api/v1/search", params={"query": f"to:{address}"}).json()["messages"]
        assert messages
        message = httpx.get(f"{mailpit}/api/v1/message/{messages[0]['ID']}").json()
        return re.search(r"https?://[^\s]+", message["Text"])[0]

    link = email_link(mailbox)
    assert urlparse(link).path == "/activate"
    ok(anon.post("/auth/activate", json={"token": parse_qs(urlparse(link).query)["token"][0]}))
    login = ok(anon.post("/auth/login", json={"userNo": user_no, "password": "Password123"}))
    with httpx.Client(base_url=str(anon.base_url), headers={"Authorization": f"Bearer {login['accessToken']}"}) as client:
        first, second = f"first-{suffix}@example.test", f"second-{suffix}@example.test"
        ok(client.patch("/users/me", json={"email": first}))
        old_link = email_link(first)
        assert urlparse(old_link).path == "/email/confirm"
        ok(client.patch("/users/me", json={"email": second}))
        token = parse_qs(urlparse(old_link).query)["token"][0]
        assert anon.post("/auth/email/confirm", json={"token": token}).json()["code"] == "A0202"
        new_token = parse_qs(urlparse(email_link(second)).query)["token"][0]
        ok(anon.post("/auth/email/confirm", json={"token": new_token}))
        assert ok(client.get("/users/me"))["email"] == second


def test_activation_cannot_unlock_admin_block_and_does_not_consume_token(admin, anon):
    suffix = uuid4().hex[:12]
    user_no, address = f"K{suffix}", f"locked-{suffix}@example.test"
    ok(anon.post("/auth/register", json={"userNo": user_no, "realName": "封禁激活回归", "email": address, "password": "Password123"}))
    mailpit = os.getenv("MAILPIT_BASE_URL", "http://localhost:8025")
    messages = httpx.get(f"{mailpit}/api/v1/search", params={"query": f"to:{address}"}).json()["messages"]
    assert messages
    message = httpx.get(f"{mailpit}/api/v1/message/{messages[0]['ID']}").json()
    link = re.search(r"https?://[^\s]+", message["Text"])[0]
    token = parse_qs(urlparse(link).query)["token"][0]
    profile = next(row for row in ok(admin.get("/admin/users", params={"keyword": user_no}))["items"] if row["userNo"] == user_no)
    ok(admin.patch(f"/admin/users/{profile['id']}", json={"status": "LOCKED"}))
    assert anon.post("/auth/activate", json={"token": token}).json()["code"] == "A0601"
    blocked = ok(admin.get(f"/admin/users/{profile['id']}"))
    assert blocked["status"] == "LOCKED" and blocked["emailVerifiedAt"] is None
    ok(admin.patch(f"/admin/users/{profile['id']}", json={"status": "INACTIVE"}))
    ok(anon.post("/auth/activate", json={"token": token}))
    assert ok(anon.post("/auth/login", json={"userNo": user_no, "password": "Password123"}))["accessToken"]
