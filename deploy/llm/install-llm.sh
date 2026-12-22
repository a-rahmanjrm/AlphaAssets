#!/bin/bash
# Installs the small language model that reads bank messages (service: wfa-llm).
# For an old 64-bit PC with no AVX and 2 GB of RAM, on Debian or DietPi. Safe to run again.
#
#   sudo bash deploy/llm/install-llm.sh --check           look only, change nothing
#   sudo bash deploy/llm/install-llm.sh                   install or update
#   sudo bash deploy/llm/install-llm.sh --fallback        the smaller, faster model
#   sudo bash deploy/llm/install-llm.sh --bin-dir DIR     use llama-server and llama-quantize built on
#                                                         another PC (a build here takes an hour or two)
#   sudo bash deploy/llm/install-llm.sh --model-file F    use a GGUF file you copied over
#   sudo bash deploy/llm/install-llm.sh --build-only DIR  only build the programs into DIR (no root needed)
#   sudo bash deploy/llm/install-llm.sh --remove          stop and remove it
#
# It listens on 127.0.0.1 only, and runs as its own user that can't open the app's data.
set -euo pipefail

BASE=/opt/wfa-llm
SERVICE=wfa-llm
PORT=8081                                    # the app's default (WFA_LLM_URL)

# llama.cpp, as shipped inside this source package. Same file, same hash, for everyone.
SRC_URL=https://files.pythonhosted.org/packages/6c/50/e3eba8a25c3927659da15d80bdc3f5ce8692f4f7cda16eeabde5185e1164/llama_cpp_python-0.3.38.tar.gz
SRC_SHA=0570c9736b5e2a239b651da18687238eeba7fc2369dcdfd8cbb009dc1321e23f

# Q4_0 on purpose: the only 4-bit format with fast code for a CPU without AVX.
MODEL_NAME=qwen3-0.6b
MODEL_URL=https://huggingface.co/ggml-org/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-f16.gguf
MODEL_MB=1600
FALLBACK_NAME=qwen2.5-0.5b
FALLBACK_URL=https://huggingface.co/bartowski/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/Qwen2.5-0.5B-Instruct-Q4_0.gguf
FALLBACK_MB=360
# Hashes weren't available when this was written. The first download is compared with the
# hash the site states, printed, and pinned in $BASE/models/*.sha256. Set MODEL_SHA=… to demand one.
MODEL_SHA=${MODEL_SHA:-}

say()  { printf '%s\n' "$*"; }
die()  { printf 'STOP: %s\n' "$*" >&2; exit 1; }
has()  { grep -qwm1 "$1" /proc/cpuinfo; }
need() { [ -n "${2:-}" ] || die "$1 needs a value"; }

CHECK=0 REMOVE=0 BIN_DIR="" MODEL_FILE="" BUILD_ONLY="" SKIP_TEST=0
while [ $# -gt 0 ]; do
  case $1 in
    --check) CHECK=1 ;;
    --remove) REMOVE=1 ;;
    --skip-test) SKIP_TEST=1 ;;
    --fallback) MODEL_NAME=$FALLBACK_NAME MODEL_URL=$FALLBACK_URL MODEL_MB=$FALLBACK_MB ;;
    --bin-dir) need "$1" "${2:-}"; BIN_DIR=$(realpath "$2"); shift ;;
    --model-file) need "$1" "${2:-}"; MODEL_FILE=$(realpath "$2"); shift ;;
    --build-only) need "$1" "${2:-}"; mkdir -p "$2"; BUILD_ONLY=$(realpath "$2"); shift ;;
    -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
    *) die "unknown option $1" ;;
  esac
  shift
done

if [ $REMOVE = 1 ]; then
  [ "$(id -u)" = 0 ] || die "run it with sudo"
  systemctl disable --now $SERVICE 2>/dev/null || true
  rm -f /etc/systemd/system/$SERVICE.service
  systemctl daemon-reload
  rm -rf "$BASE"
  userdel $SERVICE 2>/dev/null || true
  say "Removed. The app keeps working: messages it can't read wait for you."
  exit 0
fi

