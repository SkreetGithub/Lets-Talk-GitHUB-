#!/usr/bin/env bash
# Does the server file that removes old call connection data (server-NOT-APPLIED/supabase_migration_v13...) do exactly what it says, and does the
# way back work? A throwaway Postgres on port 5498 with the project's own SQL files and the real timer (pg_cron). Nothing real, nothing leaves this machine.
# Usage: old-call-data-check.sh <empty work folder>. Takes about 2 minutes (it waits for the timer). Needs Postgres and its pg_cron package.
set -u; HERE=$(cd "$(dirname "$0")" && pwd); REPO=$(cd "$HERE/../.." && pwd); N="$REPO/android/server-NOT-APPLIED"; mkdir -p "$1"; W=$(cd "$1" && pwd); BAD=0
B=$(ls -d /usr/lib/postgresql/*/bin | sort -V | tail -1); P="psql -X -q -At -h 127.0.0.1 -p 5498 -U postgres -d postgres"
mkdir -p "$W/pg"; chmod a+rx "$W"
if [ "$(id -u)" = 0 ]; then chown postgres "$W/pg"; run() { su postgres -c "cd /tmp; $1"; }; else run() { bash -c "$1"; }; fi
run "$B/initdb -U postgres -A trust -D $W/pg/data >/dev/null && $B/pg_ctl -D $W/pg/data -o '-p 5498 -k $W/pg -c listen_addresses=127.0.0.1 -c shared_preload_libraries=pg_cron -c cron.use_background_workers=on' -l $W/pg/log -w start >/dev/null" || { echo "no Postgres with pg_cron"; tail -5 "$W/pg/log"; exit 1; }
trap 'run "$B/pg_ctl -D $W/pg/data -m immediate stop >/dev/null"' EXIT
file() { $P -v ON_ERROR_STOP=1 -f "$1" > "$W/out" 2>&1 || { echo "WRONG $(basename "$1") failed: $(grep -m1 ERROR "$W/out")"; BAD=1; }; }
q() { $P -c "$1" 2>&1; }
is() { if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "WRONG $1: '$2', expected '$3'"; BAD=1; fi; }
left() { q "select coalesce(string_agg(id, ' ' order by id), '') from $1"; }
V13="$N/supabase_migration_v13_remove_old_call_data.sql"; UNDO="$N/supabase_migration_v13_UNDO.sql"

file "$HERE/00_supabase_stub.sql"; file "$REPO/supabase_schema.sql"
for f in $(ls "$REPO"/supabase_migration_v*.sql | sort -V); do file "$f"; done
q "insert into auth.users(id, email) values ('00000000-0000-4000-8000-00000000000a','ana@example.test'), ('00000000-0000-4000-8000-00000000000b','ben@example.test')"
A=00000000-0000-4000-8000-00000000000a; H=00000000-0000-4000-8000-00000000000b
note() { q "insert into call_signals(id, call_id, type, sender_id, sdp, timestamp) values ('$1', 'CALL', 'offer', '$A', 'x', now() + interval '$2')"; }
q "insert into calls(id, caller_id, callee_id, status, timestamp) values ('CALL', '$A', '$H', 'ended', now() - interval '40 days')"
q "insert into chats(id, participants) values ('c', array['$A','$H']); insert into messages(id, chat_id, sender_id, receiver_id, content, timestamp) values ('M', 'c', '$A', '$H', 'hi', now() - interval '40 days')"
is "a call and a message to start with" "$(left calls)/$(left messages)" "CALL/M"

echo "-- the live server today: no group calls yet"
note before "-40 days"
file "$V13"
is "notes from before stay at first" "$(q 'select remove_old_call_data()')/$(left call_signals)" "0/before"
q "update call_signals set received_at = now() - interval '61 minutes'"
note slowclock "-3 days"; note fastclock "3 days"; note m59 "0"; note m61 "0"; note faked "0"
q "update call_signals set received_at = now() - interval '59 minutes' where id = 'm59'; update call_signals set received_at = now() - interval '61 minutes' where id = 'm61'; update call_signals set received_at = 'infinity' where id = 'faked'"
is "older than an hour is removed, and a made-up time too" "$(q 'select remove_old_call_data()')" "3"
is "the rest stays, whatever the phone's clock said" "$(left call_signals)" "fastclock m59 slowclock"
is "the call list and messages stay" "$(left calls)/$(left messages)" "CALL/M"
is "a second time removes nothing more" "$(q 'select remove_old_call_data()')" "0"
for r in anon authenticated; do is "$r can't start it" "$(q "set role $r; select remove_old_call_data()" | grep -c 'permission denied')" 1; done
ME="set request.jwt.claims = '{\"sub\":\"$A\",\"role\":\"authenticated\"}'; set role authenticated"
is "the app can still send and read notes" "$(q "$ME; insert into call_signals(id, call_id, type, sender_id, sdp) values ('app','CALL','answer','$A','y'); select count(*) from call_signals")" 4
is "but not remove any" "$(q "$ME; delete from call_signals; reset role; select count(*) from call_signals")" 4

echo "-- group calls come later"
git -C "$REPO" fetch -q --depth 1 origin feat/group-calls-spec && git -C "$REPO" show FETCH_HEAD:docs/NOT_APPLIED_09_group_calls.sql > "$W/09.sql" || { echo "WRONG no group call SQL"; BAD=1; }
file "$W/09.sql"; for x in b c d e; do file "$(ls "$N"/09${x}_*.sql)"; done
q "insert into group_calls(id, host_id, created_at) values ('G', '$A', now() - interval '3 days'); insert into group_call_participants(call_id, user_id) values ('G', '$A')"
gnote() { q "insert into group_call_signals(id, call_id, from_id, to_id, type, created_at) values ('$1', 'G', '$A', '$H', 'offer', now() + interval '$2')"; }
gnote slow "-2 hours"
is "without 09f the time is the computer's own, so nothing is removed" "$(q 'select remove_old_call_data()')/$(left group_call_signals)" "0/slow"
file "$(ls "$N"/09f_*.sql)"; file "$(ls "$N"/09g_*.sql)"
gnote new "-2 hours"
is "with 09f: the old one goes, a new one from a slow computer stays" "$(q 'select remove_old_call_data()')/$(left group_call_signals)" "1/new"
is "the group call and its people stay" "$(left group_calls)/$(q 'select count(*) from group_call_participants')" "G/1"

echo "-- run twice, the timer, the way back"
file "$V13"
is "run twice: one timer, not two" "$(q "select count(*), min(schedule) from cron.job")" "1|23 * * * *"
is "and the hour isn't started anew" "$(q "select count(*) from call_signals where received_at < now() - interval '58 minutes'")" 1
q "update call_signals set received_at = now() - interval '2 hours' where id in ('m59', 'slowclock')"
q "select cron.alter_job(jobid, schedule => '* * * * *') from cron.job" >/dev/null     # every minute, only to not wait an hour here
for i in $(seq 1 75); do [ "$(q "select count(*) from cron.job_run_details where status = 'succeeded'")" -ge 1 ] && break; sleep 1; done
is "the timer removed them by itself" "$(left call_signals)" "app fastclock"
is "and says it went well" "$(q "select distinct status from cron.job_run_details where end_time is not null")" succeeded
file "$V13"; is "run again: back to once an hour" "$(q "select schedule from cron.job")" "23 * * * *"
file "$UNDO"; file "$UNDO"
is "way back: no timer, no function, no column" "$(q "select (select count(*) from cron.job), (select count(*) from pg_proc where proname = 'remove_old_call_data'), (select count(*) from information_schema.columns where table_name = 'call_signals' and column_name = 'received_at')")" "0|0|0"
is "the app still sends notes after it" "$(q "$ME; insert into call_signals(id, call_id, type, sender_id, sdp) values ('after','CALL','answer','$A','y'); select count(*) from call_signals")" 3
file "$V13"; is "and it can be put in again" "$(q "select count(*) from cron.job")/$(q 'select remove_old_call_data()')" "1/0"

echo "-- the table is busy at that moment"
file "$UNDO"
($P -c "begin; lock table call_signals; select pg_sleep(9); commit" >/dev/null &) ; sleep 1
$P -v ON_ERROR_STOP=1 -f "$V13" > "$W/out" 2>&1; is "it gives up with an error" "$(grep -c 'lock timeout' "$W/out")" 1
is "and has changed nothing" "$(q "select (select count(*) from cron.job), (select count(*) from pg_proc where proname = 'remove_old_call_data')")" "0|0"
echo "RESULT old-call-data=$([ $BAD = 0 ] && echo PASS || echo FAIL)"; exit $BAD
