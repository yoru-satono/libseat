from copy import deepcopy
import json

import pytest

from m0.fixtures import ROOT, build_cases, build_invalid, canonical
from m0.validate import quality_errors, validate_document

CASES = json.loads((ROOT / "fixtures/cases.json").read_text(encoding="utf-8"))
INVALID = json.loads((ROOT / "fixtures/invalid.json").read_text(encoding="utf-8"))


def test_fixtures_are_reproducible():
    assert (ROOT / "fixtures/cases.json").read_bytes() == canonical(build_cases())
    assert (ROOT / "fixtures/invalid.json").read_bytes() == canonical(build_invalid())
    assert canonical(build_cases()) == canonical(build_cases())
    assert {c["scenario_group"] for c in CASES["cases"]} == set(range(1, 17))


def test_contract_and_hand_written_expectations_are_well_formed():
    assert validate_document(CASES) == 18


@pytest.mark.parametrize("case", CASES["cases"], ids=lambda c: c["case_id"])
def test_normal_snapshot_passes_quality(case):
    assert quality_errors(case) == []


@pytest.mark.parametrize("case", INVALID["cases"], ids=lambda c: c["case_id"])
def test_corrupt_snapshot_has_specific_error(case):
    assert quality_errors(case["input"]) == case["expected_errors"]


def test_malformed_timestamp_is_reported_not_silently_accepted():
    case = deepcopy(CASES["cases"][0])
    case["reservations"][0]["checkin_at"] = "2026-11-19T10:00:00"
    assert quality_errors(case) == ["INVALID_STRUCTURE"]


def test_secret_fields_are_rejected_by_whitelist():
    case = deepcopy(CASES["cases"][0])
    case["reservations"][0]["password_hash"] = "forbidden-example"
    assert quality_errors(case) == ["INVALID_FIELDS"]
