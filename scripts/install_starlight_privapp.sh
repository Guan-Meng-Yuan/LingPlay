#!/usr/bin/env bash
# Install the Starlight debug APK as a privileged system app so DiPlay can read
# LOW_BEAM_LIGHTS (android.car.permission.CAR_EXTERIOR_LIGHTS).
#
# Usage:
#   DIPLAY_AUTH_ASSETS_DIR=~/.diplay-runtime-assets ./gradlew :mobile:assembleStandaloneDebug
#   ./scripts/install_starlight_privapp.sh [serial]
# Default serial: 172.20.10.3:5557
set -euo pipefail

SERIAL="${1:-172.20.10.3:5557}"
ADB="${ADB:-adb}"
if [[ -x "$HOME/Library/Android/sdk/platform-tools/adb" && "$ADB" == "adb" ]]; then
  ADB="$HOME/Library/Android/sdk/platform-tools/adb"
fi
PKG=com.shihab.diplay.hudtest
ACTIVITY=com.shilapi.xcertplay.DiPlayActivity
APK_DIR=mobile/build/outputs/apk/debug
APK="$APK_DIR/mobile-debug.apk"
REMOTE_DIR=/system/priv-app/DiPlayHudTest
PERM_XML=/system/etc/permissions/privapp-permissions-diplay.xml
LAUNCHER_DB=/data/data/com.sgmw.lingos.eq100.launcher/databases/user_database_01
PREFS_DIR=/data/data/$PKG/shared_prefs
PREFS=$PREFS_DIR/xcertplay_airplay.xml

if [[ ! -f "$APK" ]]; then
  echo "Missing $APK — build first:" >&2
  echo "  DIPLAY_AUTH_ASSETS_DIR=\$HOME/.diplay-runtime-assets ./gradlew :mobile:assembleStandaloneDebug" >&2
  exit 1
fi

run() { "$ADB" -s "$SERIAL" "$@"; }

echo "Connecting $SERIAL"
run wait-for-device
run root
run remount

echo "Removing previous user install of $PKG (if any)"
run shell pm uninstall "$PKG" >/dev/null 2>&1 || true

echo "Pushing priv-app"
run shell "mkdir -p $REMOTE_DIR"
run push "$APK" "$REMOTE_DIR/DiPlayHudTest.apk"

echo "Writing privapp permission whitelist"
cat <<'XML' | run shell "cat > $PERM_XML"
<?xml version="1.0" encoding="utf-8"?>
<permissions>
    <privapp-permissions package="com.shihab.diplay.hudtest">
        <permission name="android.car.permission.CAR_INFO"/>
        <permission name="android.car.permission.CAR_EXTERIOR_LIGHTS"/>
        <permission name="android.car.permission.CAR_VENDOR_EXTENSION"/>
        <permission name="android.permission.WRITE_SECURE_SETTINGS"/>
        <permission name="android.permission.MODIFY_DAY_NIGHT_MODE"/>
        <permission name="android.permission.MANAGE_USB"/>
    </privapp-permissions>
</permissions>
XML

echo "Rebooting so PackageManager picks up the priv-app"
run reboot
echo "Waiting for device…"
# Wireless ADB can take a while after reboot; poll connect instead of hanging on wait-for-device.
online=0
for i in $(seq 1 30); do
  "$ADB" connect "$SERIAL" >/dev/null 2>&1 || true
  if "$ADB" -s "$SERIAL" get-state 2>/dev/null | grep -qx device; then
    online=1
    break
  fi
  sleep 4
done
if [[ "$online" -ne 1 ]]; then
  echo "Device $SERIAL did not come online after reboot; re-run this script once ADB is back." >&2
  exit 1
fi
sleep 6
for i in $(seq 1 8); do
  if run root >/dev/null 2>&1; then
    break
  fi
  "$ADB" connect "$SERIAL" >/dev/null 2>&1 || true
  sleep 3
