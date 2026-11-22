"""Input quality checks; deliberately does not calculate the golden metrics."""

from datetime import date, datetime, time, timedelta
from uuid import UUID

RESERVATION_STATUSES = {"ACTIVE", "CHECKED_IN", "IN_USE", "COMPLETED", "CANCELLED", "NO_SHOW"}
WAITLIST_STATUSES = {"WAITING", "NOTIFIED", "EXPIRED", "CONVERTED"}
RESERVATION_FIELDS = {"reservation_id", "parent_id", "user_id", "seat_id", "library_id", "date", "start_time", "end_time", "status", "checkin_at", "completed_at"}
WAITLIST_FIELDS = {"waitlist_id", "user_id", "seat_id", "library_id", "date", "start_time", "end_time", "status", "expires_at"}


def aware(value):
    parsed = datetime.fromisoformat(value)
    if parsed.utcoffset() != timedelta(hours=8):
        raise ValueError("Timestamp must explicitly use +08:00")
    return parsed


def quality_errors(case):
    errors = []
    try:
        as_of = aware(case["as_of"])
        date.fromisoformat(case["business_date"])
        for key, pk, fields, statuses in (
            ("reservations", "reservation_id", RESERVATION_FIELDS, RESERVATION_STATUSES),
            ("waitlists", "waitlist_id", WAITLIST_FIELDS, WAITLIST_STATUSES),
        ):
            seen = set()
            for row in case[key]:
                if set(row) != fields:
                    errors.append("INVALID_FIELDS")
                    continue
                for id_field in (pk, "user_id", "seat_id", "library_id"):
                    UUID(row[id_field])
                if row[pk] in seen:
                    errors.append("DUPLICATE_PRIMARY_KEY")
                seen.add(row[pk])
                if row["status"] not in statuses:
                    errors.append("INVALID_STATUS")
                date.fromisoformat(row["date"])
                if row["date"] != case["business_date"]:
                    errors.append("DATE_MISMATCH")
                if time.fromisoformat(row["end_time"]) <= time.fromisoformat(row["start_time"]):
                    errors.append("INVALID_INTERVAL")
                for field in ("checkin_at", "completed_at", "expires_at"):
                    if row.get(field) is not None:
                        at = aware(row[field])
                        if field != "expires_at" and at > as_of:
                            errors.append("FUTURE_ACTION")
                if key == "reservations":
                    if row["status"] in {"CHECKED_IN", "IN_USE", "COMPLETED"} and not row["checkin_at"]:
                        errors.append("MISSING_CHECKIN")
                    if row["status"] == "COMPLETED" and not row["completed_at"]:
                        errors.append("MISSING_COMPLETION")
                    if row["parent_id"] is not None:
                        UUID(row["parent_id"])
        nodes = {r["reservation_id"]: r for r in case["reservations"] if set(r) == RESERVATION_FIELDS}
        for row in nodes.values():
            parent_id = row["parent_id"]
            if parent_id is not None:
                if parent_id not in nodes:
                    errors.append("MISSING_PARENT")
                elif any(row[f] != nodes[parent_id][f] for f in ("user_id", "seat_id", "library_id", "date")):
                    errors.append("CHAIN_IDENTITY_MISMATCH")
            visited = set()
            node = row
            while node is not None:
                if node["reservation_id"] in visited:
                    errors.append("RENEWAL_CYCLE")
                    break
                visited.add(node["reservation_id"])
                node = nodes.get(node["parent_id"])
    except (KeyError, TypeError, ValueError, AttributeError):
        errors.append("INVALID_STRUCTURE")
    return sorted(set(errors))


def validate_document(document):
    if document["contract_version"] != "1.0" or document["timezone"] != "Asia/Shanghai":
        raise ValueError("Unsupported fixture contract")
    ids = set()
    for case in document["cases"]:
        if case["case_id"] in ids:
            raise ValueError("Duplicate case_id")
        ids.add(case["case_id"])
        errors = quality_errors(case)
        if errors:
            raise ValueError(f"{case['case_id']}: {errors}")
        metrics = case["expected_metrics"]
        for name in ("checkin_rate", "no_show_rate", "waitlist_conversion_rate"):
            rate = metrics[name]
            n, d, v = rate["numerator"], rate["denominator"], rate["value"]
            if not (isinstance(n, int) and isinstance(d, int) and 0 <= n <= d):
                raise ValueError(f"Invalid expected rate inputs in {case['case_id']}")
            if (d == 0 and v is not None) or (d > 0 and v != n / d):
                raise ValueError(f"Invalid expected rate representation in {case['case_id']}")
        seconds = metrics["usage_seconds"]
        if not isinstance(seconds, int) or seconds < 0 or metrics["usage_minutes"] != seconds / 60:
            raise ValueError("Invalid expected duration representation")
    return len(ids)
