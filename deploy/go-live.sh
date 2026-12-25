#!/bin/bash
# Go live safely. Run ON THE SERVER as root:
#   ssh root@<server> 'cd /opt/AlphaAssets/WFA && runuser -u dietpi -- env HOME=/home/dietpi git fetch -q origin && git -c safe.directory=/opt/AlphaAssets/WFA show origin/main:deploy/go-live.sh | bash'
# The folder is the service's (dietpi), so git refuses a plain call by root, and what root fetched the nightly update couldn't write to.
#
# 1. backs up every database (and checks the copy)   2. tries the new version on that copy
# 3. deploys only if that passed                     4. puts everything back if the site doesn't answer
# Add "-s -- --check" after bash to stop after step 2: nothing live changes.
set -euo pipefail
SERVICE=${SERVICE:-alphaassets}; APP=${APP:-/opt/AlphaAssets/WFA}; URL=${URL:-http://127.0.0.1:5050/login}
DEPLOY=${DEPLOY:-deploy-alphaassets}; CHECK_ONLY=no; [ "${1:-}" = "--check" ] && CHECK_ONLY=yes
main() {
DATA=$(dirname "$APP"); STAMP=$(date +%Y%m%d-%H%M%S); SAFE=$DATA/backups/before-go-live-$STAMP
say() { echo; echo "== $*"; }
[ -d "$APP/.git" ] || { echo "No git checkout at $APP. Set APP=/path/to/WFA."; exit 1; }
OWNER=$(stat -c '%U:%G' "$APP"); RUN_AS=$(systemctl show -p User --value "$SERVICE" 2>/dev/null || true); RUN_AS=${RUN_AS:-root}
PY=$(systemctl show -p ExecStart --value "$SERVICE" 2>/dev/null | grep -oE '/[^ ;]*python[0-9.]*' | head -1 || true); PY=${PY:-python3}
git() { command git -c safe.directory="$APP" -C "$APP" "$@"; }
[ -z "$(git status --porcelain --untracked-files=no)" ] || { echo "The code on the server has local edits. Sort those out first:"; git status --short; exit 1; }
FREE_MB=$(df -Pm "$DATA" | awk 'NR==2{print $4}'); USED_MB=$(du -smc "$DATA"/*.db "$DATA"/workspaces 2>/dev/null | tail -1 | cut -f1)
[ "$FREE_MB" -gt $((USED_MB * 5 + 300)) ] || { echo "Not enough free disk space ($FREE_MB MB)."; exit 1; }
git fetch -q origin; OLD=$(git rev-parse HEAD); NEW=$(git rev-parse origin/main)
umask 077; mkdir -p "$SAFE"; NEXT=$(mktemp -d); trap 'rm -rf "$NEXT"' EXIT
git archive "$NEW" | tar -x -C "$NEXT"

say "1/4 Backup to $SAFE"
# backup.py finds the data next to its own folder, so run it from there.
mkdir "$DATA/.wfa-next"; trap 'rm -rf "$NEXT" "$DATA/.wfa-next"' EXIT
cp "$NEXT/backup.py" "$NEXT/vault.py" "$DATA/.wfa-next/"; "$PY" "$DATA/.wfa-next/backup.py" --dest "$SAFE" --keep 14
COPY=$(find "$SAFE" -mindepth 1 -maxdepth 1 -type d | sort | tail -1)
"$PY" "$DATA/.wfa-next/backup.py" --verify "$COPY"
[ -d "$DATA/workspaces/_deleted" ] && tar -czf "$SAFE/deleted-databases.tar.gz" -C "$DATA/workspaces" _deleted
echo "$OLD" > "$SAFE/old-commit"

say "2/4 Rehearsal on the copy (this can take a few minutes on an old PC)"
"$PY" "$NEXT/deploy/rehearse.py" --backup "$COPY" --old-code "$APP" || { echo; echo "STOPPED. The live app was not touched."; exit 1; }
if [ $CHECK_ONLY = yes ]; then echo; echo "Check finished. The live app was not touched. Backup kept in $SAFE"; exit 0; fi

put_back() {
  trap - ERR; say "Something failed: putting the old version and data back"
  systemctl stop "$SERVICE" || true
  git reset -q --hard "$OLD"; chown -R "$OWNER" "$APP"
  for f in auth.db finance.db; do [ -f "$COPY/$f" ] && { rm -f "$DATA/$f-wal" "$DATA/$f-shm" "$DATA/$f-journal"; cp "$COPY/$f" "$DATA/$f"; }; done
  cp "$COPY"/workspaces/*.db "$DATA/workspaces/" 2>/dev/null || true
  own_data; systemctl start "$SERVICE"; echo "Old version is back. Backup kept in $SAFE"; exit 1
}
own_data() { chown "$RUN_AS": "$DATA"/*.db "$DATA"/.wfa_secret_key 2>/dev/null || true; chown -R "$RUN_AS": "$DATA/workspaces"; }

say "3/4 Deploy"
trap put_back ERR
"$DEPLOY"
[ "$(git rev-parse HEAD)" = "$NEW" ] || { echo "$DEPLOY did not move the code to $NEW"; false; }
own_data; systemctl restart "$SERVICE"

say "4/4 Health check"
ok=no; for _ in $(seq 60); do curl -fsS -o /dev/null -m 5 "$URL" 2>/dev/null && { ok=yes; break; }; sleep 2; done
[ $ok = yes ] || { journalctl -u "$SERVICE" -n 30 --no-pager || true; false; }
trap - ERR
echo; echo "LIVE on ${NEW:0:7} (was ${OLD:0:7}). Backup kept in $SAFE"
}
main "$@"
