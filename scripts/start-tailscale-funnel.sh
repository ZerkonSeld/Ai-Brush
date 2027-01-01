#!/usr/bin/env bash
set -euo pipefail

# Skrip pendamping AI Brush untuk menghubungkan HP (ADB) ke Tailscale Funnel
# dengan nama node default `mcp`.
#
# Penggunaan:
#   ./scripts/start-tailscale-funnel.sh                  # Default hostname node: mcp
#   TAILSCALE_HOSTNAME=mcp-hp ./scripts/start-tailscale-funnel.sh
#   RENAME_NODE=1 ./scripts/start-tailscale-funnel.sh    # Ganti nama node yg sudah login menjadi mcp
#
# Alur:
#   1. Meneruskan port lokal 20129 dari HP ke PC/Linux/macOS via ADB.
#   2. Jika belum login, menjalankan `tailscale up --hostname=mcp` (browser terbuka untuk login
#      dan langsung mendaftarkan node baru bernama `mcp`).
#      Jika sudah login, memberi opsi `RENAME_NODE=1` (`tailscale set --hostname=mcp`) agar tidak
#      tanpa sengaja mengubah nama PC utama Anda.
#   3. Menyalakan Tailscale Funnel HTTPS pada port 20129.
#   4. Mengirim tautan HTTPS *.ts.net kembali ke aplikasi AI Brush di HP via deep link.

PORT="${MCP_PORT:-20129}"
NODE_HOSTNAME="${TAILSCALE_HOSTNAME:-mcp}"
RENAME_NODE="${RENAME_NODE:-0}"

if ! [[ "$NODE_HOSTNAME" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?$ ]]; then
  echo "Error: TAILSCALE_HOSTNAME '$NODE_HOSTNAME' tidak valid (gunakan huruf kecil, angka, atau tanda '-')." >&2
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

echo "[1/4] Meneruskan port TCP $PORT dari HP via ADB..."
adb forward "tcp:${PORT}" "tcp:${PORT}"

echo "[2/4] Memeriksa status node Tailscale (hostname target: '${NODE_HOSTNAME}')..."
if ! tailscale status >/dev/null 2>&1; then
  echo "Belum login — membuka login browser & mendaftarkan node baru bernama '${NODE_HOSTNAME}'..."
  tailscale up --hostname="$NODE_HOSTNAME"
elif [ "$RENAME_NODE" = "1" ]; then
  echo "Mengubah nama node saat ini menjadi '${NODE_HOSTNAME}'..."
  tailscale set --hostname="$NODE_HOSTNAME"
else
  CURRENT_DNS="$(
    tailscale status --json | python3 -c '
import json, sys
print(((json.load(sys.stdin).get("Self") or {}).get("DNSName") or "").strip().rstrip("."))
' 2>/dev/null || true
  )"
  echo "Tailscale sudah login sebagai '${CURRENT_DNS:-node saat ini}'."
  echo "Catatan: jalankan dengan RENAME_NODE=1 bila ingin mengubah nama node ini menjadi '${NODE_HOSTNAME}',"
  echo "         atau jalankan skrip ini di container/perangkat/Termux terpisah untuk node baru '${NODE_HOSTNAME}'."
fi

echo "[3/4] Menyalakan Tailscale Funnel pada port $PORT..."
tailscale funnel --bg "$PORT"

DNS_NAME="$(
  tailscale status --json | python3 -c '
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
echo "Mengirim URL Funnel ke aplikasi AI Brush di HP (token tetap aman di HP)..."
adb shell am start -a android.intent.action.VIEW -d "aibrush://funnel?url=${FUNNEL_URL}" >/dev/null

echo ""
echo "Selesai!"
echo "- Konfirmasi URL di kartu MCP pada aplikasi AI Brush, lalu ketuk 'Cek Funnel & Tools'."
echo "- Untuk mematikan Funnel nanti jalankan: tailscale funnel --bg off"