# ── the machine ──────────────────────────────────────────────────────────────
[ "$(uname -m)" = x86_64 ] || die "this needs a 64-bit system; this one is $(uname -m)"
MARCH=core2
if [ -z "$BUILD_ONLY" ]; then
  has lm || die "this CPU is 32-bit (a Core Duo is, a Core 2 Duo is not)"
  has ssse3 || die "this CPU has no SSSE3, so a message would take many minutes"
fi
mb() { awk -v k="$1:" '$1 == k { print int($2 / 1024) }' /proc/meminfo; }
RAM=$(mb MemTotal) FREE=$(mb MemAvailable) SWAP=$(mb SwapTotal) CORES=$(nproc)
at=$BASE; while [ ! -d "$at" ]; do at=$(dirname "$at"); done
[ -n "$BUILD_ONLY" ] && at=$BUILD_ONLY
DISK=$(df -Pm "$at" | awk 'NR == 2 { print $4 }')
say "CPU: $(sed -n 's/^model name[^:]*: //p' /proc/cpuinfo | head -1), $CORES core(s), AVX: $(has avx && echo yes || echo no)"
say "Memory: $RAM MB, $FREE MB available, swap $SWAP MB. Disk: $DISK MB free."
if [ -z "$BUILD_ONLY" ]; then
  [ "$RAM" -ge 1700 ] || die "2 GB of RAM is the least this can run with"
  [ "$FREE" -ge 500 ] || die "less than 500 MB is available now. Stop something else first"
fi
WILL_BUILD=0
if [ -z "$BIN_DIR" ] && ! [ -x "$BASE/bin/llama-server" -a "$(cat "$BASE/bin/source.sha256" 2>/dev/null)" = "$SRC_SHA" ]; then
  WILL_BUILD=1
  [ $((RAM + SWAP)) -ge 2900 ] || die "building needs more swap here. On DietPi: /boot/dietpi/func/dietpi-set_swapfile 2048
      Or build on a faster PC with --build-only, copy the two files over, and use --bin-dir"
fi
NEED_MB=$((MODEL_MB + 600 + WILL_BUILD * 2500))
[ "$DISK" -ge $NEED_MB ] || die "$NEED_MB MB of disk space is needed"
if [ $WILL_BUILD = 1 ]; then say "It will build llama.cpp here. On a Core 2 PC allow an hour or two."; fi
if [ $CHECK = 1 ]; then say "This PC can run it."; exit 0; fi

# ── build ────────────────────────────────────────────────────────────────────
build() {   # build DIR → DIR/llama-server, DIR/llama-quantize
  local out=$1 work jobs=1
  for tool in cmake g++ make curl; do command -v $tool >/dev/null || die "$tool is missing: apt-get install build-essential cmake curl"; done
  # A power cut or a closed window must not cost hours: what is already compiled stays.
  work=$(ls -dt "$out"/build.*/ 2>/dev/null | head -1 || true); work=${work%/}
  if [ -n "$work" ] && { [ -f "$work/unpacked" ] || [ -f "$work/b/CMakeCache.txt" ]; }; then
    say "Continuing the build that was interrupted ($(find "$work/b" -name '*.o' -size +0 2>/dev/null | wc -l) files already compiled)."
    # Files that were being written when the power went may be empty or cut short: make those again.
    find "$work/b" \( -name '*.o' -o -name '*.a' \) -size 0 -delete 2>/dev/null || true
    find "$work/b" -name '*.o' -printf '%T@ %p\n' 2>/dev/null | sort -rn | head -8 | cut -d' ' -f2- | tr '\n' '\0' | xargs -0 -r rm -f || true
    find "$work/b" -name '*.a' -delete 2>/dev/null || true
    rm -f "$work/b/bin/llama-server" "$work/b/bin/llama-quantize"
  else
    rm -rf "$out"/build.*/
    work=$(mktemp -d "$out/build.XXXXXX")
    say "Downloading llama.cpp…"
    curl -fsSL --proto '=https' --retry 3 -o "$work/src.tar.gz" "$SRC_URL"
    echo "$SRC_SHA  $work/src.tar.gz" | sha256sum -c --quiet || die "the source file isn't the expected one"
    mkdir "$work/src"
    tar -xzf "$work/src.tar.gz" -C "$work/src" --strip-components=3 --no-same-owner --wildcards '*/vendor/llama.cpp/*'
    sync; touch "$work/unpacked"
  fi
  if [ "$RAM" -ge 6000 ]; then jobs=$CORES; fi          # a compile step can take 1 GB
  say "Building with $jobs job(s)…"
  cmake -S "$work/src" -B "$work/b" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF \
    -DGGML_SSE42=OFF -DGGML_AVX=OFF -DGGML_AVX2=OFF -DGGML_BMI2=OFF -DGGML_FMA=OFF -DGGML_F16C=OFF -DGGML_AVX512=OFF \
    -DGGML_OPENMP=OFF -DGGML_CCACHE=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_APP=OFF \
    -DLLAMA_BUILD_UI=OFF -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_OPENSSL=OFF \
    -DCMAKE_C_FLAGS=-march=$MARCH -DCMAKE_CXX_FLAGS=-march=$MARCH > "$out/build.log" 2>&1 || die "cmake failed: see $out/build.log"
  nice -n 19 cmake --build "$work/b" --target llama-server llama-quantize -j "$jobs" >> "$out/build.log" 2>&1 \
    || die "the build failed: see $out/build.log. Run this again to continue; if it fails at the same place, delete $work first"
  install -m 755 "$work/b/bin/llama-server" "$work/b/bin/llama-quantize" "$out/"
  echo "$SRC_SHA" > "$out/source.sha256"
  sync; rm -rf "$work"
}

