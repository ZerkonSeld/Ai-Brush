#!/usr/bin/env bash
set -euo pipefail

# Skrip pendamping AI Brush untuk menghubungkan HP (ADB) ke Tailscale Funnel.
# Alur:
#   1. Meneruskan port lokal 20129 dari HP ke PC/Linux/macOS.
#   2. Memastikan Tailscale sudah login (membuka tautan login browser jika belum).
#   3. Menyalakan Tailscale Funnel HTTPS pada port 20129.
#   4. Mengirim tautan HTTPS *.ts.net kembali ke aplikasi AI Brush di HP via deep link.

PORT="${MCP_PORT:-20129}"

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

echo "[2/4] Memeriksa login Tailscale (browser akan terbuka jika belum login)..."
if ! tailscale status >/dev/null 2>&1; then
  tailscale up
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
