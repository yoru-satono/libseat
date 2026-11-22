import argparse
import json
import sys

from .config import Config
from .contract import normalize
from .runner import BusyError, Runner
from .schema import initialize


def main():
    parser = argparse.ArgumentParser(description="LibSeat M1 snapshot ingestion")
    parser.add_argument("command", choices=("init", "run", "reconcile", "repair", "status", "prune"))
    parser.add_argument("--mode", choices=("full", "incremental"), default="full")
    args = parser.parse_args()
    config = None
    try:
        config = Config.from_env()
        runner = Runner(config)
        if args.command == "init":
            result = initialize(config)
        elif args.command == "status":
            result = runner.status()
        elif args.command == "prune":
            result = runner.prune()
        else:
            result = runner.run(args.command, args.mode if args.command == "run" else "full")
        print(json.dumps(result, default=normalize, ensure_ascii=False))
        return 3 if result.get("differences", 0) else 0
    except BusyError as exc:
        print(json.dumps({"error": str(exc), "type": "BUSY"}), file=sys.stderr)
        return 2
    except Exception as exc:
        message = config.redact(str(exc)) if config else "Missing or invalid M1 configuration"
        print(json.dumps({"error": message, "type": type(exc).__name__}), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
