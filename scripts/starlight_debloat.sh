#!/usr/bin/env bash
# Debloat non-essential OEM apps on Wuling Starlight (spm8666p2_64_car) so they never steal
# audio focus, microphone, steering-wheel keys, or navigation channel from LingPlay CarPlay.
#
# NEVER touches critical head-unit apps:
#   com.desaysv.sgmwengmode, com.mediatek.engineermode, com.sgmw.lingos.setting,
#   com.android.settings, launcher, HVAC, AVM (360), or Bluetooth stack.
#
# Usage:
#   ./scripts/starlight_debloat.sh <head-unit-ip>:5557           # disable bloatware
#   ./scripts/starlight_debloat.sh <head-unit-ip>:5557 --restore # re-enable all
set -euo pipefail

TARGET="${1:-172.20.10.3:5557}"
MODE="${2:-disable}"
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"

PACKAGES=(
  com.android.car.mapsplaceholder
  com.android.car.media
  com.android.car.media.localmediaplayer
  com.android.car.messenger
  com.android.nfc
  com.arcvideo.car.iqy.video
  com.baidu.map.location
  com.desay_svautomotive.voice_engine
  com.desaysv.e230.sgmwweather
  com.desaysv.psmap
  com.desaysv.sgmwmediavideo
  com.desaysv.usercenter
  com.karaoke.assistant
  com.sgmw.lingos.sgmwmediamusic
  com.sgmw.lingos.sgmwradio
  com.sgmw.themestore
  com.tencent.qqmusiccar
  com.yy.sgmwsmartreminder
)

echo "Connecting $TARGET"
"$ADB" connect "$TARGET" >/dev/null

for pkg in "${PACKAGES[@]}"; do
  if [[ "$MODE" == "--restore" ]]; then
    echo "Enabling  $pkg"
    "$ADB" -s "$TARGET" shell "pm enable $pkg" >/dev/null 2>&1 || true
  else
    echo "Disabling $pkg"
    "$ADB" -s "$TARGET" shell "pm disable-user --user 0 $pkg" >/dev/null 2>&1 || true
  fi
done

echo "Done ($MODE). Currently disabled packages:"
"$ADB" -s "$TARGET" shell "pm list packages -d" | sort
