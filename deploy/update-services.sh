#!/bin/bash
# Updates every service on this server from its git repository. Run as root:
#   update-services            update what has a new version
#   update-services check      only say what would change (AlphaAssets: rehearsed on a copy)
#   update-services report     show the last run again
# deploy/install-updates.sh puts it in /usr/local/bin and runs it every night.
#
# AlphaAssets goes through deploy/go-live.sh: backup, rehearsal, deploy, rollback.
# Other repositories: a deploy-* script that names their folder is used if there is one.
# Otherwise the new version is pulled, their service restarted, and put back if it won't run.
# A project with local edits, new dependencies or Docker is left alone and reported.
set -uo pipefail
APP=${APP:-/opt/AlphaAssets/WFA}; BIN=${BIN:-/usr/local/bin}; STATE=${STATE:-/var/lib/update-services}
LOG=$STATE/last-run.txt   # not in /var/log: DietPi empties that every hour

UNITS=${UNITS:-/etc/systemd/system}; LOCK=${LOCK:-/run/lock/update-services.lock}; ROOTS=${ROOTS:-/opt /srv /var/www /home /root /mnt/dietpi_userdata}
export GIT_TERMINAL_PROMPT=0
SUMMARY=(); FAILED=0; REPOS=()

note() { SUMMARY+=("$(printf '%-28s %s' "$1" "$2")"); }
fail() { FAILED=1; note "$1" "PROBLEM: $2"; }
g() {   # git in $1, as the folder's owner, so files keep their owner and root needs no exception
  local dir=$1 owner home; shift; owner=$(stat -c %U "$dir")
  if [ "$owner" = root ] || [ "$owner" = "$(id -un)" ]; then command git -c safe.directory="$dir" -C "$dir" "$@"
  else home=$(getent passwd "$owner" | cut -d: -f6); runuser -u "$owner" -- env HOME="$home" GIT_TERMINAL_PROMPT=0 git -C "$dir" "$@"; fi
}
own_units() { find "$UNITS" -maxdepth 1 -type f -name '*.service' ! -name update-services.service ! -name 'cloudflared*' -printf '%f\n' 2>/dev/null | sort; }
units_of() {   # services that run from folder $1
  local u; for u in $(own_units); do
    systemctl show -p WorkingDirectory -p ExecStart "$u" 2>/dev/null | grep -qE "$(sed 's/[.[\*^$+?(){}|]/\\&/g' <<<"$1")(/|[ ;]|\$)" && echo "$u"
  done; return 0
}
running() { local u; for u in "$@"; do systemctl is-active -q "$u" || return 1; done; }

