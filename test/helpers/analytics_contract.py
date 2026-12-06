"""Offline-independent fixture checks, not an implementation of metric aggregation."""

from datetime import date, datetime, time
from decimal import Decimal, ROUND_HALF_UP
from uuid import UUID

RESERVATION_STATUSES = {"ACTIVE", "CHECKED_IN", "IN_USE", "COMPLETED", "CANCELLED", "NO_SHOW"}
WAITLIST_STATUSES = {"WAITING", "NOTIFIED", "EXPIRED", "CONVERTED"}
RESERVATION_FIELDS = {
    "reservation_id", "parent_id", "user_id", "seat_id", "library_id", "date",
    "start_time", "end_time", "status", "checkin_at", "completed_at",
}
WAITLIST_FIELDS = {
    "waitlist_id", "user_id", "seat_id", "library_id", "date", "start_time",
    "end_time", "status", "expires_at",
}
CASE_FIELDS = {
    "case_id", "scenario_group", "title", "explanation", "business_date", "as_of",
    "reservations", "waitlists", "expected_metrics", "expected_probe",
    "expected_hours", "expected_by_library", "expected_warnings",
}
METRIC_FIELDS = {
    "root_reservation_count", "active_root_count", "cancelled_root_count",
    "pending_waitlist_count", "usage_seconds", "usage_minutes", "checkin_rate",
    "no_show_rate", "waitlist_conversion_rate",
}
SCALE = Decimal("0.00000001")


def aware(value):
    parsed = datetime.fromisoformat(value)
    if parsed.utcoffset() is None:
        raise ValueError("Timestamp needs an explicit UTC offset")
    return parsed


def quality(case):
    """Validate projected input and report effective interval overlap as a warning."""
    errors, warnings = set(), set()
    try:
        if set(case) - CASE_FIELDS:
            errors.add("INVALID_FIELDS")
        cutoff = aware(case["as_of"])
        day = date.fromisoformat(case["business_date"])
        for key, pk, fields, statuses in (
            ("reservations", "reservation_id", RESERVATION_FIELDS, RESERVATION_STATUSES),
            ("waitlists", "waitlist_id", WAITLIST_FIELDS, WAITLIST_STATUSES),
        ):
            seen = set()
            for row in case[key]:
                if set(row) != fields:
                    errors.add("INVALID_FIELDS")
                    continue
                for field in (pk, "user_id", "seat_id", "library_id"):
                    UUID(row[field])
                if row[pk] in seen:
                    errors.add("DUPLICATE_PRIMARY_KEY")
                seen.add(row[pk])
                if row["status"] not in statuses:
                    errors.add("INVALID_STATUS")
                if date.fromisoformat(row["date"]) != day:
                    errors.add("DATE_MISMATCH")
                if time.fromisoformat(row["start_time"]) >= time.fromisoformat(row["end_time"]):
                    errors.add("INVALID_INTERVAL")
                for field in ("checkin_at", "completed_at", "expires_at"):
                    if row.get(field) is not None and aware(row[field]) > cutoff and field != "expires_at":
                        errors.add("FUTURE_ACTION")
                if key == "reservations":
                    if row["status"] in {"CHECKED_IN", "IN_USE", "COMPLETED"} and not row["checkin_at"]:
                        errors.add("MISSING_CHECKIN")
                    if row["status"] == "COMPLETED" and not row["completed_at"]:
                        errors.add("MISSING_COMPLETION")
                    if row["checkin_at"] and row["completed_at"] and aware(row["completed_at"]) < aware(row["checkin_at"]):
                        errors.add("REVERSED_ACTIONS")
                    if row["parent_id"] is not None:
                        UUID(row["parent_id"])

        nodes = {r["reservation_id"]: r for r in case["reservations"] if set(r) == RESERVATION_FIELDS}
        roots = {}
        for row in nodes.values():
            parent = row["parent_id"]
            if parent is not None:
                if parent not in nodes:
                    errors.add("MISSING_PARENT")
                elif any(row[f] != nodes[parent][f] for f in ("user_id", "seat_id", "library_id", "date")):
                    errors.add("CHAIN_IDENTITY_MISMATCH")
            visited, node = set(), row
            while node is not None:
                if node["reservation_id"] in visited:
                    errors.add("RENEWAL_CYCLE")
                    break
                visited.add(node["reservation_id"])
                if node["parent_id"] is None:
                    roots[row["reservation_id"]] = node["reservation_id"]
                node = nodes.get(node["parent_id"])

        if not errors:
            intervals = {}
            for row in nodes.values():
                if row["status"] not in {"CHECKED_IN", "IN_USE", "COMPLETED"}:
                    continue
                start = max(aware(row["date"] + "T" + row["start_time"] + "+08:00"), aware(row["checkin_at"]))
                end = min(aware(row["date"] + "T" + row["end_time"] + "+08:00"), cutoff,
                          aware(row["completed_at"]) if row["completed_at"] else cutoff)
                if end <= start:
                    continue
                chain = intervals.setdefault(roots[row["reservation_id"]], [])
                if any(start < old_end and old_start < end for old_start, old_end in chain):
                    warnings.add("OVERLAPPING_USAGE")
                chain.append((start, end))
    except (KeyError, TypeError, ValueError, AttributeError):
        errors.add("INVALID_STRUCTURE")
    return {"errors": sorted(errors), "warnings": sorted(warnings)}


