"""Curated golden inputs and HAND-WRITTEN expectations for future M2 models.

No metric calculator lives here. Counts, seconds and rate inputs are explicitly
supplied by each scenario rather than derived from reservation records.
"""

from copy import deepcopy
import json
from pathlib import Path
from uuid import UUID, uuid5

ROOT = Path(__file__).resolve().parents[1]
BUSINESS_DATE = "2026-11-19"
NAMESPACE = UUID("3c3b1be0-0643-5d9e-b56f-dc0dc08160b2")


def uid(label):
    return str(uuid5(NAMESPACE, f"libseat-m0-v1/{label}"))


def timestamp(at):
    return None if at is None else f"{BUSINESS_DATE}T{at}:00+08:00" if len(at) == 5 else f"{BUSINESS_DATE}T{at}+08:00"


def reservation(label="root", *, start="10:00", end="11:00", status="COMPLETED",
                checkin="10:00", completed="11:00", parent=None):
    return {"label": label, "date": BUSINESS_DATE, "start_time": start,
            "end_time": end, "status": status, "checkin_at": timestamp(checkin),
            "completed_at": timestamp(completed), "parent_label": parent}


def waitlist(label, status, *, start="10:00", end="11:00", expires="10:30"):
    return {"label": label, "date": BUSINESS_DATE, "start_time": start,
            "end_time": end, "status": status,
            "expires_at": timestamp(expires)}


def expected(roots, checked, no_show, seconds, *, converted=0, expired=0,
             active=0, cancelled=0, pending=0):
    # Only representation/ratios are derived; all business inputs above are manual.
    def rate(n, d):
        return {"numerator": n, "denominator": d, "value": n / d if d else None}
    return {"root_reservation_count": roots,
            "checkin_rate": rate(checked, checked + no_show),
            "no_show_rate": rate(no_show, checked + no_show),
            "usage_seconds": seconds, "usage_minutes": seconds / 60,
            "waitlist_conversion_rate": rate(converted, converted + expired),
            "active_root_count": active, "cancelled_root_count": cancelled,
            "pending_waitlist_count": pending}


def case(case_id, group, title, explanation, reservations, golden, counts,
         *, waitlists=None, as_of="18:00"):
    rows = deepcopy(reservations)
    for row in rows:
        label = row.pop("label")
        parent = row.pop("parent_label")
        row.update(reservation_id=uid(f"{case_id}/{label}"),
                   parent_id=uid(f"{case_id}/{parent}") if parent else None,
                   library_id=uid("library"), seat_id=uid(f"{case_id}/seat"),
                   user_id=uid(f"{case_id}/user"))
    waits = deepcopy(waitlists or [])
    for row in waits:
        row["waitlist_id"] = uid(f"{case_id}/{row.pop('label')}")
        row.update(library_id=uid("library"), seat_id=uid(f"{case_id}/seat"),
                   user_id=uid(f"{case_id}/user"))
    return {"case_id": case_id, "scenario_group": group, "title": title,
            "explanation": explanation, "business_date": BUSINESS_DATE,
            "as_of": timestamp(as_of), "reservations": rows, "waitlists": waits,
            "expected_metrics": golden,
            "expected_probe": dict(zip(("reservation_segment_count", "root_reservation_count", "waitlist_count"), counts))}


