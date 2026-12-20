#!/usr/bin/env bash
# Runs the smoke test on the emulator and keeps what is needed to see why it failed. The result is published to branch build-logs.
cd "${GITHUB_WORKSPACE:-$(cd "$(dirname "$0")/../.." && pwd)}" || exit 1
{
  echo "date: $(date -u)"
  echo "== adb devices"; adb devices -l 2>&1
  echo "== boot completed?"; adb shell getprop sys.boot_completed 2>&1
  echo "== android sdk / abi"; adb shell getprop ro.build.version.sdk 2>&1; adb shell getprop ro.product.cpu.abi 2>&1
  echo "== kvm"; ls -l /dev/kvm 2>&1; id
  echo "== memory and disk"; free -m 2>&1; df -h . 2>&1 | tail -2
} > smoke-emu-info.txt 2>&1
timeout 2700 bash tools/ci/smoke-all.sh > smoke-script.log 2>&1
rc=$?
{ echo "== smoke-all exit code $rc"; adb devices -l 2>&1; ls -la smoke-* 2>&1 | head -30; } >> smoke-emu-info.txt 2>&1
tail -80 smoke-script.log
exit $rc