done

echo "Unlocking Android 9 greylisted IUsbManager BEFORE LingPlay runs"
# BootReceiver may already have launched the app during wait-for-device; kill it until
# policy + USB prefs are ready. Without this, in-process grantDevicePermission fails.
# A later am start (below) runs a clean auto-connect after seeding — do not leave the
# driver on the Connect-phone page after force-stop with no relaunch.
run shell "settings put global hidden_api_policy_p_apps 1" || true
run shell "settings put global hidden_api_policy_pre_p_apps 1" || true
run shell "settings put global hidden_api_policy 1" || true
run shell "am force-stop $PKG" || true

echo "Seeding Starlight prefs (五菱 badge, CarPlay follows setNightMode)"
run shell "mkdir -p $PREFS_DIR"
# Write a small overlay prefs file the app merges on first read is not possible;
# instead patch or create xcertplay_airplay.xml with the Starlight keys.
run shell "cat > /data/local/tmp/starlight_seed_prefs.sh" <<'SEED'
#!/system/bin/sh
PREFS="/data/data/com.shihab.diplay.hudtest/shared_prefs/xcertplay_airplay.xml"
mkdir -p "$(dirname "$PREFS")"
if [ ! -f "$PREFS" ]; then
  printf "%s\n" "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" "<map>" "</map>" > "$PREFS"
fi
# Remove keys we are about to set, then append before </map>.
sed -i '/name="car_brand_badge"/d;/name="oem_label"/d;/name="declare_automatic_appearance"/d;/name="carplay_night_mode"/d;/name="app_appearance"/d;/name="auto_start_on_boot"/d;/name="usb_charging_current"/d;/name="wireless_enabled"/d;/name="wireless_hotspot_mode"/d;/name="navigation_audio_channel"/d;/name="carplay_same_task"/d;/name="call_echo_cancellation"/d;/name="speech_without_8_16_khz"/d;/name="call_voice_filter"/d;/name="location_reporting_enabled"/d' "$PREFS"
sed -i 's#</map>#    <string name="car_brand_badge">wuling</string>\
    <string name="oem_label">五菱</string>\
    <boolean name="declare_automatic_appearance" value="false" />\
    <string name="carplay_night_mode">headlights</string>\
    <string name="app_appearance">auto</string>\
    <boolean name="auto_start_on_boot" value="true" />\
    <string name="usb_charging_current">low</string>\
    <boolean name="wireless_enabled" value="true" />\
    <string name="wireless_hotspot_mode">WIFI_P2P</string>\
    <int name="navigation_audio_channel" value="11" />\
    <boolean name="carplay_same_task" value="true" />\
    <boolean name="call_echo_cancellation" value="true" />\
    <boolean name="speech_without_8_16_khz" value="true" />\
    <boolean name="call_voice_filter" value="true" />\
    <boolean name="location_reporting_enabled" value="true" />\
</map>#' "$PREFS"
u=$(stat -c %u /data/data/com.shihab.diplay.hudtest 2>/dev/null || echo 10059)
g=$(stat -c %g /data/data/com.shihab.diplay.hudtest 2>/dev/null || echo 10059)
# Connect when LingPlay opens (boot / USB attach path).
DIPLAY_PREFS=/data/data/com.shihab.diplay.hudtest/shared_prefs/diplay.xml
if [ ! -f "$DIPLAY_PREFS" ]; then
  printf "%s\n" "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" "<map>" "</map>" > "$DIPLAY_PREFS"
fi
sed -i '/name="auto_connect"/d' "$DIPLAY_PREFS"
sed -i 's#</map>#    <boolean name="auto_connect" value="true" />\
</map>#' "$DIPLAY_PREFS"
chown "$u:$g" "$(dirname "$PREFS")" "$PREFS" "$DIPLAY_PREFS" 2>/dev/null || true
chmod 771 "$(dirname "$PREFS")" 2>/dev/null || true
chmod 660 "$PREFS" "$DIPLAY_PREFS" 2>/dev/null || true
echo seeded
SEED
run shell "sh /data/local/tmp/starlight_seed_prefs.sh"

