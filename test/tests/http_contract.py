from datetime import datetime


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


def login(client, user_no="S202401001", password="password", code="00000"):
    return result(client.post("/auth/login", json={"userNo": user_no, "password": password}), code)["data"]


def bearer(token):
    return {"Authorization": f"Bearer {token}"}
