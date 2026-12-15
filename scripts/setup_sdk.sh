#!/usr/bin/env bash
# Install the Android SDK pieces this harness needs into $ANDROID_HOME (default
# ~/android-sdk) and create the AVD. No root needed; nothing is installed system-wide.
set -euo pipefail

SDK="${ANDROID_HOME:-$HOME/android-sdk}"
API="${DTH_API:-34}"
IMAGE="${DTH_IMAGE:-system-images;android-$API;default;x86_64}"
AVD="${DTH_AVD:-dth_api$API}"
CLT_ZIP="${DTH_CLT_ZIP:-commandlinetools-linux-17093898_latest.zip}"

mkdir -p "$SDK/cmdline-tools"
if [[ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]]; then
  tmp="$(mktemp -d)"
  echo "downloading $CLT_ZIP"
  curl -fsSL "https://dl.google.com/android/repository/$CLT_ZIP" -o "$tmp/clt.zip"
  unzip -q "$tmp/clt.zip" -d "$tmp"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$tmp"
fi

export ANDROID_HOME="$SDK" ANDROID_SDK_ROOT="$SDK"
SM="$SDK/cmdline-tools/latest/bin/sdkmanager"
yes | "$SM" --licenses >/dev/null 2>&1 || true
"$SM" "platform-tools" "emulator" "platforms;android-$API" "build-tools;34.0.0" "$IMAGE"

if ! "$SDK/emulator/emulator" -list-avds | grep -qx "$AVD"; then
  echo no | "$SDK/cmdline-tools/latest/bin/avdmanager" create avd -n "$AVD" -k "$IMAGE" -d pixel_5
fi
echo "AVD ready: $AVD"
"$SDK/emulator/emulator" -accel-check || echo "NOTE: no usable hardware acceleration (see README)"
