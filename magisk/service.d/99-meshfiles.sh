#!/system/bin/sh
# Magisk service.d boot script template for rooted Moto E7 Plus.
# Copy to /data/adb/service.d/99-meshfiles.sh and chmod 755.

MODDIR="/data/local/tmp/meshfiles"
BIN="$MODDIR/meshfiles-server"
CONF="$MODDIR/config.toml"
LOG="$MODDIR/meshfiles.log"

# Wait until Android boot completes and internal storage is mounted.
until [ "$(getprop sys.boot_completed)" = "1" ]; do
  sleep 2
done
until [ -d /storage/emulated/0/DCIM ]; do
  sleep 2
done

# Optional: wait briefly for Tailscale interface (tun0) to come up.
TRIES=0
while [ $TRIES -lt 20 ]; do
  if ip addr show tun0 >/dev/null 2>&1; then
    break
  fi
  TRIES=$((TRIES + 1))
  sleep 3
done

if [ ! -x "$BIN" ]; then
  echo "[meshfiles] binary missing at $BIN" >> "$LOG"
  exit 1
fi

if pgrep -f "$BIN" >/dev/null 2>&1; then
  echo "[meshfiles] already running" >> "$LOG"
  exit 0
fi

# Start detached daemon; keep token strictly in $CONF (chmod 600).
nohup "$BIN" --config "$CONF" >> "$LOG" 2>&1 &
echo "[meshfiles] started pid=$!" >> "$LOG"
