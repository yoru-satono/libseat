import argparse
import json
import sys

from ingestion.contract import normalize
from ingestion.runner import BusyError
from .config import Config
from .runner import Runner, QualityRejected
from .schema import initialize


def main():
    parser = argparse.ArgumentParser(description="LibSeat M2 SQL models and atomic publication")
    parser.add_argument("command", choices=("init", "build", "status"))
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--all", action="store_true")
    group.add_argument("--dirty", action="store_true")
    group.add_argument("--from", dest="from_date")
    group.add_argument("--business-date")
    parser.add_argument("--to", dest="to_date")
    parser.add_argument("--as-of")
    parser.add_argument("--expected-input-run-id")
    args = parser.parse_args()
    if bool(args.from_date) != bool(args.to_date):
        parser.error("--from and --to must be specified together")
    config = None
    try:
        config = Config.from_env()
        if args.command == "init":
            result = initialize(config)
        elif args.command == "status":
            result = Runner(config).status()
        else:
            result = Runner(config).build("all" if args.all else "range" if args.from_date else "daily" if args.business_date else "dirty", args.from_date, args.to_date, args.as_of,
                                          business_date=args.business_date, expected_input_run_id=args.expected_input_run_id)
        print(json.dumps(result, default=normalize, ensure_ascii=False))
        return 0
    except Exception as exc:
        print(json.dumps({"error": config.redact(str(exc)) if config else "Invalid M2 configuration", "type": type(exc).__name__}), file=sys.stderr)
        return 3 if isinstance(exc, QualityRejected) else 2 if isinstance(exc, BusyError) else 1


if __name__ == "__main__":
    sys.exit(main())
