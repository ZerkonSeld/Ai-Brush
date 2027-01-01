#!/usr/bin/env bash
set -euo pipefail

# Skrip pendamping AI Brush untuk membuat & menyalakan node Tailscale Funnel otomatis.
# Default: ISOLATED_NODE=1 (menjalankan tailscaled userspace terpisah dengan state persisten,
# sehingga TIDAK bentrok dengan Tailscale utama di PC dan benar-benar membuat mesin baru `node-1`).
#
# Persiapan sekali di dashboard Tailscale Admin:
#   1. Settings -> Keys -> Generate auth key (centang Reusable + Pre-approved).
#      JANGAN commit atau bagikan key ini.
#   2. Pastikan ACL mengizinkan Funnel (`nodeAttrs` dengan cap `funnel`) & HTTPS Certificates aktif.
#   3. Setelah node muncul di Machines, matikan "Key expiry" agar tidak perlu login ulang (~6 bulan).
#
# Pertama kali (otomatis membuat node `node-1` tanpa buka browser):
#   TAILSCALE_AUTHKEY="tskey-auth-xxxx" ./scripts/start-tailscale-funnel.sh
#
# Restart berikutnya (langsung terhubung pakai state tersimpan, link tetap sama):
#   ./scripts/start-tailscale-funnel.sh
#
# Opsi tambahan:
#   TAILSCALE_HOSTNAME="mcp" ./scripts/start-tailscale-funnel.sh
#   MCP_PORT=20129 ./scripts/start-tailscale-funnel.sh
#   ISOLATED_NODE=0 ./scripts/start-tailscale-funnel.sh   # pakai tailscaled bawaan sistem

PORT="${MCP_PORT:-20129}"
NODE_HOSTNAME="${TAILSCALE_HOSTNAME:-node-1}"
ISOLATED_NODE="${ISOLATED_NODE:-1}"
RENAME_NODE="${RENAME_NODE:-0}"
STATE_DIR="${TAILSCALE_STATE_DIR:-$HOME/.ai-brush-tailscale}"
TS_SOCKET=""
KEY_FILE=""

cleanup() {
  if [ -n "$KEY_FILE" ] && [ -f "$KEY_FILE" ]; then
    rm -f "$KEY_FILE"
  fi
}
trap cleanup EXIT

if ! [[ "$NODE_HOSTNAME" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?$ ]]; then
  echo "Error: TAILSCALE_HOSTNAME '$NODE_HOSTNAME' tidak valid (huruf kecil, angka, tanda '-')." >&2
  exit 1
fi

if ! [[ "$PORT" =~ ^[0-9]{2,5}$ ]] || [ "$PORT" -lt 1 ] || [ "$PORT" -gt 65535 ]; then
  echo "Error: MCP_PORT '$PORT' tidak valid." >&2
  exit 1
fi

if ! command -v adb >/dev/null 2>&1; then
  echo "Error: adb tidak ditemukan. Pasang Android platform-tools terlebih dahulu." >&2
  exit 1
fi

if ! command -v tailscale >/dev/null 2>&1; then
  echo "Error: tailscale CLI tidak ditemukan. Pasang Tailscale di PC/Linux/macOS." >&2
  exit 1
fi

ts_cmd() {
  if [ -n "$TS_SOCKET" ]; then
    tailscale --socket="$TS_SOCKET" "$@"
  else
    tailscale "$@"
  fi
}

get_backend_state() {
  ts_cmd status --json 2>/dev/null | python3 -c '
import json, sys
try:
    data = json.load(sys.stdin)
    print((data.get("BackendState") or "").strip())
except Exception:
    print("")
' 2>/dev/null || echo ""
}

get_dns_name() {
  ts_cmd status --json 2>/dev/null | python3 -c '
import json, re, sys
try:
    data = json.load(sys.stdin)
    dns = (data.get("Self") or {}).get("DNSName") or ""
    dns = dns.strip().rstrip(".").lower()
    if re.match(r"^[a-z0-9.-]+\.ts\.net$", dns) and ".." not in dns:
        print(dns)
except Exception:
    pass
' 2>/dev/null || echo ""
}

echo "[1/5] Meneruskan port TCP $PORT dari HP via ADB..."
adb forward "tcp:${PORT}" "tcp:${PORT}"

