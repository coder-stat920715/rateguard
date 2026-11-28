#!/usr/bin/env bash
# Raises the per-IP auth limit so user seeding is not throttled, and (optionally) the global limit for the 10k rps run.
# Needs ADMIN credentials: ADMIN_EMAIL / ADMIN_PASSWORD. Remember to run perf/restore.sh afterwards.
set -euo pipefail
BASE="${BASE_URL:-http://localhost:8080}"
TOKEN=$(curl -s "$BASE/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"${ADMIN_EMAIL:?}\",\"password\":\"${ADMIN_PASSWORD:?}\"}" | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')
AUTH="Authorization: Bearer $TOKEN"
policies=$(curl -s "$BASE/admin/rate-limits" -H "$AUTH")
find_id() { echo "$policies" | python3 -c "import sys,json; ps=json.load(sys.stdin); print(next(p['id'] for p in ps if $1))"; }
AUTH_IP=$(find_id "p['scope']=='IP' and p['api']=='auth'")
GLOBAL=$(find_id "p['scope']=='GLOBAL' and p['api'] is None")
curl -s -X PUT "$BASE/admin/rate-limits/$AUTH_IP" -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"scope":"IP","api":"auth","algorithm":"SLIDING_WINDOW_COUNTER","capacity":100000,"timeUnit":"MINUTES","windowAmount":1,"enabled":true}' >/dev/null
curl -s -X PUT "$BASE/admin/rate-limits/$GLOBAL" -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"scope":"GLOBAL","algorithm":"SLIDING_WINDOW_COUNTER","capacity":1000000,"timeUnit":"SECONDS","windowAmount":1,"enabled":true}' >/dev/null
echo "auth IP limit -> 100000/min and global limit -> 1000000/s (policies $AUTH_IP and $GLOBAL). Run perf/restore.sh when done."
