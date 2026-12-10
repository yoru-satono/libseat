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


STUDENT_ID = "b0000000-0000-0000-0000-000000000011"
OTHER_STUDENT_ID = "b0000000-0000-0000-0000-000000000012"


def slot(seat_id, date, start="09:00", end="10:00"):
    return {"seatId": seat_id, "date": date.isoformat(), "startTime": start, "endTime": end}


def reserve(client, headers, payload, code="00000"):
    return result(client.post("/reservations", headers=headers, json=payload), code)
