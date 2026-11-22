import argparse
import json

from .fixtures import ROOT, generate
from .probe import load, verify
from .validate import quality_errors, validate_document


def main():
    parser = argparse.ArgumentParser(description="LibSeat M0 isolated verification")
    parser.add_argument("command", choices=("generate", "validate", "load", "verify"))
    parser.add_argument("--check", action="store_true", help="Check generated fixtures without rewriting")
    args = parser.parse_args()
    if args.command == "generate":
        generate(check=args.check)
        print("Deterministic fixtures match" if args.check else "Fixtures generated")
    elif args.command == "validate":
        count = validate_document(json.loads((ROOT / "fixtures/cases.json").read_text(encoding="utf-8")))
        invalid = json.loads((ROOT / "fixtures/invalid.json").read_text(encoding="utf-8"))
        for case in invalid["cases"]:
            errors = quality_errors(case["input"])
            if errors != case["expected_errors"]:
                raise ValueError(f"{case['case_id']}: expected {case['expected_errors']}, actual {errors}")
        print(f"Validated {count} normal snapshots and {len(invalid['cases'])} rejected examples")
    elif args.command == "load":
        load()
    else:
        verify()


if __name__ == "__main__":
    main()
