#!/bin/bash
# Puts AlphaAssets on the internet at your own address, with HTTPS, through a Cloudflare Tunnel.
# No open ports on the router and no VPN for visitors. Run on the server as root:
#   bash deploy/go-public.sh app.example.com     asks for the tunnel's token
#   bash deploy/go-public.sh --undo              back to the home network only
# First: a domain on Cloudflare, and a tunnel (Networking > Tunnels > Create Tunnel).
# The app is locked down BEFORE the tunnel opens. If it doesn't start that way, it is put back.
set -euo pipefail
SERVICE=${SERVICE:-alphaassets}; APP=${APP:-/opt/AlphaAssets/WFA}; UNITS=${UNITS:-/etc/systemd/system}; TTY=${TTY:-/dev/tty}
PORT=${PORT:-5050}; TRIES=${TRIES:-60}
main() {
local host=${1:-} dropin=$UNITS/$SERVICE.service.d/public.conf token contact line py headers
say() { echo; echo "== $*"; }
[ "$(id -u)" = 0 ] || { echo "Run this as root."; exit 1; }
[ -f "$APP/app.py" ] || { echo "AlphaAssets isn't at $APP."; exit 1; }
local_ok() { for _ in $(seq "$TRIES"); do curl -fsS -o /dev/null -m 5 "http://127.0.0.1:$PORT/login" 2>/dev/null && return 0; sleep 2; done; return 1; }
home_only() { rm -f "$dropin"; systemctl daemon-reload; systemctl restart "$SERVICE"; }

if [ "$host" = --undo ]; then
  # The tunnel closes first, so the app is never public without its protections.
  if [ -f "$UNITS/cloudflared.service" ]; then
    cloudflared service uninstall || true
    systemctl stop cloudflared 2>/dev/null || true
    systemctl is-active -q cloudflared && { echo "The tunnel is still running, so nothing else was changed."; exit 1; }
  fi
  home_only; local_ok && echo "Done. AlphaAssets is on the home network only: port $PORT." || { echo "It doesn't answer: journalctl -u $SERVICE -n 30"; exit 1; }
  exit 0
fi
host=${host#https://}; host=${host%%/*}
[[ $host =~ ^([a-z0-9-]+\.)+[a-z]{2,}$ ]] || { sed -n '2,8p' "$0"; exit 2; }
grep -q WFA_CARRIER "$APP/features/accounts_auth.py" || { echo "Update the app first: update-services"; exit 1; }
if [ "${UNSAFE:-}" != yes ]; then
  [ -f "$UNITS/$SERVICE.service.d/secure.conf" ] || { echo "Encrypt and lock down the server first: bash deploy/secure.sh"; exit 1; }
  bash "$APP/deploy/secure.sh" --owner-has-two-step || { echo "Set up two-step sign-in for the owner first: in the app, Account > Two-step sign-in."; exit 1; }
fi

say "1/4 What is needed"
py=$(systemctl show -p ExecStart --value "$SERVICE" 2>/dev/null | grep -oE '/[^ ;]*python[0-9.]*' | head -1 || true); py=${py:-python3}
export DEBIAN_FRONTEND=noninteractive
if ! "$py" -c 'import waitress' 2>/dev/null; then
  echo "Installing waitress, a web server made for real traffic (Flask's own is for development)."
  case $py in /usr/bin/*|python3) apt-get update -qq; apt-get install -y -qq python3-waitress >/dev/null;; *) "$py" -m pip install -q waitress;; esac
  "$py" -c 'import waitress' || { echo "waitress could not be installed. Nothing was changed."; exit 1; }
fi
if ! command -v cloudflared >/dev/null; then
  echo "Installing cloudflared from Cloudflare's own package source."
  mkdir -p -m 755 /usr/share/keyrings
  curl -fsSL https://pkg.cloudflare.com/cloudflare-main.gpg -o /usr/share/keyrings/cloudflare-main.gpg
  chmod 644 /usr/share/keyrings/cloudflare-main.gpg
  echo "deb [signed-by=/usr/share/keyrings/cloudflare-main.gpg] https://pkg.cloudflare.com/cloudflared any main" > /etc/apt/sources.list.d/cloudflared.list
  apt-get update -qq; apt-get install -y -qq cloudflared >/dev/null
fi
echo "Ready."

if [ ! -f "$UNITS/cloudflared.service" ]; then
  echo; echo "Paste the tunnel's token, or the whole install command Cloudflare shows. It stays hidden."
  read -r -s -p "Token: " line < "$TTY"; echo
  token=$(grep -oE 'eyJ[A-Za-z0-9_+/=-]{40,}' <<<"$line" | head -1 || true)
  [ -n "$token" ] || { echo "That has no token in it. Nothing was changed."; exit 1; }
fi
echo; echo "An email or phone number for the privacy page, so people can reach you. Anyone can see it."
read -r -p "Contact (Enter to skip): " contact < "$TTY"
contact=$(tr -d '"\\%$\n' <<<"$contact")
[ -n "$contact" ] || contact=$(sed -n 's/^Environment="WFA_CONTACT=\(.*\)"$/\1/p' "$dropin" 2>/dev/null || true)   # a second run keeps it

say "2/4 Locking the app down"
mkdir -p "$(dirname "$dropin")"
cat > "$dropin" <<EOF
# Made by deploy/go-public.sh. Undo: bash deploy/go-public.sh --undo
[Service]
Environment=WFA_HTTPS=1
Environment=WFA_HOST=127.0.0.1
Environment=WFA_PORT=$PORT
Environment=WFA_CARRIER=Cloudflare
Environment="WFA_CONTACT=$contact"
EOF
systemctl daemon-reload; systemctl restart "$SERVICE"
headers=""; local_ok && headers=$(curl -sS -m 10 -D - -o /dev/null -H 'X-Forwarded-Proto: https' "http://127.0.0.1:$PORT/login" || true)
if ! grep -qi '^strict-transport-security' <<<"$headers"; then
  journalctl -u "$SERVICE" -n 15 --no-pager 2>/dev/null || true
  home_only; echo "The app didn't start in its public form, so it is back as it was. Nothing is public."; exit 1
fi
echo "It now answers only to this server itself, and sign-in cookies need HTTPS."

say "3/4 The tunnel"
if [ -n "${token:-}" ]; then cloudflared service install "$token" >/dev/null 2>&1 || { home_only; echo "Cloudflare didn't accept the token. The app is back as it was."; exit 1; }; fi
systemctl restart cloudflared
echo "Now, in Cloudflare, open this tunnel > Routes > Add route > Published application:"
echo "   Hostname     $host"
echo "   Service URL  http://localhost:$PORT"
echo "Waiting for https://$host (up to 15 minutes; Ctrl+C is safe, run this again later)"

say "4/4 Trying it the way a visitor does"
local site=${SITE:-https://$host} ok=no
for _ in $(seq "${WAIT:-90}"); do headers=$(curl -sS -m 10 -D - -o /dev/null "$site/login" 2>/dev/null || true)
  grep -qi '^strict-transport-security: max-age=31536000' <<<"$headers" && grep -qE '^HTTP/[0-9.]+ 200' <<<"$headers" && { ok=yes; break; }; sleep "${PAUSE:-10}"; done
if [ $ok = no ]; then
  echo "It doesn't answer there yet. The last reply began with: $(head -1 <<<"${headers:-nothing}")"
  echo "Check the route in Cloudflare, then run this again. To go back: bash deploy/go-public.sh --undo"; exit 1
fi
echo; echo "PUBLIC: https://$host"
echo "The old address (port $PORT) no longer opens from other devices. Phones that send bank messages need the new one."
}
main "$@"
