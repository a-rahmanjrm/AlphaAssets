#!/bin/bash
# Sets up nightly updates of every service, on the server itself. Run there as root, once:
#   curl -fsSL https://raw.githubusercontent.com/a-rahmanjrm/AlphaAssets/main/deploy/install-updates.sh | bash
# Another time of day:  ... | AT=02:00 bash        To remove it:  ... | bash -s -- --remove
set -euo pipefail
main() {
AT=${AT:-04:30}; BIN=${BIN:-/usr/local/bin}; UNITS=${UNITS:-/etc/systemd/system}; PROFILE=${PROFILE:-/etc/profile.d}
SRC=${SRC:-https://raw.githubusercontent.com/a-rahmanjrm/AlphaAssets/main/deploy/update-services.sh}
[ "$(id -u)" = 0 ] || { echo "Run this as root."; exit 1; }
if [ "${1:-}" = --remove ]; then
  systemctl disable --now update-services.timer 2>/dev/null || true
  rm -f "$UNITS"/update-services.{service,timer} "$BIN/update-services" "$PROFILE/update-services.sh"
  systemctl daemon-reload; echo "Nightly updates are removed. Your services keep running."; exit 0
fi
[[ $AT =~ ^([01][0-9]|2[0-3]):[0-5][0-9]$ ]] || { echo "AT must look like 04:30"; exit 1; }
for tool in git curl flock setsid tar; do command -v $tool >/dev/null || { echo "Please install $tool first: apt install $tool"; exit 1; }; done
tmp=$(mktemp); trap 'rm -f "$tmp"' EXIT
curl -fsSL "$SRC" -o "$tmp"; bash -n "$tmp"; install -m 755 "$tmp" "$BIN/update-services"

cat > "$UNITS/update-services.service" <<EOF
[Unit]
Description=Update every service on this server from GitHub
Wants=network-online.target
After=network-online.target

[Service]
Type=oneshot
Environment=HOME=/root
ExecStart=$BIN/update-services update
TimeoutStartSec=3h
Nice=10
EOF
cat > "$UNITS/update-services.timer" <<EOF
[Unit]
Description=Update every service every night

[Timer]
OnCalendar=*-*-* $AT:00
Persistent=true

[Install]
WantedBy=timers.target
EOF
cat > "$PROFILE/update-services.sh" <<'EOF'
[ -e /var/lib/update-services/problem ] && echo "The last service update needs a look: update-services report"
true
EOF
systemctl daemon-reload; systemctl enable update-services.timer; systemctl restart update-services.timer
echo; echo "Done. Every service on $(hostname) is updated each night at $AT ($(date +%Z) time)."
echo "Try it now without changing anything:   update-services check"
echo "Update now:                             update-services"
echo "See the last report:                    update-services report"
}
main "$@"
