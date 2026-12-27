#!/usr/bin/env bash
# Stops the throwaway server started with the same work folder.
W=$1; [ -f "$W/pids" ] && kill $(cat "$W/pids") 2>/dev/null
B=$(ls -d /usr/lib/postgresql/*/bin | sort -V | tail -1); C="$B/pg_ctl -D $W/pg/data -m immediate stop"
if [ "$(id -u)" = 0 ]; then su postgres -c "cd /tmp; $C"; else $C; fi