if [ -n "$BUILD_ONLY" ]; then
  build "$BUILD_ONLY"
  say "Done: $BUILD_ONLY/llama-server and llama-quantize. Copy that folder to the server and use --bin-dir."
  say "(The server's Linux must be as new as this one, or newer.)"
  exit 0
fi

[ "$(id -u)" = 0 ] || die "run it with sudo"
command -v systemctl >/dev/null || die "this needs systemd"
id $SERVICE >/dev/null 2>&1 || useradd --system --no-create-home --home-dir "$BASE" --shell /usr/sbin/nologin $SERVICE
mkdir -p "$BASE/bin" "$BASE/models"
chmod 755 "$BASE" "$BASE/bin" "$BASE/models"
if [ -n "$BIN_DIR" ]; then
  [ -x "$BIN_DIR/llama-server" ] || die "$BIN_DIR has no llama-server"
  cp -f --remove-destination "$BIN_DIR/llama-server" "$BASE/bin/"
  [ -x "$BIN_DIR/llama-quantize" ] && cp -f --remove-destination "$BIN_DIR/llama-quantize" "$BASE/bin/"
  rm -f "$BASE/bin/source.sha256"
elif [ $WILL_BUILD = 1 ]; then
  missing=()
  command -v g++ >/dev/null || missing+=(build-essential)
  command -v cmake >/dev/null || missing+=(cmake)
  command -v curl >/dev/null || missing+=(curl ca-certificates)
  if [ ${#missing[@]} -gt 0 ]; then apt-get update -q && apt-get install -y -q --no-install-recommends "${missing[@]}"; fi
  build "$BASE/bin"
fi
"$BASE/bin/llama-server" --version >/dev/null 2>&1 || die "llama-server doesn't start on this PC (wrong CPU type, or built on a newer Linux)"

# ── the model ────────────────────────────────────────────────────────────────
MODEL=$BASE/models/$MODEL_NAME-q4_0.gguf
pin() { sha256sum "$MODEL" | cut -d' ' -f1 > "$MODEL.sha256"; }
gguf() { [ "$(head -c4 "$1")" = GGUF ] || die "$1 isn't a model file"; }
if [ -n "$MODEL_FILE" ]; then
  gguf "$MODEL_FILE"
  [ -z "$MODEL_SHA" ] || echo "$MODEL_SHA  $MODEL_FILE" | sha256sum -c --quiet || die "the model file isn't the expected one"
  MODEL=$BASE/models/$(basename "$MODEL_FILE" | tr -cd 'A-Za-z0-9._-')
  cp -f "$MODEL_FILE" "$MODEL"; pin
elif [ -f "$MODEL" ] && [ -f "$MODEL.sha256" ] && [ "$(sha256sum "$MODEL" | cut -d' ' -f1)" = "$(cat "$MODEL.sha256")" ]; then
  say "The model is already here."
else
  RAW=$BASE/models/download.gguf
  say "Downloading $MODEL_NAME (about $MODEL_MB MB)…"
  # The site states the file's hash in a header before it redirects.
  stated=$(curl -fsSI --proto '=https' "$MODEL_URL" | tr -d '\r"' | awk 'tolower($1) == "x-linked-etag:" { print $2 }' || true)
  [ -f "$RAW" ] && say "Continuing the download that was interrupted."
  curl -fL --proto '=https' --proto-redir '=https' --retry 5 -C - -o "$RAW" "$MODEL_URL"
  gguf "$RAW"
  got=$(sha256sum "$RAW" | cut -d' ' -f1)
  want=${MODEL_SHA:-$(cat "$BASE/models/$MODEL_NAME.source.sha256" 2>/dev/null || true)}
  if [ -n "$want" ] && [ "$got" != "$want" ]; then rm -f "$RAW"; die "the model file changed: $got, expected $want"; fi
  if [ -z "$want" ] && [[ $stated =~ ^[0-9a-f]{64}$ ]] && [ "$got" != "$stated" ]; then rm -f "$RAW"; die "the download is damaged. Run this again"; fi
  echo "$got" > "$BASE/models/$MODEL_NAME.source.sha256"
  say "Model file sha256, pinned from now on: $got"
  case $MODEL_URL in
    *[fF]16.gguf)
      [ -x "$BASE/bin/llama-quantize" ] || die "llama-quantize is missing from --bin-dir"
      say "Making the small Q4_0 file…"
      nice -n 19 "$BASE/bin/llama-quantize" "$RAW" "$MODEL.new" Q4_0 "$CORES" > "$BASE/models/quantize.log" 2>&1 \
        || die "that failed: see $BASE/models/quantize.log"
      mv -f "$MODEL.new" "$MODEL"; rm -f "$RAW" ;;
    *) mv -f "$RAW" "$MODEL" ;;
  esac
  pin
