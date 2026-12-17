#!/bin/sh
# Agent rollback guard (SPEC-UPDATE 5.4), run by the launcher before each agent start.
# update-status.json phase "switched" = a new jar is waiting to prove itself: count the start.
# On the 4th start (three failed starts) swap current.txt and previous.txt, write "rolled_back"
# and exit 1. The new agent writes phase "ok" once it is registered and printing.
BASE="${1:-$(cd "$(dirname "$0")" && pwd -P)}"
S="$BASE/update-status.json"
[ -f "$S" ] || exit 0
field() { sed -n "s/.*\"$1\" *: *\"\{0,1\}\([^\",}]*\)\"\{0,1\}.*/\1/p" "$S" | head -n 1; }
PHASE="$(field phase)"
[ "$PHASE" = "switched" ] || exit 0
FROM="$(field from)"; TO="$(field to)"; ATTEMPTS="$(field attempts)"
ATTEMPTS=$(( ${ATTEMPTS:-0} + 1 ))
log() { echo "$(date '+%F %T') update-guard: $*" >> "$BASE/update.log"; }
if [ "$ATTEMPTS" -ge 4 ] && [ -f "$BASE/previous.txt" ]; then
  CUR="$(cat "$BASE/current.txt")"; PREV="$(cat "$BASE/previous.txt")"
  printf '%s\n' "$PREV" > "$BASE/current.txt.tmp" && mv -f "$BASE/current.txt.tmp" "$BASE/current.txt"
  printf '%s\n' "$CUR" > "$BASE/previous.txt.tmp" && mv -f "$BASE/previous.txt.tmp" "$BASE/previous.txt"
  printf '{"phase":"rolled_back","from":"%s","to":"%s","attempts":%s,"reason":"%s"}\n' \
    "$FROM" "$TO" "$ATTEMPTS" "the new version failed to start 3 times" > "$S.tmp" && mv -f "$S.tmp" "$S"
  log "rolled back $TO -> $FROM after $((ATTEMPTS - 1)) failed starts"
  exit 1
fi
printf '{"phase":"switched","from":"%s","to":"%s","attempts":%s}\n' "$FROM" "$TO" "$ATTEMPTS" > "$S.tmp" && mv -f "$S.tmp" "$S"
log "start $ATTEMPTS of $TO"
exit 0
