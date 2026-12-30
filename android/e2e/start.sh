#!/usr/bin/env bash
# Starts a throwaway Let Talk server on this machine, on port 5431: a new Postgres built from the project's own SQL files, PostgREST (the
# program Supabase uses for the database), the project's own Edge Functions, and small stand-ins for sign-in and storage (gateway.mjs).
# No real keys, no production data, nothing leaves this machine. Needs Postgres 16 with its pg_cron package, node 22, a postgrest program.
# Usage: start.sh <postgrest program> <empty work folder>
set -u; HERE=$(cd "$(dirname "$0")" && pwd); REPO=$(cd "$HERE/../.." && pwd); PGRST=$1; W=$2; mkdir -p "$W/sql"; W=$(cd "$W" && pwd)
B=$(ls -d /usr/lib/postgresql/*/bin | sort -V | tail -1); PSQL="psql -q -h 127.0.0.1 -p 5499 -U postgres -d postgres"
cp "$HERE/00_supabase_stub.sql" "$REPO"/supabase_schema.sql "$REPO"/supabase_migration_v*.sql "$REPO"/android/server-NOT-APPLIED/*.sql "$W/sql/"
# Group calls: the shared, not yet applied server part lives on its own branch.
git -C "$REPO" fetch -q --depth 1 origin feat/group-calls-spec && git -C "$REPO" show FETCH_HEAD:docs/NOT_APPLIED_09_group_calls.sql > "$W/sql/09_group_calls.sql" || { echo "no group call SQL"; exit 1; }
mkdir -p "$W/pg"; chmod -R a+rX "$W"
if [ "$(id -u)" = 0 ]; then chown postgres "$W/pg"; run() { su postgres -c "cd /tmp; $1"; }; else run() { bash -c "$1"; }; fi
run "$B/initdb -U postgres -A trust -D $W/pg/data >/dev/null && $B/pg_ctl -D $W/pg/data -o '-p 5499 -k $W/pg -c listen_addresses=127.0.0.1 -c shared_preload_libraries=pg_cron -c cron.use_background_workers=on' -l $W/pg/log -w start >/dev/null" || { echo "Postgres didn't start (is its pg_cron package there? postgresql-16-cron)"; exit 1; }
for f in 00_supabase_stub supabase_schema $(cd "$W/sql" && ls supabase_migration_v?_*.sql supabase_migration_v10_*.sql supabase_migration_v11_*.sql | sed 's/\.sql$//' | sort -V) 09_group_calls 09b_group_calls_call_again 09c_group_calls_two_devices 09d_group_calls_ring_once 09e_group_calls_shared_phone 09f_group_calls_server_clock 09g_group_calls_fresh_invites supabase_migration_v13_remove_old_call_data; do
  $PSQL -v ON_ERROR_STOP=1 -f "$W/sql/$f.sql" > "$W/sql.log" 2>&1 || { echo "SQL FAILED: $f"; cat "$W/sql.log"; exit 1; }; echo "sql: $f"
done
export E2E_JWT="only-for-tests-$(printf 'x%.0s' {1..40})" E2E_WORK="$W" E2E_FUNCTIONS="$REPO/supabase/functions"
cat > "$W/rest.conf" <<C
db-uri = "postgres://authenticator@127.0.0.1:5499/postgres"
db-schemas = "public,auth,storage"
db-extra-search-path = "public,extensions"
db-anon-role = "anon"
jwt-secret = "$E2E_JWT"
server-host = "127.0.0.1"
server-port = 5430
C
"$PGRST" "$W/rest.conf" > "$W/rest.log" 2>&1 & echo $! > "$W/pids"
(cd "$W" && npm init -y >/dev/null && npm i --silent --no-audit --no-fund @supabase/supabase-js@2 jose@5) || exit 1
cp "$HERE/gateway.mjs" "$HERE/smoke.mjs" "$W/"   # next to node_modules
cd "$W" && { nohup node --experimental-strip-types --no-warnings gateway.mjs > gateway.log 2>&1 & echo $! >> "$W/pids"; }
for i in $(seq 1 40); do curl -sf --noproxy '*' -o /dev/null http://127.0.0.1:5431/__test/ready && echo "server ready" && exit 0; sleep 1; done
echo "server did not start"; tail -n 20 "$W/gateway.log" "$W/rest.log"; exit 1
