import sys

import httpx


def ok(response):
    body = response.raise_for_status().json()
    assert body["code"] == "00000", (str(response.request.url), body["code"], body["message"])
    return body["data"]


with httpx.Client(base_url=sys.argv[1], timeout=10, headers={"Accept-Language": "en-US"}) as client:
    assert ok(client.get("/seats"))["total"] > 0
    auth = ok(client.post("/auth/login", json={"userNo": "A000001", "password": "password"}))
    headers = {"Authorization": "Bearer " + auth["accessToken"]}
    assert ok(client.get("/users/me", headers=headers))["role"] == "ADMIN"
    route = "/admin/ai/reports/d1230000-0000-0000-0000-000000000001"
    report = ok(client.get(route, headers=headers))
    assert report["locale"] == "zh-CN" and report["status"] == "FAILED"
    assert report["templateVersion"] == "weekly-online-v1" and report["document"] is None
    assert client.get(route + "/pdf", headers=headers).json()["code"] == "A0400"
    exported = client.get("/admin/reservations/export", headers=headers).raise_for_status()
    assert exported.content.startswith(b"PK")
print("Upgraded database authentication, catalog, legacy report and Excel export passed")
