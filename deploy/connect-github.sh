#!/bin/bash
# Puts a service that was copied to this server by hand on GitHub, so update-services can update it.
# First make an EMPTY PRIVATE repository on GitHub (no README). Then, on the server as root:
#   bash deploy/connect-github.sh /opt/some-site  owner/some-site
#   bash deploy/connect-github.sh /opt/tool.py    owner/tool      a single file gets its own folder
# It shows what would be uploaded and asks before anything leaves the server. Safe to run again.
set -euo pipefail
UNITS=${UNITS:-/etc/systemd/system}; TTY=${TTY:-/dev/tty}; GITHUB=${GITHUB:-git@github.com:}
main() {
[ "$(id -u)" = 0 ] || { echo "Run this as root."; exit 1; }
[ $# = 2 ] && [[ $2 =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ ]] || { sed -n '2,7p' "$0"; exit 2; }
for c in git ssh ssh-keygen; do command -v $c >/dev/null || { echo "$c is missing. Run: apt install git openssh-client"; exit 1; }; done
local target=${1%/} repo=$2 dir owner home key answer count
ask() { read -r -p "$1 (yes/no) " answer < "$TTY"; [ "$answer" = yes ]; }
if [ ! -e "$target" ] && [[ $target == *.* ]] && [ -d "${target%.*}" ]; then target=${target%.*}; fi   # moved by an earlier run
[ -e "$target" ] || { echo "$target doesn't exist."; exit 1; }
target=$(realpath "$target")
if [ -f "$target" ]; then dir=${target%.*}; else dir=$target; fi
case $dir in /|/opt|/srv|/home|/root|/etc|/var|/usr|/home/*[!/]) [[ $dir =~ ^/home/[^/]+$|^/[^/]*$ ]] && { echo "$dir is too broad. Give the project's own folder."; exit 1; };; esac
owner=$(stat -c %U "$target"); home=$(getent passwd "$owner" | cut -d: -f6)
as() { if [ "$owner" = root ]; then env HOME="$home" "$@"; else runuser -u "$owner" -- env HOME="$home" "$@"; fi; }

if [ -f "$target" ]; then
  # A single file moves into a folder of its own, and its service follows it.
  mapfile -t units < <(grep -lF -- "$target" "$UNITS"/*.service 2>/dev/null || true)
  echo "$target will move to $dir/$(basename "$target")${units:+, and $(basename -a "${units[@]}" | tr '\n' ' ')will use it there}."
  ask "Go on?" || exit 1
  [ ! -e "$dir" ] || { echo "$dir already exists."; exit 1; }
  install -d -o "$owner" -g "$(stat -c %G "$target")" "$dir"; cp -p "$target" "$dir/"
  for u in "${units[@]}"; do cp -p "$u" "$u.before-git"; sed -i "s#$target#$dir/$(basename "$target")#g" "$u"; done
  if [ ${#units[@]} -gt 0 ]; then
    systemctl daemon-reload; systemctl restart $(basename -a "${units[@]}"); sleep "${SETTLE:-5}"
    if ! systemctl is-active -q $(basename -a "${units[@]}"); then
      for u in "${units[@]}"; do mv "$u.before-git" "$u"; done
      systemctl daemon-reload; systemctl restart $(basename -a "${units[@]}"); rm -rf "$dir"
      echo "It doesn't run from the new folder, so everything is back as it was."; exit 1
    fi
  fi
  for u in "${units[@]}"; do rm -f "$u.before-git"; done
  rm -f "$target"
fi

# A key that opens this one repository and nothing else.
key=$home/.ssh/github-$(tr '/' '-' <<<"$repo")
as mkdir -p -m 700 "$home/.ssh"
[ -f "$key" ] || { ssh-keygen -q -t ed25519 -N '' -C "$(hostname) $repo" -f "$key"; chown "$owner:" "$key" "$key.pub"; }

cd "$dir"
[ -d .git ] || as git init -q -b main .
as git config core.sshCommand "ssh -i $key -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new"
as git remote remove origin 2>/dev/null || true
as git remote add origin "$GITHUB$repo.git"
[ -f .gitignore ] || printf '%s\n' '__pycache__/' '*.pyc' 'venv/' '.venv/' 'node_modules/' '.env*' '*.db' '*.sqlite*' '*.log' '*.pem' '*.key' 'id_*' | as tee .gitignore >/dev/null
as git add -A

echo; echo "== These files would go to https://github.com/$repo"
count=$(as git ls-files | wc -l); as git ls-files | head -60; [ "$count" -le 60 ] || echo "… and $((count - 60)) more"
echo; echo "== Lines that may be a password or token (look at them before you say yes)"
as git grep --cached -nIiE "(password|passwd|secret|token|api_?key|pin)['\"]?\s*[:=]\s*['\"]?[^'\" ]{4,}" | cut -c1-140 | head -20 || true
echo
ask "Upload these to the PRIVATE repository $repo?" || { as git reset -q 2>/dev/null || true; echo "Nothing was uploaded."; exit 1; }
if ! as git rev-parse -q --verify HEAD >/dev/null || ! as git diff --cached --quiet; then
  as git -c user.name="$(hostname)" -c user.email="server@localhost" -c commit.gpgsign=false commit -qm "What runs on $(hostname)"
fi

if ! as git ls-remote origin >/dev/null 2>&1; then
  echo; echo "== Give this server access"
  echo "Open  https://github.com/$repo/settings/keys/new"
  echo "Title: $(hostname).  Tick \"Allow write access\".  Key:"; echo; cat "$key.pub"; echo
  while ! as git ls-remote origin >/dev/null 2>&1; do ask "Is the key added?" || { echo "Run this again when it is."; exit 1; }; done
fi
if [ -n "$(as git ls-remote --heads origin)" ] && ! as git fetch -q origin main; then echo "The repository isn't empty and has no main branch."; exit 1; fi
as git push -q -u origin HEAD:main || { echo "GitHub refused: is the repository empty, and is write access ticked?"; exit 1; }
as git branch -q -M main; as git branch -q -u origin/main
echo; echo "Done. $dir is on GitHub, and update-services updates it every night."
echo "On your laptop: git clone https://github.com/$repo.git"
}
main "$@"