def build_cases():
    normal = reservation()
    cancelled = reservation(status="CANCELLED", checkin=None, completed=None)
    no_show = reservation(status="NO_SHOW", checkin=None, completed=None)
    parent = reservation()
    child = reservation("child", start="11:00", end="11:30", checkin="10:50", completed="11:30", parent="root")
    cases = [
        case("normal", 1, "正常签到完成", "一条根预约；11:00-10:00=3600秒；签到1/1。", [normal], expected(1, 1, 0, 3600), (1, 1, 0)),
        case("cancelled", 2, "用户取消", "根预约仍计1；取消不进入签到分母；用时0。", [cancelled], expected(1, 0, 0, 0, cancelled=1), (1, 1, 0)),
        case("no_show", 3, "爽约", "根预约1；签到0/1、爽约1/1；用时0。", [no_show], expected(1, 0, 1, 0), (1, 1, 0)),
        case("early_checkin", 4, "提前签到", "09:50签到，起点裁剪至10:00；用时3600秒。", [reservation(checkin="09:50")], expected(1, 1, 0, 3600), (1, 1, 0)),
        case("early_checkout", 5, "提前签退", "10:25结束；25分钟=1500秒。", [reservation(completed="10:25")], expected(1, 1, 0, 1500), (1, 1, 0)),
        case("one_renewal", 6, "一次续约", "根段3600秒+续约段1800秒=5400秒；根预约仍为1。", [parent, child], expected(1, 1, 0, 5400), (2, 1, 0)),
        case("two_renewals", 7, "两次续约", "3600+1800+1800=7200秒；三个段只有一个根。", [parent, child, reservation("grandchild", start="11:30", end="12:00", checkin="11:20", completed="12:00", parent="child")], expected(1, 1, 0, 7200), (3, 1, 0)),
        case("cancel_future_renewal", 8, "签退取消未来续约", "10:55签退=3300秒；已预签到但被取消的未来子段用时0。", [reservation(completed="10:55"), reservation("child", start="11:00", end="11:30", checkin="10:50", status="CANCELLED", completed=None, parent="root")], expected(1, 1, 0, 3300), (2, 1, 0)),
        case("waitlist_expired", 9, "候补过期", "没有预约；候补终态1，转化0/1。", [], expected(0, 0, 0, 0, expired=1), (0, 0, 1), waitlists=[waitlist("expired", "EXPIRED")]),
        case("waitlist_converted", 10, "候补转化", "候补1/1转化；对应普通根预约用时3600秒。", [normal], expected(1, 1, 0, 3600, converted=1), (1, 1, 1), waitlists=[waitlist("converted", "CONVERTED")]),
        case("unresolved", 11, "未判定预约与未结案候补", "ACTIVE只计根数；所有比例分母为0，返回null；候补未结案2。", [reservation(status="ACTIVE", checkin=None, completed=None)], expected(1, 0, 0, 0, active=1, pending=2), (1, 1, 2), waitlists=[waitlist("waiting", "WAITING"), waitlist("notified", "NOTIFIED")], as_of="09:55"),
        case("boundary_start", 12, "开始截点", "提前签到后的开始截点，区间长度0。", [reservation(status="CHECKED_IN", checkin="09:50", completed=None)], expected(1, 1, 0, 0), (1, 1, 0), as_of="10:00"),
        case("boundary_middle", 12, "中途截点", "同样的预订10:30截断，30分钟=1800秒。", [reservation(status="CHECKED_IN", checkin="09:50", completed=None)], expected(1, 1, 0, 1800), (1, 1, 0), as_of="10:30"),
        case("boundary_end", 12, "结束截点", "11:00结束截点，完整60分钟；调度未落库也不超算。", [reservation(status="CHECKED_IN", checkin="09:50", completed=None)], expected(1, 1, 0, 3600), (1, 1, 0), as_of="11:00"),
        case("mixed_attendance", 13, "签到与爽约混合", "根预约2；各1个已签到/爽约；比率均1/2。", [normal, reservation("other", start="11:00", end="12:00", status="NO_SHOW", checkin=None, completed=None)], expected(2, 1, 1, 3600), (2, 2, 0)),
        case("late_checkin", 14, "迟到签到", "10:10至11:00=50分钟=3000秒。", [reservation(checkin="10:10")], expected(1, 1, 0, 3000), (1, 1, 0)),
        case("second_precision", 15, "秒级签到", "10:00:30至11:00=3570秒=59.5分钟。", [reservation(checkin="10:00:30")], expected(1, 1, 0, 3570), (1, 1, 0)),
        case("mixed_waitlists", 16, "混合候补状态", "已转化1、已过期1、未结案2；转化1/2；对应预约3600秒。", [normal], expected(1, 1, 0, 3600, converted=1, expired=1, pending=2), (1, 1, 4), waitlists=[waitlist("converted", "CONVERTED"), waitlist("expired", "EXPIRED"), waitlist("waiting", "WAITING", start="19:00", end="20:00", expires="19:30"), waitlist("notified", "NOTIFIED", start="19:00", end="20:00", expires="19:30")]),
    ]
    return {"contract_version": "1.0", "business_date": BUSINESS_DATE,
            "timezone": "Asia/Shanghai", "uuid_namespace": str(NAMESPACE), "cases": cases}


def build_invalid():
    base = build_cases()["cases"][0]
    duplicate = deepcopy(base)
    duplicate["reservations"].append(deepcopy(duplicate["reservations"][0]))
    missing = deepcopy(base)
    missing["reservations"][0]["parent_id"] = uid("absent-parent")
    cycle = deepcopy(build_cases()["cases"][5])
    cycle["reservations"][0]["parent_id"] = cycle["reservations"][1]["reservation_id"]
    interval = deepcopy(base)
    interval["reservations"][0]["end_time"] = "09:00"
    return {"contract_version": "1.0", "cases": [
        {"case_id": "duplicate_key", "expected_errors": ["DUPLICATE_PRIMARY_KEY"], "input": duplicate},
        {"case_id": "missing_parent", "expected_errors": ["MISSING_PARENT"], "input": missing},
        {"case_id": "cycle", "expected_errors": ["RENEWAL_CYCLE"], "input": cycle},
        {"case_id": "invalid_interval", "expected_errors": ["INVALID_INTERVAL"], "input": interval},
    ]}


def canonical(value):
    return (json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False) + "\n").encode("utf-8")


def generate(check=False):
    for name, value in (("cases.json", build_cases()), ("invalid.json", build_invalid())):
        path = ROOT / "fixtures" / name
        content = canonical(value)
        if check:
            if not path.exists() or path.read_bytes() != content:
                raise ValueError(f"Fixture differs from deterministic source: {name}")
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(content)
