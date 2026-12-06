"""Golden fixture acceptance, with no API, database, dbt or model dependency."""

from copy import deepcopy
from datetime import timedelta, timezone
from decimal import Decimal, ROUND_HALF_UP
import hashlib
import json
from pathlib import Path
import shutil
import socket
import subprocess
import sys

import pytest

from helpers.analytics_contract import SCALE, aware, quality, validate_case, validate_document, validate_metrics

FIXTURES = Path(__file__).resolve().parents[1] / "fixtures" / "analytics"


def load(name):
    return json.loads((FIXTURES / name).read_text(encoding="utf-8"), parse_float=Decimal)


ORIGINAL = load("cases.json")
EXTENSIONS = load("extensions.json")
INVALID = load("invalid.json")
ALL_CASES = ORIGINAL["cases"] + EXTENSIONS["cases"]
# All fixture dates are in 2026, when Shanghai uses UTC+08:00 without DST.
# A fixed offset keeps these checks independent of system/IANA timezone packages.
SHANGHAI = timezone(timedelta(hours=8))


@pytest.fixture(autouse=True)
def no_network(monkeypatch):
    def reject(*args, **kwargs):
        raise AssertionError("Analytics contract checks must not use the network")
    monkeypatch.setattr(socket, "socket", reject)


def test_original_bytes_and_case_counts_match_recorded_provenance():
    provenance = load("provenance.json")
    assert provenance["source_commit"] == "984f67d"
    for entry in provenance["files"]:
        assert hashlib.sha256((FIXTURES / entry["file"]).read_bytes()).hexdigest() == entry["sha256"]
        assert len(load(entry["file"])["cases"]) == entry["case_count"]
    assert len(ORIGINAL["cases"]) == 18
    assert len(INVALID["cases"]) == 4
    assert len(EXTENSIONS["cases"]) == provenance["extensions"]["metric_case_count"] == 9
    assert len(EXTENSIONS["policy_cases"]) == provenance["extensions"]["policy_case_count"] == 9


def test_documents_and_ids_are_consistent():
    assert validate_document(ORIGINAL) == 18
    assert validate_document(EXTENSIONS) == 9
    ids = [c["case_id"] for c in ALL_CASES + INVALID["cases"] + EXTENSIONS["policy_cases"]]
    assert len(set(ids)) == len(ids)
    assert EXTENSIONS["response_contract_version"] == "online-v1"


@pytest.mark.parametrize("case", ALL_CASES, ids=lambda c: c["case_id"])
def test_input_quality_and_handwritten_metric_invariants(case):
    validate_case(case)


@pytest.mark.parametrize("case", INVALID["cases"], ids=lambda c: c["case_id"])
def test_original_invalid_snapshots_keep_specific_errors(case):
    assert quality(case["input"]) == {"errors": case["expected_errors"], "warnings": []}


@pytest.mark.parametrize("field", ["password_hash", "email", "qr_token", "unknown"])
def test_unreviewed_and_sensitive_fields_are_rejected(field):
    case = deepcopy(ORIGINAL["cases"][0])
    case["reservations"][0][field] = "fixture-only"
    assert quality(case)["errors"] == ["INVALID_FIELDS"]


@pytest.mark.parametrize("field", ["as_of", "checkin_at", "completed_at"])
def test_naive_timestamps_are_rejected(field):
    case = deepcopy(ORIGINAL["cases"][0])
    target = case if field == "as_of" else case["reservations"][0]
    target[field] = target[field].removesuffix("+08:00")
    assert quality(case)["errors"] == ["INVALID_STRUCTURE"]


def test_unknown_case_and_document_fields_are_rejected():
    case = deepcopy(ORIGINAL["cases"][0])
    case["email"] = "fixture-only"
    assert quality(case)["errors"] == ["INVALID_FIELDS"]
    document = deepcopy(ORIGINAL)
    document["unreviewed"] = True
    with pytest.raises(ValueError):
        validate_document(document)


def test_duplicate_case_ids_are_rejected():
    document = deepcopy(ORIGINAL)
    document["cases"].append(deepcopy(document["cases"][0]))
    with pytest.raises(ValueError, match="Duplicate case ID"):
        validate_document(document)


def test_equivalent_timestamp_offsets_preserve_instant():
    assert aware("2026-11-19T10:00:00+08:00") == aware("2026-11-19T02:00:00Z")


@pytest.mark.parametrize("field,error", [("checkin_at", "MISSING_CHECKIN"), ("completed_at", "MISSING_COMPLETION")])
def test_missing_action_times_are_errors(field, error):
    case = deepcopy(ORIGINAL["cases"][0])
    case["reservations"][0][field] = None
    assert quality(case)["errors"] == [error]


def test_reversed_action_times_are_not_silently_clipped():
    case = deepcopy(ORIGINAL["cases"][0])
    case["reservations"][0]["completed_at"] = "2026-11-19T09:00:00+08:00"
    assert quality(case)["errors"] == ["REVERSED_ACTIONS"]


def test_parent_identity_mismatch_is_an_error():
    case = deepcopy(next(c for c in EXTENSIONS["cases"] if c["case_id"] == "microsecond_chain"))
    case["reservations"][1]["user_id"] = case["reservations"][1]["seat_id"]
    assert quality(case)["errors"] == ["CHAIN_IDENTITY_MISMATCH"]


