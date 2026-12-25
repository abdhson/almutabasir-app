#!/usr/bin/env bash
set +e

ARTIFACTS="$GITHUB_WORKSPACE/e2e-artifacts"
mkdir -p "$ARTIFACTS"

# Wait for a fully booted emulator before starting persistent evidence capture.
timeout 60s adb wait-for-device
boot_ready=0
for _ in $(seq 1 60); do
  if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; then
    boot_ready=1
    break
  fi
  sleep 2
done
if [[ "$boot_ready" -ne 1 ]]; then
  echo "Emulator did not report sys.boot_completed=1." > "$ARTIFACTS/run-status.txt"
  exit 1
fi

adb logcat -c
adb logcat -b all -v threadtime > "$ARTIFACTS/logcat-live.txt" 2>&1 &
LOGCAT_PID=$!
stop_logcat_capture() {
  if [[ -n "${LOGCAT_PID:-}" ]]; then
    kill "$LOGCAT_PID" 2>/dev/null || true
    wait "$LOGCAT_PID" 2>/dev/null || true
    LOGCAT_PID=""
  fi
}
trap stop_logcat_capture EXIT

echo "Built application source SHA: $(cat "$ARTIFACTS/app-source-sha.txt" 2>/dev/null || echo unavailable)"

adb install -r "$GITHUB_WORKSPACE/app-source/android/src/android/app/build/outputs/apk/debug/app-debug.apk" > "$ARTIFACTS/adb-install.log" 2>&1
install_rc=$?
if [[ $install_rc -ne 0 ]]; then
  echo "adb install failed: $install_rc" > "$ARTIFACTS/run-status.txt"
  exit "$install_rc"
fi
adb shell am start -W -n "$PACKAGE_NAME/$MAIN_ACTIVITY" > "$ARTIFACTS/am-start.log" 2>&1
sleep 5
adb exec-out screencap -p > "$ARTIFACTS/pre-maestro-screen.png"
adb shell uiautomator dump /sdcard/window-before.xml >/dev/null 2>&1
adb pull /sdcard/window-before.xml "$ARTIFACTS/window-before.xml" >/dev/null 2>&1

status=0
FLOW_RC=0
run_flow() {
  flow_name="$1"
  flow_file="$2"
  echo "::group::Maestro flow: $flow_name"
  timeout --kill-after=30s 15m maestro test "$flow_file" \
    -e TEST_EMAIL="$TEST_EMAIL" -e TEST_PASSWORD="$TEST_PASSWORD" \
    -e TEST_API_KEY="$TEST_API_KEY" -e TEST_API_BASE_URL="$TEST_API_BASE_URL" \
    -e TEST_MODEL_ID="$TEST_MODEL_ID" -e TEST_USER_AGENT="$TEST_USER_AGENT" \
    --format junit --output "$ARTIFACTS/${flow_name}-results.xml" \
    --test-output-dir "$ARTIFACTS/screenshots/${flow_name}" \
    --debug-output "$ARTIFACTS/maestro-debug/${flow_name}"
  FLOW_RC=$?
  printf '%s\n' "$FLOW_RC" > "$ARTIFACTS/${flow_name}-exit-code.txt"
  if [[ $FLOW_RC -ne 0 && $status -eq 0 ]]; then status=$FLOW_RC; fi
  echo "::endgroup::"
}

# Prepare the application/provider/team fixture. Room and general-chat checks
# use final response markers; interruption is a separate terminal-phase test.
run_flow app-setup "$GITHUB_WORKSPACE/.maestro/app-setup.yaml"
setup_rc=$FLOW_RC

run_flow team-room-start "$GITHUB_WORKSPACE/.maestro/team-room-start.yaml"

# Run independent chat checks before the force-stop test, so process death
# cannot suppress them or make their results depend on a transient badge.
run_flow unified-chat "$GITHUB_WORKSPACE/.maestro/unified-chat.yaml"

# Interruption/recovery is isolated at the end. The YAML exits successfully
# only after it actually observes RUNNING; otherwise we never force-stop.
run_flow team-room-interrupt-start "$GITHUB_WORKSPACE/.maestro/team-room-interrupt-start.yaml"
interrupt_start_rc=$FLOW_RC
if [[ $interrupt_start_rc -eq 0 ]]; then
  adb shell am force-stop "$PACKAGE_NAME" > "$ARTIFACTS/force-stop.log" 2>&1
  stop_rc=$?
  if [[ $stop_rc -eq 0 ]]; then
    echo "Force-stopped only after team-room-interrupt-start observed RUNNING." > "$ARTIFACTS/interruption-procedure.txt"
    sleep 5
    adb shell am start -W -n "$PACKAGE_NAME/$MAIN_ACTIVITY" > "$ARTIFACTS/relaunch-after-force-stop.log" 2>&1
    sleep 3
    run_flow team-room-recover "$GITHUB_WORKSPACE/.maestro/team-room-recover.yaml"
  else
    echo "Could not force-stop application: $stop_rc" > "$ARTIFACTS/interruption-procedure.txt"
    [[ $status -eq 0 ]] && status=$stop_rc
  fi
else
  echo "Recovery/force-stop not attempted: isolated interruption flow did not confirm RUNNING (exit $interrupt_start_rc)." > "$ARTIFACTS/interruption-procedure.txt"
fi

[[ $setup_rc -ne 0 && $status -eq 0 ]] && status=$setup_rc

printf '%s\n' "$status" > "$ARTIFACTS/maestro-exit-code.txt"
# Preserve the continuous log even when ADB/emulator disappears during a flow.
if timeout --kill-after=5s 45s adb logcat -d -b crash > "$ARTIFACTS/app-crash-buffer.log" 2>/dev/null; then
  :
else
  printf '%s\n' "Final crash-buffer dump unavailable; see logcat-live.txt." > "$ARTIFACTS/app-crash-buffer-status.txt"
fi
if timeout --kill-after=5s 45s adb logcat -d > "$ARTIFACTS/logcat.txt" 2>/dev/null; then
  :
else
  printf '%s\n' "Final logcat dump unavailable; continuous capture is in logcat-live.txt." > "$ARTIFACTS/logcat-final-status.txt"
fi
grep -E "FATAL EXCEPTION|AndroidRuntime|ANR in|Application Not Responding|ACRA|OutOfMemoryError|lowmemorykiller|Killed process|${PACKAGE_NAME}" "$ARTIFACTS/logcat-live.txt" "$ARTIFACTS/logcat.txt" > "$ARTIFACTS/app-crash.log" 2>/dev/null || true
stop_logcat_capture
if timeout --kill-after=5s 20s adb shell screencap -p > "$ARTIFACTS/final-screen.png" 2>/dev/null; then :; else rm -f "$ARTIFACTS/final-screen.png"; fi
timeout --kill-after=5s 20s adb shell uiautomator dump /sdcard/window-after.xml >/dev/null 2>&1 || true
timeout --kill-after=5s 20s adb pull /sdcard/window-after.xml "$ARTIFACTS/window-after.xml" >/dev/null 2>&1 || true
exit "$status"