echo "Pinning LingPlay on Wuling launcher (best-effort)"
run shell "sqlite3 $LAUNCHER_DB \"DELETE FROM Launcher_Component WHERE packageName='$PKG';\"" || true
# locationTypeNum=3 places LingPlay after 设置/360 on the OEM app page when the launcher honors it.
run shell "sqlite3 $LAUNCHER_DB \"INSERT INTO Launcher_Component (itemType, providerName, title, packageName, className, appWidgetId, changeType, permissionType, locationType, locationNum, locationTypeNum, defType, defTypeNum, defNum) VALUES (1, NULL, 'LingPlay', '$PKG', '$ACTIVITY', 0, 0, 0, 2, 0, 3, 2, 14, 14);\"" \
  || echo "Launcher pin skipped (db unavailable)"
run shell "sqlite3 $LAUNCHER_DB \"SELECT card_id,title,packageName,className,locationType FROM Launcher_Component WHERE packageName='$PKG';\"" || true
run shell "am force-stop com.sgmw.lingos.eq100.launcher" || true

echo "Allowing VPN without a consent dialog (wired AirPlay) and granting GPS permissions"
run shell "appops set $PKG ACTIVATE_VPN allow" || true
run shell "pm grant $PKG android.permission.ACCESS_FINE_LOCATION" || true
run shell "pm grant $PKG android.permission.ACCESS_COARSE_LOCATION" || true
run shell "settings put secure location_mode 3" || true
run shell "settings put secure location_providers_allowed +gps" || true

echo "Persisting iPhone USB preference for any currently attached Apple device"
APP_UID=$(run shell "dumpsys package $PKG | sed -n 's/.*userId=\\([0-9][0-9]*\\).*/\\1/p' | head -1" | tr -d '\r')
APP_UID="${APP_UID:-10059}"
APPLE_PID=$(run shell "dumpsys usb | sed -n 's/.*product_id=\\([0-9][0-9]*\\).*/\\1/p' | head -1" | tr -d '\r')
if [[ -n "${APPLE_PID}" ]]; then
  run shell "CLASSPATH=$REMOTE_DIR/DiPlayHudTest.apk app_process /system/bin com.shilapi.xcertplay.transport.IphoneUsbGrantTool $PKG $APP_UID 1452 $APPLE_PID" || true
else
  # Common iPhone host PID 0x12a8 when no dumpsys match yet.
  run shell "CLASSPATH=$REMOTE_DIR/DiPlayHudTest.apk app_process /system/bin com.shilapi.xcertplay.transport.IphoneUsbGrantTool $PKG $APP_UID 1452 4776" || true
fi
# Soft-replug so the preference applies to the current attach without a manual unplug.
# App must stay stopped here: replugging during bring-up cancels Lockdown pairing.
run shell 'for d in /sys/bus/usb/devices/*; do
  [ -f "$d/idVendor" ] || continue
  [ "$(cat "$d/idVendor" 2>/dev/null)" = "05ac" ] || continue
  [ -w "$d/authorized" ] || continue
  echo 0 > "$d/authorized"; sleep 0.3; echo 1 > "$d/authorized"
done' || true

echo "Verifying"
run shell "pm path $PKG; dumpsys package $PKG | grep -E 'codePath=|application-label|CAR_EXTERIOR_LIGHTS|MANAGE_USB|pkgFlags' | head -30"

echo "Starting LingPlay for a clean auto-connect (after force-stop + USB seed)"
run shell "am force-stop $PKG" || true
sleep 1
run shell "am start -n $PKG/$ACTIVITY" || true

echo "Done. LingPlay should open and connect without a second tap. Left-sidebar search works if the OEM home hides the icon."