def test_overlapping_usage_is_a_warning_not_an_error():
    case = next(c for c in EXTENSIONS["cases"] if c["case_id"] == "overlap_warning")
    assert quality(case) == {"errors": [], "warnings": ["OVERLAPPING_USAGE"]}
    assert case["expected_metrics"]["usage_seconds"] == 10800


def test_microsecond_hour_allocation_and_per_root_rounding_are_explicit():
    cases = {c["case_id"]: c for c in EXTENSIONS["cases"]}
    assert cases["microsecond_chain"]["expected_hours"][9:11] == [0, 1]
    assert cases["microsecond_chain"]["expected_metrics"]["usage_seconds"] == 1
    assert cases["microsecond_separate_roots"]["expected_metrics"]["usage_seconds"] == 0


def test_weighted_expectation_is_not_an_average_of_library_rates():
    case = next(c for c in EXTENSIONS["cases"] if c["case_id"] == "weighted_libraries")
    groups = list(case["expected_by_library"].values())
    assert case["expected_metrics"]["checkin_rate"] == {"numerator": 2, "denominator": 4, "value": Decimal("0.5")}
    assert sum(m["checkin_rate"]["value"] for m in groups) / 2 != Decimal("0.5")


@pytest.mark.parametrize("mutation", ["ratio", "minutes", "population", "hours", "boolean_count", "groups"])
def test_corrupt_manual_expectations_are_rejected(mutation):
    case = deepcopy(next(c for c in EXTENSIONS["cases"] if c["case_id"] == "weighted_libraries"))
    if mutation == "ratio":
        case["expected_metrics"]["checkin_rate"]["value"] = Decimal("0.66666667")
    elif mutation == "minutes":
        case["expected_metrics"]["usage_minutes"] = 121
    elif mutation == "population":
        case["expected_metrics"]["root_reservation_count"] = 5
    elif mutation == "hours":
        case["expected_hours"][10] = 1
    elif mutation == "boolean_count":
        case["expected_metrics"]["usage_seconds"] = True
    else:
        case["expected_by_library"].pop(next(iter(case["expected_by_library"])))
    with pytest.raises(ValueError):
        validate_case(case)


@pytest.mark.parametrize("case", EXTENSIONS["policy_cases"], ids=lambda c: c["case_id"])
def test_policy_expectations_are_internally_consistent(case):
    q, expected = case["input"], case["expected"]
    if case["kind"] == "CHANGE":
        if q["current"] is None or q["previous"] is None:
            assert expected == dict(delta=None, percentagePoints=None, relativeChange=None, reason="ZERO_DENOMINATOR")
        else:
            delta = q["current"] - q["previous"]
            assert expected["delta"] == delta
            assert expected["percentagePoints"] == (delta * 100 if q["rate"] else None)
            assert expected["relativeChange"] == ((Decimal(delta) / q["previous"]).quantize(SCALE, rounding=ROUND_HALF_UP) if q["previous"] else None)
            assert expected["reason"] == (None if q["previous"] else "ZERO_BASELINE")
    elif case["kind"] == "PERIOD":
        today = aware(q["asOf"]).astimezone(SHANGHAI).date().isoformat()
        ongoing = q["dateTo"] == today or q["previousTo"] == today
        assert expected == dict(periodStatus="IN_PROGRESS" if ongoing else "COMPLETE", comparable=not ongoing, reason="PERIOD_IN_PROGRESS" if ongoing else None)
    elif case["kind"] == "VALIDATION":
        today = aware(q["asOf"]).astimezone(SHANGHAI).date().isoformat()
        assert q["dateTo"] > today
        assert expected == dict(code="A0400", reason="FUTURE_BUSINESS_DATE")
    else:
        assert case["kind"] == "SAMPLE"
        assert expected == {"smallSample": 0 < q["denominator"] < q["threshold"]}


def test_rounded_thirds_are_accepted_and_empty_denominators_are_null():
    case = next(c for c in EXTENSIONS["cases"] if c["case_id"] == "weighted_libraries")
    for metrics in case["expected_by_library"].values():
        validate_metrics(metrics)
    empty = deepcopy(next(c for c in EXTENSIONS["cases"] if c["case_id"] == "empty_records"))
    empty["expected_metrics"]["checkin_rate"]["value"] = 0
    with pytest.raises(ValueError):
        validate_case(empty)


def test_fixtures_run_outside_repo_with_only_standard_library(tmp_path):
    """Physically copy the assets so a removed data-platform cannot be masked."""
    helper = Path(__file__).resolve().parents[1] / "helpers" / "analytics_contract.py"
    shutil.copyfile(helper, tmp_path / "analytics_contract.py")
    shutil.copytree(FIXTURES, tmp_path / "fixtures")
    script = """
import importlib.util, json, socket
from decimal import Decimal
from pathlib import Path
def reject(*a, **k): raise AssertionError('network forbidden')
socket.socket = reject
spec = importlib.util.spec_from_file_location('contract', 'analytics_contract.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
def load(name): return json.loads((Path('fixtures')/name).read_text(encoding='utf-8'), parse_float=Decimal)
assert module.validate_document(load('cases.json')) == 18
assert module.validate_document(load('extensions.json')) == 9
for case in load('invalid.json')['cases']:
    assert module.quality(case['input']) == dict(errors=case['expected_errors'], warnings=[])
print('27 metric snapshots and 4 invalid cases checked without repository imports')
"""
    result = subprocess.run([sys.executable, "-I", "-c", script], cwd=tmp_path,
                            capture_output=True, text=True, timeout=20, check=True)
    assert "without repository imports" in result.stdout
