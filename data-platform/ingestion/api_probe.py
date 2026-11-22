"""Real HTTP source changes; restricted to the verifier's local backend/Mailpit."""
from datetime import datetime, timedelta
import json
import re
import secrets
import time
from urllib.request import Request, urlopen
from uuid import uuid4
from zoneinfo import ZoneInfo

from .config import Config, connect
from .demo import source_admin
from .runner import Runner


def request(path, data=None, token=None, *, mail=False, method=None):
    base = "http://127.0.0.1:18025" if mail else "http://127.0.0.1:18081/api/v1"
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer "+token
    req = Request(base+path, data=json.dumps(data).encode() if data is not None else None,
                  headers=headers, method=method)
    with urlopen(req, timeout=10) as response:
        result = json.load(response)
    if not mail:
        if result.get("code") != "00000":
            raise ValueError("API probe failed: "+str(result.get("code")))
        return result.get("data")
    return result


def account(label=None, password=None):
    label = label or "M1"+uuid4().hex[:12]
    email = label.lower()+"@example.invalid"
    password = password or "M1"+secrets.token_urlsafe(18)+"9"
    request("/auth/register", {"userNo": label, "realName": "M1 API synthetic", "email": email, "password": password})
    deadline = time.monotonic()+30
    activation = None
    while time.monotonic() < deadline and not activation:
        messages = request("/api/v1/messages?limit=100", mail=True)
        for item in messages.get("messages", []):
            if any(to.get("Address", "").lower() == email.lower() for to in item.get("To", [])):
                message = request("/api/v1/message/"+item["ID"], mail=True)
                match = re.search(r"[?&]token=([A-Za-z0-9_-]+)", message.get("Text", "")+message.get("HTML", ""))
                if match:
                    activation = match[1]
                    break
        if not activation:
            time.sleep(0.25)
    if not activation:
        raise ValueError("Local activation mail was not received")
    request("/auth/activate", {"token": activation})
    return request("/auth/login", {"userNo": label, "password": password})["accessToken"]


def main():
    config = Config.from_env()
    if not config.source_id.startswith("libseat-verify-"):
        raise ValueError("API probe requires dedicated verifier source")
    owner, guest = account(), account()
    library_id, seat_id = uuid4(), uuid4()
    with source_admin(config) as c:
        c.execute("insert into libraries(library_id,name) values (%s,'API probe')", (library_id,))
        c.execute("insert into seats(seat_id,library_id,seat_no,floor,area,qr_token) values (%s,%s,'API-1',1,'QUIET',%s)", (seat_id, library_id, secrets.token_hex(32)))
    day = (datetime.now(ZoneInfo("Asia/Shanghai"))+timedelta(days=1)).date().isoformat()
    slot = {"seatId": str(seat_id), "date": day, "startTime": "10:00", "endTime": "11:00"}
    reservation = request("/reservations", slot, owner)
    queued = request("/waitlists", slot, guest)
    Runner(config).run(mode="incremental")
    with connect(config.target) as c:
        assert c.execute("select status from ods.reservations where reservation_id=%s", (reservation["id"],)).fetchone()[0] == "ACTIVE"
    request("/reservations/"+reservation["id"], {}, owner, method="DELETE")
    converted = request("/waitlists/"+queued["id"]+"/convert", {}, guest)
    Runner(config).run(mode="incremental")
    with connect(config.target) as c:
        assert c.execute("select status from ods.reservations where reservation_id=%s", (reservation["id"],)).fetchone()[0] == "CANCELLED"
        assert c.execute("select status from ods.reservations where reservation_id=%s", (converted["id"],)).fetchone()[0] == "ACTIVE"
        assert c.execute("select status from ods.waitlists where waitlist_id=%s", (queued["id"],)).fetchone()[0] == "CONVERTED"
    assert Runner(config).run("reconcile")["differences"] == 0
    print(json.dumps({"api_probe": "passed", "business_date": day,
                      "checks": ["register", "mailpit_activation", "login", "create", "cancel", "waitlist_convert", "ods_reconcile"]}))


if __name__ == "__main__":
    main()