fi
chmod 644 "$BASE"/models/*

# ── the service ──────────────────────────────────────────────────────────────
THREADS=$([ "$CORES" -gt 1 ] && echo 2 || echo 1)
UNIT=/etc/systemd/system/$SERVICE.service
cat > "$UNIT" <<EOF
[Unit]
Description=AlphaAssets bank message reader (local language model)
After=network.target

[Service]
User=$SERVICE
Group=$SERVICE
WorkingDirectory=$BASE
# One message at a time. --cache-ram 0: the default would keep up to 8 GB of old prompts.
ExecStart=$BASE/bin/llama-server -m $MODEL --host 127.0.0.1 --port $PORT -c 1280 -np 1 -t $THREADS -b 128 -ub 64 -ctk q8_0 -ctv q8_0 -fa on --cache-ram 0 --no-ui --no-slots --reasoning off --log-verbosity 0
Restart=on-failure
RestartSec=30
# The website always goes first: this only gets CPU and disk time nobody else wants.
Nice=19
CPUSchedulingPolicy=idle
IOSchedulingClass=idle
CPUQuota=$((THREADS * 85))%
MemoryHigh=640M
MemoryMax=750M
OOMScoreAdjust=900
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
InaccessiblePaths=-/opt/AlphaAssets
PrivateTmp=yes
PrivateDevices=yes
ProtectKernelTunables=yes
ProtectControlGroups=yes
RestrictAddressFamilies=AF_INET AF_UNIX
IPAddressDeny=any
IPAddressAllow=localhost
CapabilityBoundingSet=

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable --quiet $SERVICE
systemctl restart $SERVICE
say "Starting it…"
for _ in $(seq 60); do
  if curl -fsS --noproxy '*' -m 3 "http://127.0.0.1:$PORT/health" >/dev/null 2>&1; then ready=1; break; fi
  sleep 5
done
[ "${ready:-0}" = 1 ] || die "it didn't start: journalctl -u $SERVICE -n 50"
say "It runs. The app finds it by itself within 5 minutes (Bank SMS shows \"Reader ready\")."
if [ $SKIP_TEST = 0 ]; then
  say "Testing it on 25 invented messages. That takes 15 to 50 minutes on a Core 2 PC; Ctrl+C stops the test only."
  WFA_LLM_URL=http://127.0.0.1:$PORT python3 "$(dirname "$(realpath "$0")")/llm_selftest.py" \
    || say "Test not passed: read the lines above before relying on it."
fi