update_repo() {
  local dir=$1 name old new branch script units changed; name=$(basename "$dir"); [ "$dir" = "$APP" ] && name=AlphaAssets
  echo; echo "== $name ($dir)"
  g "$dir" remote get-url origin >/dev/null 2>&1 || { note "$name" "not updated: it has no GitHub address"; return; }
  g "$dir" fetch -q origin || { fail "$name" "could not reach GitHub"; return; }
  branch=$(g "$dir" symbolic-ref -q --short HEAD) || { note "$name" "not updated: no branch is checked out"; return; }
  old=$(g "$dir" rev-parse HEAD); new=$(g "$dir" rev-parse -q --verify "origin/$branch") || { note "$name" "not updated: $branch is not on GitHub"; return; }
  [ "$old" = "$new" ] && { note "$name" "up to date (${old:0:7})"; return; }
  g "$dir" merge-base --is-ancestor "$old" "$new" || { fail "$name" "the server has commits that GitHub doesn't"; return; }
  [ -z "$(g "$dir" status --porcelain --untracked-files=no)" ] || { fail "$name" "files were edited on the server; not touched"; return; }
  g "$dir" log --oneline --no-decorate "$old..$new" | head -10

  if [ "$dir" = "$APP" ]; then
    local tmp flag=(); tmp=$(mktemp); [ "$MODE" = check ] && flag=(--check)
    if g "$dir" show "$new:deploy/go-live.sh" > "$tmp" && APP=$APP bash "$tmp" "${flag[@]}" </dev/null 9>&-; then
      if [ "$MODE" = check ]; then note "$name" "new version ${new:0:7} passed its rehearsal; nothing changed yet"
      else note "$name" "UPDATED ${old:0:7} -> ${new:0:7}"; fi
    else fail "$name" "new version ${new:0:7} was not kept; details above"; fi
    rm -f "$tmp"
    # Each run leaves a backup. Keep the first one (before the big upgrade) and the last six.
    ls -d "$(dirname "$APP")"/backups/before-go-live-* 2>/dev/null | sort | sed 1d | head -n -6 | xargs -r -d '\n' rm -rf
    return
  fi

  script=$(grep -lF -- "$dir" "$BIN"/deploy-* 2>/dev/null | head -1)
  changed=$(g "$dir" diff --name-only "$old" "$new")
  if [ -z "$script" ] && { ls "$dir"/docker-compose.y*ml "$dir"/compose.y*ml >/dev/null 2>&1 || grep -qE '(^|/)(requirements[^/]*\.txt|package(-lock)?\.json|pyproject\.toml)$' <<<"$changed"; }; then
    fail "$name" "${new:0:7} needs an install or build step; it has no deploy script, so not touched"; return; fi
  [ "$MODE" = check ] && { note "$name" "would update ${old:0:7} -> ${new:0:7}"; return; }
  mapfile -t units < <(units_of "$dir")
  if [ -n "$script" ]; then "$script" </dev/null 9>&- || { fail "$name" "$(basename "$script") failed"; return; }
  else
    g "$dir" merge -q --ff-only "$new" || { fail "$name" "could not pull"; return; }
    [ ${#units[@]} -gt 0 ] && systemctl restart "${units[@]}"
  fi
  sleep "${SETTLE:-6}"
  if [ ${#units[@]} -gt 0 ] && ! running "${units[@]}"; then
    if [ -z "$script" ]; then g "$dir" reset -q --hard "$old"; systemctl restart "${units[@]}"; fail "$name" "${new:0:7} would not run; ${old:0:7} is back"
    else fail "$name" "its service is not running"; fi
    return
  fi
  note "$name" "UPDATED ${old:0:7} -> ${new:0:7}"
}

work() {
  exec 9>"$LOCK"; flock -n 9 || { echo "An update is already running."; exit 1; }
  echo "$(hostname), $(date '+%Y-%m-%d %H:%M'), $MODE"
  local d r u found
  [ -d "$APP/.git" ] && REPOS+=("$APP")
  while IFS= read -r d; do d=${d%/.git}; [ "$d" = "$APP" ] || REPOS+=("$d")
  done < <(for r in $ROOTS; do [ -d "$r" ] && find "$r" -maxdepth 4 -name .git -type d -not -path '*/node_modules/*' -not -path '*/.*/*/.git' 2>/dev/null; done | sort -u)
  for d in "${REPOS[@]}"; do update_repo "$d"; done
  for u in $(own_units); do
    [ "$(systemctl is-enabled "$u" 2>/dev/null)" = enabled ] || continue
    found=no; for d in "${REPOS[@]}"; do units_of "$d" | grep -qxF "$u" && found=yes; done
    if systemctl is-failed -q "$u"; then fail "$u" "this service has failed"
    elif [ $found = no ]; then note "$u" "not updated: it doesn't run from a git folder"; fi
  done
  # What connects this server to the internet (deploy/go-public.sh) comes from apt, not git.
  if [ "$MODE" = update ] && dpkg -s cloudflared >/dev/null 2>&1; then
    found=$(dpkg-query -W -f '${Version}' cloudflared)
    if apt-get update -qq >/dev/null 2>&1 && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --only-upgrade cloudflared >/dev/null 2>&1; then
      d=$(dpkg-query -W -f '${Version}' cloudflared)
      if [ "$d" = "$found" ]; then note cloudflared "up to date ($d)"
      else systemctl restart cloudflared; sleep 5
        if running cloudflared; then note cloudflared "UPDATED $found -> $d"; else fail cloudflared "$d doesn't run"; fi; fi
    else fail cloudflared "could not check for a new version"; fi
  fi
  echo; echo "===== SUMMARY ====="; printf '%s\n' "${SUMMARY[@]:-Nothing found to update.}"
  # Use the newest copy of this script from now on.
  if [ "$MODE" = update ] && [ -f "$APP/deploy/update-services.sh" ] && bash -n "$APP/deploy/update-services.sh"; then
    install -m 755 "$APP/deploy/update-services.sh" "$BIN/update-services"; fi
  if [ $FAILED = 0 ]; then rm -f "$STATE/problem"; else touch "$STATE/problem"; fi
  [ $FAILED = 0 ] && echo "ALL GOOD" || echo "SOMETHING NEEDS A LOOK"
  exit $FAILED
}

[ "$(id -u)" = 0 ] || { echo "Run this as root."; exit 1; }
MODE=${1:-update}; mkdir -p "$STATE"
case $MODE in check|update) ;; report) cat "$LOG" 2>/dev/null || echo "It hasn't run yet."; exit;;
  *) echo "Use: update-services [check|update|report]"; exit 2;; esac
if [ "${2:-}" = --worker ]; then work; fi
# The work runs on its own, so closing the terminal can't stop an update half-way.
: > "$LOG"; setsid bash "$0" "$MODE" --worker >"$LOG" 2>&1 </dev/null & pid=$!
tail -n +1 -f --pid=$pid "$LOG"; wait $pid; RESULT=$?
{ echo "######## $MODE, result $RESULT"; cat "$LOG"; } >> "$STATE/history.txt"
tail -n 5000 "$STATE/history.txt" > "$STATE/h.tmp" && mv "$STATE/h.tmp" "$STATE/history.txt"
exit $RESULT
