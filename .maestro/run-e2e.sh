#!/usr/bin/env bash
set +e

ARTIFACTS="$GITHUB_WORKSPACE/e2e-artifacts"
mkdir -p "$ARTIFACTS"
adb logcat -c
adb install -r "$GITHUB_WORKSPACE/app-source/android/src/android/app/build/outputs/apk/debug/app-debug.apk" > "$ARTIFACTS/adb-install.log" 2>&1
install_rc=$?
if [[ $install_rc -ne 0 ]]; then
  echo "adb install failed: $install_rc" > "$ARTIFACTS/run-status.txt"
  exit "$install_rc"
fi
adb shell am start -W -n "$PACKAGE_NAME/$MAIN_ACTIVITY" > "$ARTIFACTS/am-start.log" 2>&1
sleep 5
adb logcat -d -b crash > "$ARTIFACTS/app-crash-buffer.log"
adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime|${PACKAGE_NAME}" > "$ARTIFACTS/app-crash.log" || true
adb exec-out screencap -p > "$ARTIFACTS/pre-maestro-screen.png"
adb shell uiautomator dump /sdcard/window-before.xml >/dev/null 2>&1
adb pull /sdcard/window-before.xml "$ARTIFACTS/window-before.xml" >/dev/null 2>&1

status=0
run_flow() {
  flow_name="$1"
  flow_file="$2"
  timeout --kill-after=30s 15m maestro test "$flow_file" \
    -e TEST_EMAIL="$TEST_EMAIL" -e TEST_PASSWORD="$TEST_PASSWORD" \
    -e TEST_API_KEY="$TEST_API_KEY" -e TEST_API_BASE_URL="$TEST_API_BASE_URL" \
    --format junit --output "$ARTIFACTS/${flow_name}-results.xml" \
    --test-output-dir "$ARTIFACTS/screenshots/${flow_name}" \
    --debug-output "$ARTIFACTS/maestro-debug/${flow_name}"
  rc=$?
  if [[ $rc -ne 0 && $status -eq 0 ]]; then status=$rc; fi
}

run_flow unified-chat "$GITHUB_WORKSPACE/.maestro/unified-chat.yaml"
if [[ $status -eq 0 ]]; then
  run_flow team-room-start "$GITHUB_WORKSPACE/.maestro/team-room-start.yaml"
fi
if [[ $status -eq 0 ]]; then
  adb shell am force-stop "$PACKAGE_NAME" > "$ARTIFACTS/force-stop.log" 2>&1
  stop_rc=$?
  if [[ $stop_rc -eq 0 ]]; then
    echo "Force-stopped after team-room-start observed RUNNING." > "$ARTIFACTS/interruption-procedure.txt"
    sleep 55
    adb shell am start -W -n "$PACKAGE_NAME/$MAIN_ACTIVITY" > "$ARTIFACTS/relaunch-after-force-stop.log" 2>&1
    sleep 3
    run_flow team-room-recover "$GITHUB_WORKSPACE/.maestro/team-room-recover.yaml"
  else
    echo "Could not force-stop application: $stop_rc" > "$ARTIFACTS/interruption-procedure.txt"
    status=$stop_rc
  fi
fi

printf '%s\n' "$status" > "$ARTIFACTS/maestro-exit-code.txt"
timeout --kill-after=5s 45s adb logcat -d -b crash > "$ARTIFACTS/app-crash-buffer.log" || true
timeout --kill-after=5s 45s adb logcat -d > "$ARTIFACTS/logcat.txt" || true
grep -E "FATAL EXCEPTION|AndroidRuntime|ANR in|Application Not Responding|ACRA|${PACKAGE_NAME}" "$ARTIFACTS/logcat.txt" > "$ARTIFACTS/app-crash.log" || true
timeout --kill-after=5s 20s adb shell screencap -p > "$ARTIFACTS/final-screen.png" || true
timeout --kill-after=5s 20s adb shell uiautomator dump /sdcard/window-after.xml >/dev/null 2>&1 || true
timeout --kill-after=5s 20s adb pull /sdcard/window-after.xml "$ARTIFACTS/window-after.xml" >/dev/null 2>&1 || true
exit "$status"
