import argparse
import json
import sys
from ingestion.contract import normalize
from modeling.config import Config
from .schema import initialize
from .workflow import Workflow


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('command',choices=('init','recover','extract','reconcile','model','finish'))
    args=parser.parse_args()
    try:
        if args.command=='init':
            result=initialize(Config.from_env())
        elif args.command=='recover':
            from .client import Client
            result=Workflow().recover(Client())
        else:
            result=Workflow().execute(args.command,json.load(sys.stdin))
        print(json.dumps(result,default=normalize))
        return 0
    except Exception as exc:
        print(json.dumps({'phase':args.command,'error_type':type(exc).__name__}),file=sys.stderr)
        return 1


if __name__=='__main__':
    sys.exit(main())
