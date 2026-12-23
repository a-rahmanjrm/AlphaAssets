#!/bin/bash
# Encrypts AlphaAssets' data on this server and locks the app in. Run on the server as root:
#   bash deploy/secure.sh                       encrypt, lock down, back up every night. Safe to run again
#   bash deploy/secure.sh --check               what is and isn't protected. Changes nothing
#   bash deploy/secure.sh --ask-after-restart   keep the key off the disk: after each restart of the
#                                               server the app waits until you run --unlock
#   bash deploy/secure.sh --unlock              type the passphrase after a restart
#   bash deploy/secure.sh --start-by-itself     the key stays on the disk again (the usual way)
#   bash deploy/secure.sh --undo                decrypt everything
# The app stops for a minute or two while its databases are converted.
set -euo pipefail
SERVICE=${SERVICE:-alphaassets}; APP=${APP:-/opt/AlphaAssets/WFA}; UNITS=${UNITS:-/etc/systemd/system}; TTY=${TTY:-/dev/tty}
KEYS=${KEYS:-/etc/alphaassets}; RUN=${RUN:-/run/alphaassets}; LIB=${LIB:-/opt/alphaassets-lib}; URL=${URL:-http://127.0.0.1:5050/login}; TRIES=${TRIES:-60}
main() {
[ "$(id -u)" = 0 ] || { echo "Run this as root."; exit 1; }
[ -f "$APP/vault.py" ] || { echo "Update the app first: update-services"; exit 1; }
DATA=$(dirname "$APP"); DROPIN=$UNITS/$SERVICE.service.d/secure.conf; BACKUPS=$DATA/backups; umask 077
PY=$(systemctl show -p ExecStart --value "$SERVICE" 2>/dev/null | grep -oE '/[^ ;]*python[0-9.]*' | head -1 || true); PY=${PY:-python3}
KEY=$KEYS/key; [ -f "$KEYS/key.locked" ] && KEY=$RUN/key
say() { echo; echo "== $*"; }
py() { env WFA_KEY_FILE="$KEY" PYTHONPATH="$APP:$LIB" PYTHONDONTWRITEBYTECODE=1 "$PY" "$@"; }
answers() { for _ in $(seq "$TRIES"); do curl -fsS -o /dev/null -m 5 "$URL" 2>/dev/null && return 0; sleep 2; done; return 1; }
live() { py -c 'import sys, backup
from pathlib import Path
found, _ = backup.sources(Path(sys.argv[1]))
print(*{str(p.resolve()) for p in [*found.values(), *Path(sys.argv[1], "workspaces", "_deleted").glob("*.db")]}, sep="\n")' "$DATA"; }
owner_two_step() { [ "$(py -c 'import sys, vault
c = vault.connect(sys.argv[1], read_only=True)
print(c.execute("SELECT COUNT(*) FROM users WHERE role = '"'owner'"' AND totp_secret IS NOT NULL").fetchone()[0])' "$DATA/auth.db" 2>/dev/null)" = 1 ]; }
case ${1:-} in
  --check) check; exit 0;;
  --owner-has-two-step) owner_two_step; exit $?;;
  --unlock) unlock; exit 0;;
  --ask-after-restart) ask_after_restart; exit 0;;
  --start-by-itself) start_by_itself; exit 0;;
  --undo) undo; exit 0;;
  "") ;; *) sed -n '2,11p' "$0"; exit 2;;
