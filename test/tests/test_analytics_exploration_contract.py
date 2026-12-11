from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta
import time
from uuid import uuid4

import pytest

from http_contract import STUDENT_ID, bearer, login, result
from test_analytics_online_contract import ADMIN_ID, READER, admin, analytics_enabled, block_dashboard, enabled, ok


BASE = "/admin/analytics"
COMPARISON = BASE + "/comparison"
PROCESS = BASE + "/waitlist-process"
RESERVATIONS = BASE + "/reservation-records"
WAITLISTS = BASE + "/waitlist-records"


def test_exploration_authorization_and_availability(client, tomorrow, enabled):
    query = {"dateFrom": tomorrow - timedelta(days=2), "dateTo": tomorrow - timedelta(days=2)}
    student = bearer(login(client)["accessToken"])
    headers = admin(client)
    for route in (COMPARISON, PROCESS, RESERVATIONS, WAITLISTS, f"{WAITLISTS}/{uuid4()}/events"):
        result(client.get(route, params=query), "A0100")
        result(client.get(route, headers=student, params=query), "A0301")
        if not enabled:
            assert result(client.get(route, headers=headers, params=query), "C0002")["reason"] == "ANALYTICS_DISABLED"


def test_comparison_and_ranking_contract(client, contract_db, tomorrow, analytics_enabled):
    today = tomorrow - timedelta(days=1)
    day = today - timedelta(days=3)
    previous = day - timedelta(days=1)
    libraries = [str(uuid4()) for _ in range(4)]
    seats = [str(uuid4()) for _ in libraries]
    suffix = uuid4().hex[:8]
    for index, (library, seat) in enumerate(zip(libraries, seats, strict=True)):
        contract_db(f"""
            INSERT INTO libraries (library_id,name) VALUES ('{library}','{suffix}-{index}');
            INSERT INTO seats (seat_id,library_id,seat_no,floor,area) VALUES ('{seat}','{library}','01',120,'QUIET');
        """)
    try:
        for seat, checked, missed in zip(seats, [1, 19, 1, 0], [1, 1, 1, 0], strict=True):
            contract_db(f"""
                INSERT INTO reservations (user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at)
                SELECT '{STUDENT_ID}', '{seat}', '{day}', '09:00', '10:00',
                    CASE WHEN n <= {checked} THEN 'COMPLETED' ELSE 'NO_SHOW' END::reservation_status,
                    CASE WHEN n <= {checked} THEN '{day} 09:00+08'::timestamptz END,
                    CASE WHEN n <= {checked} THEN '{day} 10:00+08'::timestamptz END
                FROM generate_series(1,{checked + missed}) n;
            """)
        contract_db(f"""
            INSERT INTO reservations (user_id,seat_id,date,start_time,end_time,status)
            VALUES ('{STUDENT_ID}', '{seats[0]}', '{previous}', '09:00','10:00','NO_SHOW');
        """)
        headers = admin(client)
        query = {"dateFrom": day, "dateTo": day, "floor": 120, "area": "QUIET", "metric": "CHECKIN_RATE", "groupBy": "LIBRARY"}
        response = ok(client.get(COMPARISON, headers=headers, params=query))
        assert response["previous"]["dateFrom"] == response["previous"]["dateTo"] == str(previous)
        assert response["comparable"] and response["comparisonReason"] is None
        assert response["current"]["summary"]["checkedInUserCount"] == 1
        assert response["current"]["summary"]["checkinNumerator"] == 21
        assert response["changes"]["CHECKIN_RATE"] == {
            "delta": 0.875, "percentagePoints": 87.5, "relativeChange": None, "reasonCode": "ZERO_BASELINE",
        }
        assert response["changes"]["WAITLIST_CONVERSION_RATE"]["reasonCode"] == "ZERO_DENOMINATOR"
        assert response["changes"]["ROOT_RESERVATIONS"]["relativeChange"] == 23
        assert (response["totalLibraries"], response["excludedLibraries"]) == (4, 1)
        ranking = response["ranking"]
        assert [(r["rank"], r["libraryId"], r["value"], r["numerator"], r["denominator"], r["smallSample"]) for r in ranking] == [
            (1, libraries[1], 0.95, 19, 20, False), (2, libraries[0], 0.5, 1, 2, True), (2, libraries[2], 0.5, 1, 2, True),
        ]
        assert ranking[1]["previousValue"] == 0 and ranking[1]["change"]["reasonCode"] == "ZERO_BASELINE"
        assert ranking[2]["previousValue"] is None and ranking[2]["change"]["reasonCode"] == "ZERO_DENOMINATOR"
        asc = ok(client.get(COMPARISON, headers=headers, params=query | {
            "direction": " ASC ", "groupBy": " LIBRARY ", "granularity": " WEEK ", "compare": "false",
        }))
        assert [r["libraryId"] for r in asc["ranking"]] == [libraries[0], libraries[2], libraries[1]]
        assert asc["previous"] is None and all(change is None for change in asc["changes"].values())
        assert asc["current"]["granularity"] == "WEEK"
        exclude = ok(client.get(COMPARISON, headers=headers, params=query | {"excludeSmallSamples": "true"}))
        assert [r["libraryId"] for r in exclude["ranking"]] == [libraries[1]] and exclude["excludedLibraries"] == 3
        ongoing = ok(client.get(COMPARISON, headers=headers, params=query | {"dateFrom": today, "dateTo": today}))
        assert not ongoing["comparable"] and ongoing["comparisonReason"] == "PERIOD_IN_PROGRESS"
        assert ongoing["ranking"] == [] and all(change is None for change in ongoing["changes"].values())
        empty = ok(client.get(COMPARISON, headers=headers, params=query | {"floor": 121}))
        assert empty["comparable"] and empty["current"]["dataStatus"] == "EMPTY" and empty["totalLibraries"] == 0
        for patch in ({"previousFrom": previous}, {"previousFrom": previous, "previousTo": day}):
            assert result(client.get(COMPARISON, headers=headers, params=query | patch), "A0400")["reason"] == "ANALYTICS_INVALID_QUERY"
        for field in ("metric", "groupBy", "direction", "compare", "granularity"):
            result(client.get(COMPARISON, headers=headers, params=query | {field: "BAD"}), "A0402")
    finally:
        ids = ",".join(f"'{key}'" for key in libraries)
        contract_db(f"""
            DELETE FROM reservations WHERE seat_id IN (SELECT seat_id FROM seats WHERE library_id IN ({ids}));
            DELETE FROM seats WHERE library_id IN ({ids});
            DELETE FROM libraries WHERE library_id IN ({ids});
        """)


