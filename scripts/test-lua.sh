#!/usr/bin/env bash
# Runs every Lua test suite against a real Redis (default: starts a throwaway redis-server on port 6399).
# Needs: redis-server (or set REDIS_PORT to an existing Redis 7), python3, `pip install redis`.
set -euo pipefail
cd "$(dirname "$0")/.."
PORT="${REDIS_PORT:-6399}"
STARTED=""
if ! redis-cli -p "$PORT" ping >/dev/null 2>&1; then
  redis-server --port "$PORT" --save "" --appendonly no --daemonize yes >/dev/null
  STARTED=1
  sleep 1
fi
status=0
for suite in test_lua_scripts test_sliding_scripts test_leaky_bucket test_multi_policy; do
  echo "== $suite"
  python3 "common/src/test/lua/$suite.py" "$PORT" | tail -1 || status=1
done
[ -n "$STARTED" ] && redis-cli -p "$PORT" shutdown nosave >/dev/null 2>&1 || true
exit $status