if [ "$ISOLATED_NODE" = "1" ]; then
  if ! command -v tailscaled >/dev/null 2>&1; then
    echo "Error: ISOLATED_NODE=1 membutuhkan binary 'tailscaled'." >&2
    exit 1
  fi
  mkdir -p "$STATE_DIR"
  chmod 700 "$STATE_DIR"
  TS_SOCKET="${STATE_DIR}/tailscaled.sock"

  # Jika socket stale (daemon sudah mati), bersihkan agar tailscaled bisa start ulang.
  if [ -S "$TS_SOCKET" ] && ! ts_cmd version >/dev/null 2>&1 && [ -z "$(get_backend_state)" ]; then
    echo "Socket lama tidak responsif — membersihkan ${TS_SOCKET}..."
    rm -f "$TS_SOCKET"
  fi

  if [ ! -S "$TS_SOCKET" ]; then
    echo "Menjalankan tailscaled userspace terisolasi (state: $STATE_DIR)..."
    nohup tailscaled \
      --tun=userspace-networking \
      --statedir="$STATE_DIR" \
      --socket="$TS_SOCKET" \
      >"${STATE_DIR}/tailscaled.log" 2>&1 &
    for _ in $(seq 1 30); do
      [ -S "$TS_SOCKET" ] && break
      sleep 0.5
    done
    if [ ! -S "$TS_SOCKET" ]; then
      echo "Error: gagal menyalakan tailscaled. Cek ${STATE_DIR}/tailscaled.log" >&2
      exit 1
    fi
  fi
fi

STATE="$(get_backend_state)"
echo "[2/5] Status backend Tailscale: '${STATE:-Unknown}' (target hostname: '${NODE_HOSTNAME}')"

if [ "$STATE" != "Running" ]; then
  if [ -n "${TAILSCALE_AUTHKEY:-}" ]; then
    if [[ "$TAILSCALE_AUTHKEY" != tskey-* ]]; then
      echo "Error: format TAILSCALE_AUTHKEY tidak dikenali (biasanya dimulai 'tskey-')." >&2
      exit 1
    fi
    KEY_FILE="$(mktemp)"
    chmod 600 "$KEY_FILE"
    printf '%s' "$TAILSCALE_AUTHKEY" > "$KEY_FILE"
    echo "Membuat & login node '${NODE_HOSTNAME}' memakai Auth Key (file temporer aman)..."
    ts_cmd up --authkey="file:${KEY_FILE}" --hostname="$NODE_HOSTNAME"
    rm -f "$KEY_FILE"
    KEY_FILE=""
  else
    echo "TAILSCALE_AUTHKEY belum diset — membuka login browser untuk membuat node '${NODE_HOSTNAME}'..."
    ts_cmd up --hostname="$NODE_HOSTNAME"
  fi
elif [ "$RENAME_NODE" = "1" ]; then
  echo "Mengubah nama node saat ini menjadi '${NODE_HOSTNAME}'..."
  ts_cmd set --hostname="$NODE_HOSTNAME"
fi

echo "[3/5] Menunggu node aktif & mendapatkan DNSName *.ts.net..."
DNS_NAME=""
for _ in $(seq 1 20); do
  DNS_NAME="$(get_dns_name)"
  [ -n "$DNS_NAME" ] && break
  sleep 1
done

if [ -z "$DNS_NAME" ]; then
  echo "Error: node belum mendapatkan DNSName *.ts.net (status: $(get_backend_state))." >&2
  echo "Pastikan HTTPS Certificates & MagicDNS aktif di Tailscale Admin." >&2
  exit 1
fi

echo "[4/5] Menyalakan Tailscale Funnel HTTPS pada port $PORT..."
ts_cmd funnel --bg "$PORT"
ts_cmd funnel status || true

FUNNEL_URL="https://${DNS_NAME}"
echo "[5/5] Funnel aktif di: ${FUNNEL_URL}/mcp"
echo "Mengirim URL Funnel ke aplikasi AI Brush di HP (Auth Key & Bearer Token tetap aman)..."
adb shell am start -a android.intent.action.VIEW -d "aibrush://funnel?url=${FUNNEL_URL}" >/dev/null

echo ""
echo "Selesai! Node '${DNS_NAME}' siap."
echo "- Di Admin Tailscale -> Machines -> ${NODE_HOSTNAME}, matikan 'Key expiry' agar tidak perlu login ulang."
echo "- Di aplikasi AI Brush, konfirmasi URL lalu ketuk 'Cek Funnel & Tools'."
echo "- Untuk mematikan Funnel: $( [ -n "$TS_SOCKET" ] && echo "tailscale --socket=${TS_SOCKET} funnel --bg off" || echo "tailscale funnel --bg off" )"
