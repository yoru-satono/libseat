import os
import re
from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4

import httpx
import pytest

from http_contract import bearer, login, result

PASSWORD = "Contract123"
RESET_PASSWORD = "ChangedPassword456"
ENGLISH = {"Accept-Language": "en-US"}
CHINESE = {"Accept-Language": "zh-CN"}


@pytest.fixture
def mailpit():
    with httpx.Client(base_url=os.getenv("MAILPIT_BASE_URL", "http://127.0.0.1:18025")) as inbox:
        yield inbox


def messages(mailpit, email):
    response = mailpit.get("/api/v1/search", params={"query": f"to:{email}"})
    return response.raise_for_status().json()["messages"] or []


def read_token(mailpit, email, subject, path, greeting):
    match = next((entry for entry in messages(mailpit, email) if entry["Subject"] == subject), None)
    assert match is not None, f"Expected mail with subject {subject!r}"
    response = mailpit.get(f"/api/v1/message/{match['ID']}").raise_for_status().json()
    text = response["Text"]
    assert greeting in text
    assert "24" in text
    token = re.search(rf"{re.escape(path)}\?token=([A-Za-z0-9_-]{{64}})(?=\s|$)", text)
    assert token is not None, f"Expected a token link for {path}"
    return token[1]


@pytest.fixture
def account_payload(contract_db):
    user_numbers = []

    def create():
        user_no = "C" + uuid4().hex[:17]
        user_numbers.append(user_no)
        return {
            "userNo": user_no,
            "realName": "契约测试",
            "password": PASSWORD,
            "email": f"{user_no.lower()}@example.test",
        }

    yield create

    numbers = ", ".join(f"'{number}'" for number in user_numbers)
    if numbers:
        contract_db(f"""
            DELETE FROM user_change_requests WHERE user_id IN (SELECT user_id FROM users WHERE user_no IN ({numbers}));
            DELETE FROM users WHERE user_no IN ({numbers});
        """)


def register(client, mailpit, payload):
    result(client.post("/auth/register", json=payload, headers=ENGLISH), "00000")
    return read_token(mailpit, payload["email"], "Activate your LibSeat account", "/activate", "Hello 契约测试")


def activate(client, token, code="00000", headers=ENGLISH):
    return result(client.post("/auth/activate", json={"token": token}, headers=headers), code)


def active_account(client, mailpit, account_payload):
    payload = account_payload()
    activate(client, register(client, mailpit, payload))
    return payload


def test_registration_activation_and_validation(client, contract_db, mailpit, account_payload):
    user = account_payload()
    for headers, translated in [(ENGLISH, "Password must contain letters and numbers"),
                                (CHINESE, "密码必须包含字母和数字")]:
        invalid = result(client.post("/auth/register",
            json=user | {"userNo": "", "email": "invalid", "password": "short"}, headers=headers), "A0400")
        failures = {(error["field"], error["reason"]): error for error in invalid["fieldErrors"]}
        assert failures["password", "INVALID_FORMAT"]["message"] == translated
        assert failures["password", "SIZE_OUT_OF_RANGE"]["details"] == {"minLength": 8, "maxLength": 100}
        assert ("email", "INVALID_FORMAT") in failures
        assert ("userNo", "REQUIRED") in failures

    result(client.post("/auth/register", content="{", headers=ENGLISH | {"Content-Type": "application/json"}), "A0402")
    result(client.post("/auth/register", json=user | {"password": "Az1" + "密" * 24}), "A0402")

    token = register(client, mailpit, user)
    assert result(client.post("/auth/register", json=user, headers=ENGLISH), "A0500")["message"] == (
        "This student or staff ID already exists"
    )
    duplicate = account_payload() | {"email": user["email"]}
    assert result(client.post("/auth/register", json=duplicate, headers=CHINESE), "A0501")["message"] == "邮箱已被注册"
    login(client, user["userNo"], PASSWORD, "A0603")

    wrong_kind = client.post("/auth/email/confirm", json={"token": token})
    result(wrong_kind, "A0202")
    contract_db(f"UPDATE email_tokens SET expires_at = now() - interval '1 second' WHERE token = '{token}'")
    assert activate(client, token, "A0201")["message"] == "Token expired"
    contract_db(f"UPDATE email_tokens SET expires_at = now() + interval '1 hour' WHERE token = '{token}'")

    contract_db(f"UPDATE users SET locked_until = now() + interval '1 minute' WHERE user_no = '{user['userNo']}'")
    activate(client, token, "A0601")
    contract_db(f"UPDATE users SET locked_until = NULL WHERE user_no = '{user['userNo']}'")
    with ThreadPoolExecutor(max_workers=2) as pool:
        codes = list(pool.map(lambda _: client.post("/auth/activate", json={"token": token}).json()["code"], range(2)))
    assert sorted(codes) == ["00000", "A0202"]
    headers = bearer(login(client, user["userNo"], PASSWORD)["accessToken"])
    profile = result(client.get("/users/me", headers=headers), "00000")["data"]
    assert (profile["role"], profile["status"], profile["email"]) == ("STUDENT", "ACTIVE", user["email"])


