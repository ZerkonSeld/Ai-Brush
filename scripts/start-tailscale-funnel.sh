#!/usr/bin/env bash
set -euo pipefail

# Skrip pendamping AI Brush untuk menghubungkan HP (ADB) ke Tailscale Funnel
# menggunakan **Tailscale Auth Key** (tanpa login browser berulang kali).
#
# Persiapan sekali di dashboard Tailscale Admin:
#   1. Settings -> Keys -> Generate auth key (centang Reusable + Pre-approved bila ada).
#      Simpan key sebagai rahasia; JANGAN di-commit ke git atau dibagikan.
#   2. Pastikan ACL mengizinkan Funnel (`nodeAttrs` dengan cap `funnel`) & HTTPS Certificates aktif.
#   3. Setelah node muncul di Machines, matikan "Key expiry" agar tidak perlu login ulang (~6 bulan).
#
# Penggunaan (node terisolasi persisten agar tidak mengubah Tailscale utama di PC):
#   TAILSCALE_AUTHKEY="tskey-auth-xxxx" ISOLATED_NODE=1 ./scripts/start-tailscale-funnel.sh
#
# Penggunaan custom hostname / port:
#   TAILSCALE_AUTHKEY="tskey-auth-xxxx" TAILSCALE_HOSTNAME="node-1" MCP_PORT=20129 ISOLATED_NODE=1 ./scripts/start-tailscale-funnel.sh
#
# Restart berikutnya setelah state tersimpan (tanpa perlu auth key lagi):
#   ISOLATED_NODE=1 ./scripts/start-tailscale-funnel.sh

PORT="${MCP_PORT:-20129}"
NODE_HOSTNAME="${TAILSCALE_HOSTNAME:-node-1}"
ISOLATED_NODE="${ISOLATED_NODE:-0}"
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

echo "[1/4] Meneruskan port TCP $PORT dari HP via ADB..."
adb forward "tcp:${PORT}" "tcp:${PORT}"

if [ "$ISOLATED_NODE" = "1" ]; then
  if ! command -v tailscaled >/dev/null 2>&1; then
    echo "Error: ISOLATED_NODE=1 membutuhkan binary 'tailscaled'." >&2
    exit 1
  fi
  mkdir -p "$STATE_DIR"
  chmod 700 "$STATE_DIR"
  TS_SOCKET="${STATE_DIR}/tailscaled.sock"
  if ! ts_cmd status >/dev/null 2>&1 && [ ! -S "$TS_SOCKET" ]; then
    echo "Menjalankan tailscaled userspace terisolasi (state: $STATE_DIR)..."
    nohup tailscaled \
      --tun=userspace-networking \
      --statedir="$STATE_DIR" \
      --socket="$TS_SOCKET" \
      >"${STATE_DIR}/tailscaled.log" 2>&1 &
    for _ in $(seq 1 20); do
      [ -S "$TS_SOCKET" ] && break
      sleep 0.5
    done
    if [ ! -S "$TS_SOCKET" ]; then
      echo "Error: gagal menyalakan tailscaled. Cek ${STATE_DIR}/tailscaled.log" >&2
      exit 1
    fi
  fi
fi

echo "[2/4] Memeriksa autentikasi node Tailscale (hostname: '${NODE_HOSTNAME}')..."
if ! ts_cmd status >/dev/null 2>&1; then
  if [ -n "${TAILSCALE_AUTHKEY:-}" ]; then
    if [[ "$TAILSCALE_AUTHKEY" != tskey-* ]]; then
      echo "Error: format TAILSCALE_AUTHKEY tidak dikenali (biasanya dimulai 'tskey-')." >&2
      exit 1
    fi
    # Tulis key ke file temporer chmod 600 agar tidak tampil di daftar proses (ps).
    KEY_FILE="$(mktemp)"
    chmod 600 "$KEY_FILE"
    printf '%s' "$TAILSCALE_AUTHKEY" > "$KEY_FILE"
    echo "Login otomatis memakai Auth Key (file temporer aman) sebagai '${NODE_HOSTNAME}'..."
    ts_cmd up --authkey="file:${KEY_FILE}" --hostname="$NODE_HOSTNAME"
    rm -f "$KEY_FILE"
    KEY_FILE=""
  else
    echo "TAILSCALE_AUTHKEY tidak diset — membuka login browser sebagai '${NODE_HOSTNAME}'..."
    ts_cmd up --hostname="$NODE_HOSTNAME"
  fi
elif [ "$RENAME_NODE" = "1" ]; then
  echo "Mengubah nama node saat ini menjadi '${NODE_HOSTNAME}'..."
  ts_cmd set --hostname="$NODE_HOSTNAME"
else
  CURRENT_DNS="$(
    ts_cmd status --json | python3 -c '
import json, sys
print(((json.load(sys.stdin).get("Self") or {}).get("DNSName") or "").strip().rstrip("."))
' 2>/dev/null || true
  )"
  echo "Sudah terhubung otomatis sebagai '${CURRENT_DNS:-node saat ini}'."
fi

echo "[3/4] Menyalakan Tailscale Funnel pada port $PORT..."
ts_cmd funnel --bg "$PORT"

DNS_NAME="$(
  ts_cmd status --json | python3 -c '
import json, re, sys
data = json.load(sys.stdin)
dns = (data.get("Self") or {}).get("DNSName") or ""
dns = dns.strip().rstrip(".").lower()
if not re.match(r"^[a-z0-9.-]+\.ts\.net$", dns) or ".." in dns:
    sys.exit(1)
print(dns)
'
)"

if [ -z "$DNS_NAME" ]; then
  echo "Error: gagal membaca DNSName *.ts.net dari tailscale status --json" >&2
  exit 1
fi

FUNNEL_URL="https://${DNS_NAME}"
echo "[4/4] Funnel aktif di: ${FUNNEL_URL}/mcp"
echo "Mengirim URL Funnel ke aplikasi AI Brush di HP (Auth Key & Bearer Token tetap aman)..."
adb shell am start -a android.intent.action.VIEW -d "aibrush://funnel?url=${FUNNEL_URL}" >/dev/null

echo ""
echo "Selesai!"
echo "- Di Admin Tailscale -> Machines -> ${NODE_HOSTNAME}, matikan 'Key expiry' agar tidak perlu login ulang."
echo "- Di aplikasi AI Brush, konfirmasi URL lalu ketuk 'Cek Funnel & Tools'."
echo "- Untuk mematikan Funnel: $( [ -n "$TS_SOCKET" ] && echo "tailscale --socket=${TS_SOCKET} funnel --bg off" || echo "tailscale funnel --bg off" )"