@pytest.fixture
def history(contract_db, catalog, tomorrow):
    library, seat, _, _ = catalog
    day = tomorrow - timedelta(days=4)
    confirmed, matched, expired, pending, legacy, root, child = (str(uuid4()) for _ in range(7))
    contract_db(f"""
        INSERT INTO reservations (reservation_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at)
        VALUES ('{root}','{STUDENT_ID}','{seat}','{day}','09:00','10:00','COMPLETED','{day} 09:00+08','{day} 10:00+08');
        INSERT INTO reservations (reservation_id,parent_id,user_id,seat_id,date,start_time,end_time,status)
        VALUES ('{child}','{root}','{STUDENT_ID}','{seat}','{day}','10:00','11:00','ACTIVE');
        INSERT INTO waitlists (waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at)
        VALUES ('{confirmed}','{STUDENT_ID}','{seat}','{day}','09:00','10:00','CONVERTED',now()),
               ('{matched}','{STUDENT_ID}','{seat}','{day}','10:00','11:00','CONVERTED',now()),
               ('{expired}','{STUDENT_ID}','{seat}','{day}','11:00','12:00','EXPIRED',now()),
               ('{pending}','{STUDENT_ID}','{seat}','{day}','12:00','13:00','NOTIFIED',now() + interval '1 day'),
               ('{legacy}','{STUDENT_ID}','{seat}','{day}','13:00','14:00','WAITING',now());
        INSERT INTO waitlist_events (waitlist_id,occurred_at,to_status,event_type)
        SELECT id, '{day} 08:00+08', 'WAITING', 'CREATED'
        FROM unnest(ARRAY['{confirmed}','{matched}','{expired}','{pending}']::uuid[]) ids(id);
        INSERT INTO waitlist_events (waitlist_id,occurred_at,from_status,to_status,event_type,
            offered_start_time,offered_end_time,notification_deadline)
        VALUES ('{confirmed}','{day} 08:15+08','WAITING','NOTIFIED','NOTIFIED','09:00','10:00','{day} 08:20+08'),
               ('{confirmed}','{day} 08:25+08','NOTIFIED','NOTIFIED','NOTIFIED','09:00','10:00','{day} 08:30+08'),
               ('{matched}','{day} 08:45+08','WAITING','NOTIFIED','NOTIFIED','10:00','11:00','{day} 08:50+08'),
               ('{pending}','{day} 09:00+08','WAITING','NOTIFIED','NOTIFIED','12:00','13:00','{day} 09:05+08');
        INSERT INTO waitlist_events (waitlist_id,occurred_at,from_status,to_status,event_type,terminal_reason,conversion_source,reservation_id)
        VALUES ('{confirmed}','{day} 08:30+08','NOTIFIED','CONVERTED','TERMINATED','CONVERTED','WAITLIST_CONFIRM','{root}'),
               ('{matched}','{day} 09:00+08','NOTIFIED','CONVERTED','TERMINATED','CONVERTED','RESERVATION_MATCH','{root}'),
               ('{expired}','{day} 08:30+08','WAITING','EXPIRED','TERMINATED','WAIT_EXPIRED',NULL,NULL),
               ('{pending}',now() + interval '1 day','NOTIFIED','EXPIRED','TERMINATED','OFFER_EXPIRED',NULL,NULL);
    """)
    return {"dateFrom": day, "dateTo": day, "libraryId": library}, (confirmed, matched, expired, pending, legacy, root)