esac
[ $# = 0 ] && [ -f "$KEYS/key.locked" ] && [ ! -f "$KEY" ] && { echo "The key is locked. First: bash deploy/secure.sh --unlock"; exit 1; }

say "1/5 The encryption library"
install -d -m 755 "$LIB"
if ! "$PY" -c "import sys; sys.path.insert(0, '$LIB'); import sqlcipher3" 2>/dev/null; then
  "$PY" -m pip --version >/dev/null 2>&1 || { apt-get update -qq; DEBIAN_FRONTEND=noninteractive apt-get install -y -qq python3-pip >/dev/null; }
  # Only this exact, checked file is accepted. Readable by the app, writable by root alone.
  (umask 022; "$PY" -m pip install -q --root-user-action=ignore --no-deps --only-binary :all: --require-hashes --upgrade --target "$LIB" -r "$APP/deploy/sqlcipher.txt")
fi
"$PY" -c "import sys; sys.path.insert(0, '$LIB'); import sqlcipher3; print('SQLite', sqlcipher3.sqlite_version, 'with SQLCipher')"

say "2/5 The key"
install -d -m 700 "$KEYS"
if [ -f "$KEY" ]; then echo "This server already has one."
else
  if live_plain=$(PYTHONPATH="$APP" "$PY" "$APP/vault.py" scan "$DATA" 2>/dev/null); [ ! -f "$DATA/auth.db" ] || ! grep -qF "$DATA/auth.db" <<<"$live_plain"; then
    echo "The data is already encrypted, but its key isn't here. Put your saved copy in $KEY (one line), then run this again."; exit 1; fi
  "$PY" "$APP/vault.py" newkey "$KEY.new"
  echo "This is the only thing that opens your data and your backups:"; echo; cat "$KEY.new"; echo
  echo "Save it now in a password manager, NOT on this server. If this disk dies and you don't"
  echo "have it, your backups are useless. Don't send it to anyone, and don't paste it in a chat."
  local typed; read -r -p "Saved? Type its last 4 letters to go on: " typed < "$TTY"
  if [ "${typed^^}" != "$(tail -c 5 "$KEY.new" | head -c 4)" ]; then rm -f "$KEY.new"; echo "That isn't right. Nothing was changed."; exit 1; fi
  mv "$KEY.new" "$KEY"; sync
fi

say "3/5 Encrypting the data"
local files safe; mapfile -t files < <(live)
[ ${#files[@]} -gt 0 ] || { echo "No databases found."; exit 1; }
local used free; used=$(du -cm "${files[@]}" | tail -1 | cut -f1); free=$(df -Pm "$DATA" | awk 'NR==2{print $4}')
[ "$free" -gt $((used * 4 + 100)) ] || { echo "Not enough free disk space ($free MB)."; exit 1; }
systemctl stop "$SERVICE"
safe=$BACKUPS/before-encryption-$(date +%Y%m%d-%H%M%S)
trap 'echo "Something failed. Putting it back as it was."; back' ERR
if [ -n "$(PYTHONPATH="$APP" "$PY" -c 'import sys, vault; print(*[f for f in sys.argv[1:] if vault.is_plain(f)])' "${files[@]}")" ]; then
  py "$APP/backup.py" --dest "$safe" --keep 14
  py "$APP/vault.py" encrypt "${files[@]}"
else echo "Already encrypted."; fi

say "4/5 Locking the app in"
drop_in locked; systemctl daemon-reload; systemctl start "$SERVICE"
if ! answers; then
  echo "It doesn't start with every limit in place. Trying with the encryption alone."
  journalctl -u "$SERVICE" -n 8 --no-pager 2>/dev/null || true
  drop_in key-only; systemctl daemon-reload; systemctl restart "$SERVICE"; answers || false
  echo "NOTE: the app runs encrypted, but without the extra limits. Send the lines above to get that fixed."
fi
trap - ERR
echo "The app is running on encrypted data."
py "$APP/vault.py" backups "$DATA"

say "5/5 A backup every night at 03:15, the last 14 kept, encrypted"
cat > "$UNITS/alphaassets-backup.service" <<EOF
[Unit]
Description=Back up the AlphaAssets databases

[Service]
Type=oneshot
ExecStart=$PY $APP/backup.py --dest $BACKUPS/nightly --keep 14
Environment=PYTHONDONTWRITEBYTECODE=1
Nice=10
EOF
printf '%s\n' '[Unit]' 'Description=Back up AlphaAssets every night' '' '[Timer]' 'OnCalendar=*-*-* 03:15:00' 'Persistent=true' '' '[Install]' 'WantedBy=timers.target' > "$UNITS/alphaassets-backup.timer"
chmod 644 "$UNITS"/alphaassets-backup.{service,timer}
systemctl daemon-reload; systemctl enable alphaassets-backup.timer; systemctl restart alphaassets-backup.timer
if systemctl start alphaassets-backup.service; then echo "The first one is done."; else echo "PROBLEM: the first backup failed: journalctl -u alphaassets-backup"; fi
check
}

drop_in() {   # $1: locked, or key-only
  mkdir -p "$(dirname "$DROPIN")"
  { echo "# Made by deploy/secure.sh. The key reaches the app through systemd; its own user can't read the file."
    echo "[Service]"; echo "LoadCredential=wfa-key:$KEY"
    if [ "$1" = locked ]; then
      cat <<EOF
UMask=0077
NoNewPrivileges=yes
CapabilityBoundingSet=
ProtectSystem=strict
ReadWritePaths=$DATA
ReadOnlyPaths=$APP
InaccessiblePaths=-$BACKUPS -$KEYS
PrivateTmp=yes
PrivateDevices=yes
ProtectProc=invisible
ProtectClock=yes
ProtectHostname=yes
ProtectKernelTunables=yes
ProtectKernelModules=yes
ProtectKernelLogs=yes
ProtectControlGroups=yes
RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX AF_NETLINK
RestrictNamespaces=yes
RestrictRealtime=yes
RestrictSUIDSGID=yes
LockPersonality=yes
SystemCallArchitectures=native
SystemCallFilter=@system-service
SystemCallErrorNumber=EPERM
EOF
      [[ $PY$APP =~ /(home|root)/ ]] || echo "ProtectHome=yes"
    fi; } > "$DROPIN"
  chmod 644 "$DROPIN"; chmod 755 "$(dirname "$DROPIN")"
}
back() {
  trap - ERR; set +e; local files; mapfile -t files < <(live)
  systemctl stop "$SERVICE"; rm -f "$DROPIN"; systemctl daemon-reload
  py "$APP/vault.py" decrypt "${files[@]}" >/dev/null || echo "A copy from before is in $safe"
  systemctl start "$SERVICE"; answers && echo "The app runs again, not encrypted." || echo "The app doesn't answer: journalctl -u $SERVICE -n 30"
  exit 1
}
undo() {
  [ -f "$KEY" ] || { echo "The key isn't here (or is locked), so nothing can be decrypted."; exit 1; }
  local files answer; mapfile -t files < <(live)
  read -r -p "This makes the data readable to anyone who gets the disk. Type yes to go on: " answer < "$TTY"; [ "$answer" = yes ] || exit 1
  systemctl stop "$SERVICE"; py "$APP/vault.py" decrypt "${files[@]}"
  rm -f "$DROPIN"; systemctl daemon-reload; systemctl start "$SERVICE"
  answers && echo "Decrypted. The key stays in $KEY, because your backups are still encrypted with it." || echo "It doesn't answer: journalctl -u $SERVICE -n 30"
}

ask_after_restart() {
  [ -f "$DROPIN" ] && [ -f "$KEYS/key" ] || { echo "Run secure.sh first (or it already asks)."; exit 1; }
  local one two; echo "Choose a passphrase of at least 12 characters. Your saved key still works if you forget it."
  read -r -s -p "Passphrase: " one < "$TTY"; echo; read -r -s -p "Again: " two < "$TTY"; echo
  [ "$one" = "$two" ] && [ ${#one} -ge 12 ] || { echo "Too short, or not the same twice. Nothing was changed."; exit 1; }
  openssl enc -aes-256-cbc -pbkdf2 -iter 600000 -salt -pass fd:3 -in "$KEYS/key" -out "$KEYS/key.new" 3<<<"$one"
  install -d -m 700 "$RUN"; openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -pass fd:3 -in "$KEYS/key.new" -out "$RUN/key" 3<<<"$one"
  cmp -s "$KEYS/key" "$RUN/key" || { rm -f "$KEYS/key.new" "$RUN/key"; echo "The locked copy didn't check out. Nothing was changed."; exit 1; }
  sed -i "s#^LoadCredential=.*#LoadCredential=wfa-key:$RUN/key#; s#^InaccessiblePaths=.*#& -$RUN#" "$DROPIN"
  systemctl daemon-reload; systemctl restart "$SERVICE"
  if ! answers; then rm -f "$KEYS/key.new"; sed -i "s#^LoadCredential=.*#LoadCredential=wfa-key:$KEYS/key#" "$DROPIN"; systemctl daemon-reload; systemctl restart "$SERVICE"; echo "It didn't start that way, so nothing changed."; exit 1; fi
  mv "$KEYS/key.new" "$KEYS/key.locked"; shred -u "$KEYS/key"; sync
  echo "Done. After every restart or power cut, AlphaAssets stays closed until you run:"; echo "  bash $APP/deploy/secure.sh --unlock"
}
unlock() {
  [ -f "$KEYS/key.locked" ] || { echo "Nothing is locked."; exit 0; }
  local one; read -r -s -p "Passphrase: " one < "$TTY"; echo; install -d -m 700 "$RUN"
  if ! openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -pass fd:3 -in "$KEYS/key.locked" -out "$RUN/key.new" 3<<<"$one" 2>/dev/null \
     || ! WFA_KEY_FILE="$RUN/key.new" PYTHONPATH="$LIB" "$PY" "$APP/vault.py" scan "$KEYS" >/dev/null 2>&1; then rm -f "$RUN/key.new"; echo "That isn't the passphrase."; exit 1; fi
  mv "$RUN/key.new" "$RUN/key"; systemctl reset-failed "$SERVICE" 2>/dev/null || true; systemctl restart "$SERVICE"
  answers && echo "AlphaAssets is open." || { echo "It doesn't answer: journalctl -u $SERVICE -n 30"; exit 1; }
}
start_by_itself() {
  [ -f "$KEYS/key.locked" ] && [ -f "$RUN/key" ] || { echo "Unlock it first, or it already starts by itself."; exit 1; }
  cp "$RUN/key" "$KEYS/key"; sync; sed -i "s#^LoadCredential=.*#LoadCredential=wfa-key:$KEYS/key#" "$DROPIN"
  systemctl daemon-reload; systemctl restart "$SERVICE"; answers || { echo "It doesn't answer: journalctl -u $SERVICE -n 30"; exit 1; }
  rm -f "$KEYS/key.locked" "$RUN/key"; echo "Done. It starts by itself, and the key is in $KEYS/key."
}

check() {
  local plain age ssh open
  line() { printf '%-4s %s\n' "$1" "$2"; }
  say "What is protected"
  if plain=$(PYTHONPATH="$APP" "$PY" "$APP/vault.py" scan "$DATA" 2>/dev/null); then line OK "all databases and backups in $DATA are encrypted"
  else line NO "these can be read by anyone who gets the disk:"; sed 's/^NOT ENCRYPTED: /        /' <<<"$plain"; fi
  if grep -q '^ProtectSystem=strict' "$DROPIN" 2>/dev/null; then line OK "the app can only write to its own data"; else line NO "the app isn't locked in"; fi
  if [ -f "$KEYS/key.locked" ]; then line OK "the key isn't on the disk: you unlock it after each restart"
  elif [ -f "$KEYS/key" ]; then line NOTE "the key is on this disk, so whoever takes the whole PC has both. See --ask-after-restart"; fi
  if owner_two_step; then line OK "the owner uses two-step sign-in"; else line NO "the owner has no two-step sign-in: in the app, Account > Two-step sign-in"; fi
  age=$(find "$BACKUPS/nightly" -maxdepth 2 -name manifest.json -mmin -2880 2>/dev/null | wc -l)
  [ "$age" -gt 0 ] && line OK "backed up in the last 2 days" || line NO "no nightly backup in the last 2 days"
  [ "$(stat -c %m "$BACKUPS" 2>/dev/null || true)" = "$(stat -c %m "$DATA")" ] && line NOTE "the backups are on the same disk as the data. Copy $BACKUPS/nightly to another one now and then"
  ssh=$(sshd -T 2>/dev/null || true)
  if grep -qi '^passwordauthentication yes' <<<"$ssh"; then line NOTE "SSH accepts passwords. Keys are safer, but set yours up and test it before turning passwords off"; fi
  open=$(ss -Hltnp 2>/dev/null | awk '$4 !~ /^(127\.|\[::1\]|\[::ffff:127)/ {n=$4; sub(/.*:/,"",n); p=$6; gsub(/users:\(\("|".*/,"",p); print n" ("p")"}' | sort -nu | paste -sd, | sed 's/,/, /g' || true)
  line NOTE "ports other devices on your network can reach: ${open:-none}"
}
main "$@"