def test_reset_password_and_profile_language(client, mailpit, account_payload):
    user = active_account(client, mailpit, account_payload)
    session = bearer(login(client, user["userNo"], PASSWORD)["accessToken"])
    profile = result(client.patch("/users/me", headers=session, json={"preferredLocale": "zh-CN", "phone": "5551234"}),
                     "00000")["data"]
    assert (profile["preferredLocale"], profile["phone"]) == ("zh-CN", "5551234")
    result(client.patch("/users/me", headers=session, json={"preferredLocale": "fr"}), "A0400")

    missing = account_payload()["email"]
    replies = []
    for email in (missing, user["email"]):
        reply = result(client.post("/auth/password/reset-request", json={"email": email}, headers=ENGLISH), "00000")
        replies.append((reply["code"], reply["message"], reply["data"]))
    assert replies[0] == replies[1]
    assert messages(mailpit, missing) == []
    token = read_token(mailpit, user["email"], "重置图书馆账号密码", "/reset-password", "您好 契约测试")
    payload = {"token": token, "newPassword": RESET_PASSWORD}
    result(client.post("/auth/password/reset", json=payload), "00000")
    result(client.post("/auth/password/reset", json=payload), "A0202")
    result(client.get("/users/me", headers=session), "00000")
    login(client, user["userNo"], PASSWORD, "A0600")
    session = bearer(login(client, user["userNo"], RESET_PASSWORD)["accessToken"])

    body = {"newPassword": PASSWORD, "oldPassword": "wrong"}
    result(client.patch("/users/me", headers=session, json=body), "A0600")
    result(client.patch("/users/me", headers=session, json=body | {"oldPassword": RESET_PASSWORD}), "00000")
    login(client, user["userNo"], PASSWORD)


def test_email_change_uses_latest_token_and_rechecks_uniqueness(client, contract_db, mailpit, account_payload):
    user = active_account(client, mailpit, account_payload)
    session = bearer(login(client, user["userNo"], PASSWORD)["accessToken"])
    old_target, new_target = (account_payload()["email"] for _ in range(2))
    subject = "Confirm your new LibSeat email address"
    target_tokens = []
    for target in (old_target, new_target):
        response = result(client.patch("/users/me", headers=session | CHINESE,
            json={"email": target, "preferredLocale": "en-US"}), "00000")
        assert response["data"]["email"] == user["email"]
        target_tokens.append(read_token(mailpit, target, subject, "/email/confirm", "Hello 契约测试"))

    stale, current = target_tokens
    result(client.post("/auth/email/confirm", json={"token": stale}), "A0202")
    competitor = account_payload()
    result(client.post("/auth/register", json=competitor | {"email": new_target}), "00000")
    result(client.post("/auth/email/confirm", json={"token": current}), "A0501")
    contract_db(f"DELETE FROM users WHERE user_no = '{competitor['userNo']}'")
    result(client.post("/auth/email/confirm", json={"token": current}), "00000")
    result(client.post("/auth/email/confirm", json={"token": current}), "A0202")
    assert result(client.get("/users/me", headers=session), "00000")["data"]["email"] == new_target


def test_change_requests_are_serialized_and_paginated(client, mailpit, account_payload):
    user = active_account(client, mailpit, account_payload)
    headers = bearer(login(client, user["userNo"], PASSWORD)["accessToken"]) | ENGLISH
    other = bearer(login(client, "S202401002", "password")["accessToken"])
    path = "/users/me/change-requests"
    other_items = result(client.get(path, headers=other), "00000")["data"]["items"]
    result(client.get(path), "A0100")
    result(client.get(path, params={"pageSize": 101}, headers=headers), "A0400")
    unsupported = client.post(path, json={"fieldName": "phone", "newValue": "1"}, headers=headers)
    assert result(unsupported, "A0402")["message"] == "This field cannot be edited: phone"
    result(client.post(path, json={"fieldName": "department", "newValue": "x" * 101}, headers=headers), "A0400")

    with ThreadPoolExecutor(max_workers=2) as pool:
        responses = list(pool.map(lambda _: client.post(path, headers=headers,
            json={"fieldName": "department", "newValue": "Physics"}).json(), range(2)))
    pending, duplicate = sorted(responses, key=lambda response: response["code"])
    assert pending["code"] == "00000"
    assert pending["data"]["oldValue"] is None and pending["data"]["status"] == "PENDING"
    assert duplicate["code"] == "A0400" and duplicate["reason"] == "CHANGE_REQUEST_ALREADY_PENDING"
    assert duplicate["message"] == "There is already a pending request for this field."
    later = result(client.post(path, json={"fieldName": "realName", "newValue": "New Name"}, headers=headers), "00000")
    assert later["data"]["oldValue"] == user["realName"]
    for page, expected in [(1, later["data"]["id"]), (2, pending["data"]["id"]), (3, None)]:
        data = result(client.get(path, params={"page": page, "pageSize": 1}, headers=headers), "00000")["data"]
        assert (data["page"], data["pageSize"], data["total"], data["totalPages"]) == (page, 1, 2, 2)
        assert [item["id"] for item in data["items"]] == ([expected] if expected else [])
    assert result(client.get(path, headers=other), "00000")["data"]["items"] == other_items
