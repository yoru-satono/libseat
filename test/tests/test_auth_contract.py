import base64
import json
import time
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime

import pytest


STUDENT = "S202401001"
LOCK_TEST_STUDENT = "S202401002"
ADMIN = "A000001"
QR_URL = "/admin/seats/c0000000-0000-0000-0000-000000000001/qr-token"


def result(response, code):
    context = f"{response.request.method} {response.request.url}"
    assert response.status_code == 200, context
    assert response.headers["content-type"].startswith("application/json"), context
    body = response.json()
    assert body["code"] == code, (context, body["code"])
    assert isinstance(body["message"], str), context
    assert datetime.fromisoformat(body["timestamp"]).utcoffset() is not None, context
    if code != "00000":
        assert body["data"] is None, context
    return body


def login(client, user_no=STUDENT, password="password", code="00000"):
    return result(client.post("/auth/login", json={"userNo": user_no, "password": password}), code)["data"]


def bearer(token):
    return {"Authorization": f"Bearer {token}"}


def expiry(token):
    payload = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))["exp"]


def test_login_profile_refresh_and_stateless_logout(client):
    tokens = login(client)
    assert set(tokens) == {"accessToken", "refreshToken", "expiresIn"}
    assert type(tokens["expiresIn"]) is int and tokens["expiresIn"] > 0
    profile = result(client.get("/users/me", headers=bearer(tokens["accessToken"])), "00000")["data"]
    assert set(profile) == {
        "id", "userNo", "realName", "email", "phone", "department", "role", "status",
        "noShowCount", "lastLoginAt", "createdAt", "preferredLocale",
    }
    assert (profile["userNo"], profile["role"], profile["status"]) == (STUDENT, "STUDENT", "ACTIVE")
    assert profile["preferredLocale"] is None
    assert datetime.fromisoformat(profile["lastLoginAt"]).utcoffset() is not None
    new_tokens = result(client.post("/auth/refresh", json={"refreshToken": tokens["refreshToken"]}), "00000")["data"]
    headers = bearer(new_tokens["accessToken"])
    assert result(client.post("/auth/logout", headers=headers), "00000")["data"] is None
    assert result(client.get("/users/me", headers=headers), "00000")["data"]["id"] == profile["id"]


@pytest.mark.parametrize(("user_no", "code"), [("NO-SUCH-USER", "A0600"), ("S202401003", "A0603"), ("S202401004", "A0601")])
def test_restricted_accounts(client, user_no, code):
    login(client, user_no, code=code)


def test_suspended_account_can_sign_in(client):
    tokens = login(client, "S202401005")
    assert result(client.get("/users/me", headers=bearer(tokens["accessToken"])), "00000")["data"]["status"] == "SUSPENDED"


def test_auth_validation(client):
    for path, payload, field in (
        ("/auth/login", {"userNo": STUDENT}, "password"),
        ("/auth/login", {"userNo": "  ", "password": "password"}, "userNo"),
        ("/auth/refresh", {}, "refreshToken"),
    ):
        body = result(client.post(path, json=payload, headers={"Accept-Language": "en-US"}), "A0400")
        assert body["fieldErrors"] == [{"field": field, "reason": "REQUIRED", "message": "must not be blank"}]
    result(client.post("/auth/login", content="{", headers={"Content-Type": "application/json"}), "A0402")


def test_bearer_and_refresh_types(client):
    tokens = login(client)
    result(client.get("/users/me"), "A0100")
    result(client.post("/auth/logout"), "A0100")
    result(client.get("/users/me", headers=bearer("malformed")), "A0202")
    result(client.get("/users/me", headers=bearer(tokens["refreshToken"])), "A0202")
    result(client.post("/auth/refresh", json={"refreshToken": tokens["accessToken"]}), "A0202")
    result(client.get(QR_URL, headers=bearer(tokens["accessToken"])), "A0301")


def test_existing_session_observes_role_and_account_changes(client, contract_db):
    tokens = login(client, ADMIN)
    headers = bearer(tokens["accessToken"])
    try:
        assert result(client.get(QR_URL, headers=headers), "00000")["data"] == {"qrToken": "0" * 63 + "1"}
        contract_db("UPDATE users SET role = 'STUDENT' WHERE user_no = 'A000001';")
        result(client.get(QR_URL, headers=headers), "A0301")
        assert result(client.get("/users/me", headers=headers), "00000")["data"]["role"] == "STUDENT"
        contract_db("UPDATE users SET status = 'INACTIVE' WHERE user_no = 'A000001';")
        result(client.get("/users/me", headers=headers), "A0603")
        result(client.post("/auth/refresh", json={"refreshToken": tokens["refreshToken"]}), "A0603")
    finally:
        contract_db("UPDATE users SET role = 'ADMIN', status = 'ACTIVE' WHERE user_no = 'A000001';")


def test_failed_login_transaction(client, contract_db):
    user_id = "(SELECT user_id FROM users WHERE user_no = 'S202401002')"
    notification = f"user_id = {user_id} AND template_id = 'ACCOUNT_LOCKED:v1'"
    try:
        login(client, LOCK_TEST_STUDENT, "wrong", code="A0600")
        assert contract_db(f"SELECT failed_login_count FROM users WHERE user_id = {user_id};") == "1"
        login(client, LOCK_TEST_STUDENT)
        assert contract_db(f"SELECT failed_login_count FROM users WHERE user_id = {user_id};") == "0"
        with ThreadPoolExecutor(max_workers=5) as executor:
            attempts = [executor.submit(login, client, LOCK_TEST_STUDENT, "wrong", "A0600") for _ in range(5)]
            for attempt in attempts:
                attempt.result()
        login(client, LOCK_TEST_STUDENT, code="A0601")
        assert contract_db(f"""
            SELECT failed_login_count = 0 AND locked_until BETWEEN now() + interval '29 minutes'
            AND now() + interval '30 minutes' FROM users WHERE user_id = {user_id};
        """) == "t"
        assert contract_db(f"SELECT template_args FROM notifications WHERE {notification};") == '{"minutes": "30", "attempts": "5"}'
    finally:
        contract_db(f"""
            UPDATE users SET failed_login_count = 0, locked_until = NULL WHERE user_id = {user_id};
            DELETE FROM notifications WHERE {notification};
        """)


def test_token_expiry(client):
    tokens = login(client)
    access_expiry = expiry(tokens["accessToken"])
    refresh_expiry = expiry(tokens["refreshToken"])
    assert 0 < refresh_expiry - time.time() <= 30, "Start the backends with the short JWT lifetimes in README.md"
    assert access_expiry < refresh_expiry
    time.sleep(max(0, access_expiry - time.time()) + 0.15)
    result(client.get("/users/me", headers=bearer(tokens["accessToken"])), "A0201")
    result(client.post("/auth/refresh", json={"refreshToken": tokens["refreshToken"]}), "00000")
    time.sleep(max(0, refresh_expiry - time.time()) + 0.15)
    result(client.post("/auth/refresh", json={"refreshToken": tokens["refreshToken"]}), "A0202")