def nonnegative_integer(value):
    if type(value) is not int or value < 0:
        raise ValueError("Expected a nonnegative integer")
    return value


def validate_metrics(metrics):
    """Check hand-written expectation consistency without deriving it from input."""
    if set(metrics) != METRIC_FIELDS:
        raise ValueError("Unexpected metric fields")
    for key in ("root_reservation_count", "active_root_count", "cancelled_root_count", "pending_waitlist_count", "usage_seconds"):
        nonnegative_integer(metrics[key])
    for key in ("checkin_rate", "no_show_rate", "waitlist_conversion_rate"):
        rate = metrics[key]
        if set(rate) != {"numerator", "denominator", "value"}:
            raise ValueError("Unexpected ratio fields")
        n, d = nonnegative_integer(rate["numerator"]), nonnegative_integer(rate["denominator"])
        if n > d:
            raise ValueError("Numerator exceeds denominator")
        expected = (Decimal(n) / d).quantize(SCALE, rounding=ROUND_HALF_UP) if d else None
        if rate["value"] != expected:
            raise ValueError("Incorrect ratio representation")
    check, no_show = metrics["checkin_rate"], metrics["no_show_rate"]
    if check["denominator"] != no_show["denominator"] or check["numerator"] + no_show["numerator"] != check["denominator"]:
        raise ValueError("Check-in and no-show must share the classified population")
    if check["denominator"] + metrics["active_root_count"] + metrics["cancelled_root_count"] != metrics["root_reservation_count"]:
        raise ValueError("Root population does not reconcile")
    if abs(Decimal(metrics["usage_minutes"]) - Decimal(metrics["usage_seconds"]) / 60) >= SCALE:
        raise ValueError("Minutes differ from seconds / 60")


def validate_case(case):
    if not case["case_id"] or not case["explanation"]:
        raise ValueError("Case needs an ID and manual explanation")
    result = quality(case)
    if result != {"errors": [], "warnings": case.get("expected_warnings", [])}:
        raise ValueError(f"Unexpected quality result: {result}")
    validate_metrics(case["expected_metrics"])
    probe = case["expected_probe"]
    if probe != {
        "reservation_segment_count": len(case["reservations"]),
        "root_reservation_count": sum(r["parent_id"] is None for r in case["reservations"]),
        "waitlist_count": len(case["waitlists"]),
    } or probe["root_reservation_count"] != case["expected_metrics"]["root_reservation_count"]:
        raise ValueError("Input probe counts disagree")
    if "expected_hours" in case:
        hours = case["expected_hours"]
        if len(hours) != 24:
            raise ValueError("Expected exactly 24 hourly values")
        if sum(nonnegative_integer(v) for v in hours) != case["expected_metrics"]["usage_seconds"]:
            raise ValueError("Hourly seconds do not reconcile with daily seconds")
    if "expected_by_library" in case:
        groups = case["expected_by_library"]
        if set(groups) != {r["library_id"] for r in case["reservations"] + case["waitlists"]}:
            raise ValueError("Library groups disagree with input")
        for metrics in groups.values():
            validate_metrics(metrics)
        for key in ("root_reservation_count", "active_root_count", "cancelled_root_count", "pending_waitlist_count", "usage_seconds"):
            if sum(m[key] for m in groups.values()) != case["expected_metrics"][key]:
                raise ValueError("Library totals do not reconcile")
        for key in ("checkin_rate", "no_show_rate", "waitlist_conversion_rate"):
            for part in ("numerator", "denominator"):
                if sum(m[key][part] for m in groups.values()) != case["expected_metrics"][key][part]:
                    raise ValueError("Weighted populations do not reconcile")


def validate_document(document):
    if set(document) - {"contract_version", "response_contract_version", "business_date", "timezone", "uuid_namespace", "cases", "policy_cases"}:
        raise ValueError("Unexpected fixture document fields")
    if document["contract_version"] != "1.0" or document["timezone"] != "Asia/Shanghai":
        raise ValueError("Unsupported fixture contract")
    ids = set()
    for case in document["cases"]:
        if case["case_id"] in ids:
            raise ValueError("Duplicate case ID")
        ids.add(case["case_id"])
        validate_case(case)
    return len(ids)
