#!/data/data/com.termux/files/usr/bin/bash
set -e

HOST="${1:-http://192.168.1.10:1984}"
DIR="$HOME/home-hub"

echo "=== Installing Generic Home Hub on Termux ==="
mkdir -p "$DIR/www"
cd "$DIR"

if ! command -v curl >/dev/null 2>&1; then
  pkg update -y && pkg install -y curl
fi

curl -fsSL "$HOST/index.html" -o "$DIR/www/index.html"
curl -fsSL "$HOST/manifest.json" -o "$DIR/www/manifest.json"
curl -fsSL "$HOST/discover-cameras.py" -o "$DIR/discover-cameras.py"
chmod +x "$DIR/discover-cameras.py"

if [ ! -x "$DIR/go2rtc" ]; then
  curl -fL "https://github.com/AlexxIT/go2rtc/releases/latest/download/go2rtc_linux_arm64" -o "$DIR/go2rtc"
  chmod +x "$DIR/go2rtc"
fi

if ! command -v python3 >/dev/null 2>&1; then
  (pkg update -y && pkg install -y python) </dev/null || true
fi

if [ ! -f "$DIR/go2rtc.yaml" ] && command -v python3 >/dev/null 2>&1; then
  python3 "$DIR/discover-cameras.py" --write-config "$DIR/go2rtc.yaml" || true
fi

cat > "$DIR/start.sh" <<'EOF'
#!/data/data/com.termux/files/usr/bin/bash
cd "$HOME/home-hub"
command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock
echo "Home Hub running at: http://127.0.0.1:1984/"
while true; do
  ./go2rtc -config go2rtc.yaml
  sleep 5
done
EOF
chmod +x "$DIR/start.sh"
echo "Done. Start with: bash ~/home-hub/start.sh"
