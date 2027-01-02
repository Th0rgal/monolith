#!/usr/bin/env bash
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SPARK_HOST="${SPARK_HOST:-dgx-spark}"
SPARK_DIR="${SPARK_DIR:-/home/th0rgal/work/kvaesitso}"
SOCK="${SOCK:-/tmp/ssh-spark-monolith}"
DEVICE="${ANDROID_SERIAL:-ZY22MPNPWH}"
APK_LOCAL="/tmp/monolith-debug.apk"
SIGN_SCRIPT="/home/thomas/work/nixos/nixos-config/hosts/razr/android/sign-and-install-apk.sh"

echo "==> [1/5] Ensuring SSH ControlMaster to $SPARK_HOST..."
if ! ssh -O check -S "$SOCK" "$SPARK_HOST" 2>/dev/null; then
  rm -f "$SOCK"
  ssh -fNM -S "$SOCK" -o ConnectTimeout=20 "$SPARK_HOST"
fi

echo "==> [2/5] Full rsync to $SPARK_HOST:$SPARK_DIR (prevents stale-file drift)..."
rsync -az --delete \
  --exclude='.git' \
  --exclude='build' \
  --exclude='.gradle' \
  --exclude='local.properties' \
  -e "ssh -S $SOCK" \
  "$REPO_DIR/" "$SPARK_HOST:$SPARK_DIR/"

echo "==> [3/5] Building :app:app:assembleDefaultDebug on $SPARK_HOST..."
ssh -S "$SOCK" "$SPARK_HOST" \
  "export JAVA_HOME=/home/th0rgal/jdk17 ANDROID_HOME=/home/th0rgal/android-sdk-arm64; cd '$SPARK_DIR' && ./gradlew :app:app:assembleDefaultDebug --no-daemon"

echo "==> [4/5] Pulling, signing, and installing APK on $DEVICE..."
scp -C -o ControlPath="$SOCK" \
  "$SPARK_HOST:$SPARK_DIR/app/app/build/outputs/apk/default/debug/app-default-debug.apk" \
  "$APK_LOCAL"

ANDROID_SERIAL="$DEVICE" "$SIGN_SCRIPT" "$APK_LOCAL" --no-incremental

adb -s "$DEVICE" logcat -b crash -c || true
adb -s "$DEVICE" shell "
  settings put secure navigation_mode 2
  cmd role add-role-holder android.app.role.HOME de.mm20.launcher2.debug
  pm grant de.mm20.launcher2.debug android.permission.RECORD_AUDIO
  pm grant de.mm20.launcher2.debug android.permission.CAMERA
  pm grant de.mm20.launcher2.debug android.permission.READ_CONTACTS
  pm grant de.mm20.launcher2.debug android.permission.WRITE_CONTACTS
  pm grant de.mm20.launcher2.debug android.permission.READ_SMS || true
  pm grant de.mm20.launcher2.debug android.permission.SEND_SMS || true
  pm grant de.mm20.launcher2.debug android.permission.ACCESS_FINE_LOCATION || true
  pm grant de.mm20.launcher2.debug android.permission.ACCESS_COARSE_LOCATION || true
  pm grant de.mm20.launcher2.debug android.permission.POST_NOTIFICATIONS || true
  settings put secure enabled_accessibility_services 'io.github.sds100.keymapper/io.github.sds100.keymapper.system.accessibility.MyAccessibilityService'
  sleep 1
  settings put secure enabled_accessibility_services 'de.mm20.launcher2.debug/de.mm20.launcher2.ui.starship.MonolithCoverRedirectService:io.github.sds100.keymapper/io.github.sds100.keymapper.system.accessibility.MyAccessibilityService'
  settings put secure accessibility_enabled 1
  su -c '/data/adb/lspd/cli modules enable de.mm20.launcher2.debug >/dev/null 2>&1 || true' || true
  am force-stop com.motorola.launcher3 || true
  am start-foreground-service -n de.mm20.launcher2.debug/de.mm20.launcher2.ui.starship.StarshipShellService
"

echo "==> [5/5] Post-install smoke test (3s stability & crash check)..."
sleep 3
PID="$(adb -s "$DEVICE" shell "pidof de.mm20.launcher2.debug" | tr -d '\r')"
CRASHES="$(adb -s "$DEVICE" logcat -b crash -d | grep -A 15 "Process: de.mm20.launcher2.debug" || true)"

if [ -z "$PID" ] || [ -n "$CRASHES" ]; then
  echo "ERROR: Monolith failed post-install smoke test (PID='${PID}')" >&2
  [ -n "$CRASHES" ] && echo "$CRASHES" >&2
  exit 1
fi

echo "OK: Monolith deployed and healthy on $DEVICE (PID $PID, 0 crashes)."
