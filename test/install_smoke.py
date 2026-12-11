"""Exercise a schema-only installation through the public Nginx origin."""

import json
import os
import re
import secrets
import subprocess
import sys
import time
from datetime import datetime, timedelta
from pathlib import Path
from uuid import uuid4
from zoneinfo import ZoneInfo

import httpx


phase, backend, state_file = sys.argv[1:]
state_file = Path(state_file)
origin = os.environ["LIBSEAT_FRONTEND_URL"]
mailbox = "http://127.0.0.1:" + os.environ["LIBSEAT_MAILPIT_HTTP_PORT"]


def data(response):
    value = response.raise_for_status().json()
    assert value["code"] == "00000", (str(response.request.url), value["code"], value["message"])
    return value["data"]


def promote(user_no):
    subprocess.run(["scripts/install.sh", backend, "exec", "-T", "db", "psql", "-U", "libseat", "-d", "libseat",
                    "-Xq", "-v", "ON_ERROR_STOP=1", "-v", f"admin_no={user_no}"],
                   input="UPDATE users SET role='ADMIN' WHERE user_no=:'admin_no' AND status='ACTIVE';\n",
                   text=True, check=True)


def verify_pdf(api, headers, id):
    response = api.get(f"/admin/ai/reports/{id}/pdf", headers=headers).raise_for_status()
    assert response.headers["content-type"].startswith("application/pdf") and response.content.startswith(b"%PDF-")
    assert id in response.headers["content-disposition"]


with httpx.Client(base_url=origin + "/api/v1", headers={"Accept-Language": "en-US"}, timeout=10) as api:
    if phase == "bootstrap":
        page = httpx.get(origin + "/login").raise_for_status()
        asset = re.search(r'<script[^>]+src="(/assets/[^"]+)"', page.text)
        assert asset and httpx.get(origin + asset[1]).raise_for_status().content
        assert api.post("/auth/login", json={"userNo": "A000001", "password": "password"}).json()["code"] == "A0600"
        assert data(api.get("/seats"))["total"] == 0
        user = "C" + uuid4().hex[:16]
        email = f"{user.lower()}@example.test"
        password = "Smoke" + secrets.token_hex(12) + "7"
        data(api.post("/auth/register", json={"userNo": user, "realName": "Install smoke", "email": email, "password": password}))
        with httpx.Client(base_url=mailbox, timeout=5) as mail:
            for attempt in range(30):
                inbox = mail.get("/api/v1/search", params={"query": f"to:{email}"}).raise_for_status().json()["messages"]
                if inbox:
                    break
                time.sleep(0.2)
            assert inbox, "Activation email did not arrive"
            message = mail.get("/api/v1/message/" + inbox[0]["ID"]).raise_for_status().json()["Text"]
            match = re.search(re.escape(origin) + r"/activate\?token=([\w-]+)", message)
            assert match, "Mail links must use the published frontend origin"
            assert httpx.get(match[0]).raise_for_status().headers["content-type"].startswith("text/html")
            data(api.post("/auth/activate", json={"token": match[1]}))
        promote(user)
        state = {"userNo": user, "password": password}
    else:
        state = json.loads(state_file.read_text())

    token = data(api.post("/auth/login", json={key: state[key] for key in ("userNo", "password")}))["accessToken"]
    auth = {"Authorization": "Bearer " + token}
    assert data(api.get("/users/me", headers=auth))["role"] == "ADMIN"
    flags = data(api.get("/admin/ai/status", headers=auth))

    if phase == "bootstrap":
        assert not flags["enabled"] and not flags["analyticsEnabled"]
        library = data(api.post("/admin/libraries", headers=auth, json={"name": "Install smoke library"}))
        seat = data(api.post("/seats", headers=auth, json={"libraryId": library["id"], "seatNo": "SMOKE-01", "floor": 1, "area": "QUIET"}))
        day = datetime.now(ZoneInfo("Asia/Shanghai")).date() + timedelta(days=1)
        reservation = data(api.post("/reservations", headers=auth, json={"seatId": seat["id"], "date": str(day),
                                                                         "startTime": "09:00", "endTime": "10:00"}))
        state.update(library=library["id"], reservation=reservation["id"])
        export = api.get("/reservations/export", headers=auth).raise_for_status()
        assert export.content.startswith(b"PK") and ".xlsx" in export.headers["content-disposition"]
    else:
        assert flags["enabled"] and flags["analyticsEnabled"] and flags["analyticsMode"] == "online"
        assert data(api.get(f"/reservations/{state['reservation']}", headers=auth))["id"] == state["reservation"]
        assert any(row["id"] == state["library"] for row in data(api.get("/admin/analytics/filters", headers=auth))["libraries"])
        if phase == "features":
            created = data(api.post("/admin/ai/reports", headers=auth, json={"requestId": str(uuid4())}))
            id = created["id"]
            for attempt in range(40):
                report = data(api.get(f"/admin/ai/reports/{id}", headers=auth))
                if report["status"] != "GENERATING":
                    break
                time.sleep(0.25)
            assert report["status"] == "READY", report["failureCode"]
            state["report"] = id
        verify_pdf(api, auth, state["report"])

    state_file.write_text(json.dumps(state))
    print(f"{backend} install smoke {phase} passed")