def test_process_coverage_filters_and_event_paging(client, history, analytics_enabled):
    query, (confirmed, matched, expired, pending, legacy, root) = history
    headers = admin(client)
    process = ok(client.get(PROCESS, headers=headers, params=query))
    assert process["kind"] == "WAITLIST_PROCESS"
    coverage = process["coverage"]
    assert (coverage["status"], coverage["completeCount"], coverage["incompleteCount"]) == ("INSUFFICIENT", 4, 1)
    assert coverage["reasonCodes"] == ["BEFORE_COLLECTION", "INCOMPLETE_PROCESS"]
    assert [(item["reason"], item["count"]) for item in process["terminalReasons"]] == [
        ("CANCELLED", 0), ("WAIT_EXPIRED", 1), ("OFFER_EXPIRED", 0), ("INELIGIBLE", 0), ("CONVERTED", 2),
    ]
    assert process["notifiedConversion"] == {
        "numerator": 2, "denominator": 2, "rate": 1, "sources": {"waitlistConfirm": 1, "reservationMatch": 1},
    }
    assert process["pendingNotifiedCount"] == 1
    assert process["creationToTermination"] == {"averageMinutes": 40, "sampleCount": 3}
    assert process["creationToConversion"] == {"averageMinutes": 45, "sampleCount": 2}

    all_records = ok(client.get(WAITLISTS, headers=headers, params=query))
    assert [row["id"] for row in all_records["items"]] == sorted([confirmed, matched, expired, pending, legacy])
    allowed_waitlist_fields = {
        "id", "seatId", "seatNo", "libraryId", "libraryName", "floor", "area", "date", "startTime", "endTime", "status",
        "complete", "notified", "reason", "source", "createdAt", "terminalAt", "notifiedAt", "expiresAt",
        "offeredStartTime", "offeredEndTime",
    }
    assert all(set(row) == allowed_waitlist_fields for row in all_records["items"])
    for options, ids in [
        ({"cohort": "INCOMPLETE"}, [legacy]),
        ({"cohort": "NOTIFIED_CONVERTED", "state": "CONVERTED", "reason": "CONVERTED", "conversionSource": "RESERVATION_MATCH"}, [matched]),
        ({"cohort": "NOTIFIED_CONVERTED", "state": "WAITING"}, []),
        ({"cohort": "PENDING_NOTIFIED"}, [pending]),
        ({"cohort": "TERMINATED", "reason": "WAIT_EXPIRED"}, [expired]),
    ]:
        rows = ok(client.get(WAITLISTS, headers=headers, params=query | options))["items"]
        assert [row["id"] for row in rows] == ids
    old = next(row for row in all_records["items"] if row["id"] == legacy)
    assert old["complete"] is False and old["createdAt"] is None
    root_data = ok(client.get(RESERVATIONS, headers=headers, params=query | {"cohort": "DETERMINED"}))
    [record] = root_data["items"]
    assert root_data["total"] == 1 and record["id"] == root
    assert set(record) == {
        "id", "seatId", "seatNo", "libraryId", "libraryName", "floor", "area", "date", "startTime", "endTime", "status", "checkinAt", "completedAt",
    }
    assert ok(client.get(RESERVATIONS, headers=headers, params=query | {"cohort": "ACTIVE"}))["total"] == 0

    endpoint = f"{WAITLISTS}/{confirmed}/events"
    page = ok(client.get(endpoint, headers=headers, params={"page": 2, "pageSize": 2}))
    assert page["complete"] and page["total"] == 4 and page["page"] == page["pageSize"] == 2
    assert [event["type"] for event in page["items"]] == ["NOTIFIED", "TERMINATED"]
    assert page["items"][-1]["reservationId"] == root and page["items"][-1]["source"] == "WAITLIST_CONFIRM"
    assert set(page["items"][-1]) == {"id", "occurredAt", "fromStatus", "toStatus", "type", "reason", "source",
                                        "offeredStartTime", "offeredEndTime", "notificationDeadline", "reservationId"}
    beyond = ok(client.get(endpoint, headers=headers, params={"page": 1_000_000, "pageSize": 2}))
    assert beyond["complete"] and beyond["total"] == 4 and beyond["items"] == []
    assert ok(client.get(f"{WAITLISTS}/{legacy}/events", headers=headers))["complete"] is False
    ahead = ok(client.get(f"{WAITLISTS}/{pending}/events", headers=headers))
    assert ahead["total"] == 2 and all(row["type"] != "TERMINATED" for row in ahead["items"])
    assert ahead["pageSize"] == 100
    defaults = ok(client.get(WAITLISTS, headers=headers, params=query | {"page": "", "pageSize": ""}))
    assert (defaults["page"], defaults["pageSize"]) == (1, 20)

    for route, bad, code in (
        (WAITLISTS, {"cohort": "UNKNOWN"}, "A0402"), (WAITLISTS, {"state": "ACTIVE"}, "A0400"),
        (WAITLISTS, {"reason": "UNKNOWN"}, "A0400"), (WAITLISTS, {"conversionSource": "UNKNOWN"}, "A0400"),
        (RESERVATIONS, {"page": 0}, "A0400"), (RESERVATIONS, {"page": 1_000_001}, "A0400"),
        (RESERVATIONS, {"pageSize": 101}, "A0400"), (RESERVATIONS, {"page": "not-a-number"}, "A0402"),
        (endpoint, {"pageSize": 0}, "A0400"),
        (f"{WAITLISTS}/{uuid4()}/events", {}, "A0410"), (f"{WAITLISTS}/invalid/events", {}, "A0402"),
    ):
        result(client.get(route, headers=admin(client), params=query | bad), code)


def test_comparison_rechecks_role_after_shared_snapshot(client, backend, contract_db, tomorrow, analytics_enabled):
    date = tomorrow - timedelta(days=2)
    headers = admin(client)
    try:
        with ThreadPoolExecutor(max_workers=1) as pool:
            with block_dashboard(backend):
                pending = pool.submit(client.get, COMPARISON, headers=headers, params={"dateFrom": date, "dateTo": date}, timeout=9)
                deadline = time.monotonic() + 3
                while time.monotonic() < deadline:
                    if contract_db(f"SELECT EXISTS (SELECT FROM pg_stat_activity WHERE usename = '{READER}' AND wait_event_type = 'Lock');") == "t":
                        break
                    time.sleep(0.03)
                else:
                    pytest.fail("Comparison did not establish its analytics snapshot")
                contract_db(f"UPDATE users SET role = 'STUDENT' WHERE user_id = '{ADMIN_ID}';")
            result(pending.result(timeout=5), "A0301")
    finally:
        contract_db(f"UPDATE users SET role = 'ADMIN' WHERE user_id = '{ADMIN_ID}';")
