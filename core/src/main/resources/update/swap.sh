#!/bin/sh
# HomelabInv desktop swap script (SPEC-UPDATE 4.4). Started detached by the app, which then exits.
#   swap.sh <base> <old pid> <new version> <app folder name> <start|verify|rollback>
# start:    swap app.new in, start it with --post-update, roll back if it doesn't report "ok"
# verify:   the same, but the new version only runs its checks (--verify-only) and exits
# rollback: Help > About > Roll back: swap app and app.old, start the old version
# Exit codes: 10 the old app never exited, 11 a rename failed (nothing changed), 12 rolled back.
BASE="$1"; PID="$2"; NEW="$3"; APP="${4:-app}"; MODE="${5:-start}"
TIMEOUT="${HLINV_SWAP_TIMEOUT:-120}"
WAITS="${HLINV_SWAP_WAITS:-120}"   # 0.5 s polls for the old app to exit (60 s)
LAUNCHER="${HLINV_SWAP_LAUNCHER:-bin/HomelabInv}"
S="$BASE/update-status.json"
log() { echo "$(date '+%F %T') swap: $*"; }
status() {
  if [ -n "$2" ]; then
    printf '{"phase":"%s","to":"%s","reason":"%s"}\n' "$1" "$NEW" "$2" > "$S.tmp"
  else
    printf '{"phase":"%s","to":"%s"}\n' "$1" "$NEW" > "$S.tmp"
  fi
  mv -f "$S.tmp" "$S"
}
phase() { [ -f "$S" ] && sed -n 's/.*"phase" *: *"\([^"]*\)".*/\1/p' "$S" | head -n 1; }
NEWPID=""
start_app() {
  if [ "$(uname)" = "Darwin" ]; then
    open -n "$BASE/$APP" --args "$@"
  else
    nohup "$BASE/$APP/$LAUNCHER" "$@" >/dev/null 2>&1 &
    NEWPID=$!
  fi
}

log "mode $MODE, new version $NEW, waiting for pid $PID"
# 1. wait for the old app to exit (0.5 s polls, 60 s)
i=0
while kill -0 "$PID" 2>/dev/null; do
  i=$((i + 1))
  if [ "$i" -gt "$WAITS" ]; then log "the old app is still running; nothing changed"; exit 10; fi
  sleep 0.5
done
cd "$BASE" || exit 11

if [ "$MODE" = "rollback" ]; then
  [ -d "$APP.old" ] || { log "no $APP.old to roll back to"; exit 11; }
  mv "$APP" "$APP.rollback" && mv "$APP.old" "$APP" && mv "$APP.rollback" "$APP.old" || { log "rollback rename failed"; exit 11; }
  status rolled_back "rolled back by the user"
  log "rolled back by the user"
  start_app
  exit 0
fi

# 2.-3. swap the folders; on a failed second rename put the old one back
rm -rf "$APP.old"
if ! mv "$APP" "$APP.old"; then log "rename $APP failed"; exit 11; fi
if ! mv "$APP.new" "$APP"; then mv "$APP.old" "$APP"; log "rename $APP.new failed, restored"; exit 11; fi
# 4. macOS: drop the download quarantine flag
[ "$(uname)" = "Darwin" ] && xattr -dr com.apple.quarantine "$APP" 2>/dev/null
status swapped
log "swapped in $NEW"
# 5. start the new version
if [ "$MODE" = "verify" ]; then start_app --post-update "$NEW" --verify-only; else start_app --post-update "$NEW"; fi
# 6. health check: the new app writes phase "ok" once its window shows and it reached MySQL
waited=0
REASON=""
while [ "$waited" -lt $((TIMEOUT * 2)) ]; do
  [ "$(phase)" = "ok" ] && { log "$NEW reported ok"; exit 0; }
  if [ -n "$NEWPID" ] && ! kill -0 "$NEWPID" 2>/dev/null; then
    [ "$(phase)" = "ok" ] && { log "$NEW reported ok"; exit 0; }
    REASON="the new version exited before it was ready"
    break
  fi
  sleep 0.5
  waited=$((waited + 1))
done
[ -z "$REASON" ] && REASON="the new version didn't report ready within ${TIMEOUT} s"
# 7. roll back
log "rolling back: $REASON"
[ -n "$NEWPID" ] && kill "$NEWPID" 2>/dev/null
rm -rf "$APP.failed"
mv "$APP" "$APP.failed" && mv "$APP.old" "$APP"
status rolled_back "$REASON"
start_app --update-failed "$NEW"
exit 12
