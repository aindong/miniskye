#!/bin/sh
# Starts MiniSkye on an iPhone or simulator and keeps it running. Ctrl-C to quit.
#   ./run.sh                      the simulator that is already booted
#   TEAM=ABCDE12345 ./run.sh ID   a real iPhone (ID from: xcrun xctrace list devices)
set -e
cd "$(dirname "$0")"
id=${1:-$(xcrun simctl list devices booted | grep -oE '[0-9A-F-]{36}' | head -1)}
[ -n "$id" ] || { echo "Boot a simulator or pass a device id."; exit 1; }
exec xcodebuild test -project MiniSkye.xcodeproj -scheme MiniSkye -destination "id=$id" -derivedDataPath build \
  -collect-test-diagnostics never -only-testing:"Runner/Runner/${TEST:-testServe}" -allowProvisioningUpdates ${TEAM:+DEVELOPMENT_TEAM=$TEAM}
