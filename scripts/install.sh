#!/bin/sh
set -eu
case "${1:-}" in
    java|dotnet) LIBSEAT_INSTALL_BACKEND=$1; shift ;;
    *) printf 'Usage: %s java|dotnet [docker compose options] command\n' "$0" >&2; exit 2 ;;
esac
cd "$(dirname "$0")/.."
export LIBSEAT_INSTALL_BACKEND
slot=${LIBSEAT_INSTALL_SLOT:-}
case "$slot" in
    *[!a-z0-9-]*) printf 'LIBSEAT_INSTALL_SLOT must use lowercase letters, digits and hyphens.\n' >&2; exit 2 ;;
esac
export LIBSEAT_INSTALL_NAME="libseat-install-$LIBSEAT_INSTALL_BACKEND${slot:+-$slot}"
exec docker compose -p "$LIBSEAT_INSTALL_NAME" -f compose.install.yml "$@"
