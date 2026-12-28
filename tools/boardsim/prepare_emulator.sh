#!/bin/sh
# Turns on USB host support in a running Android emulator and starts the board agent in it.
# Needs an emulator image that allows `adb root` (Google APIs, not Google Play), and the agent built with
# the NDK:  clang --target=x86_64-linux-android26 -O2 -o agent agent.c
# Nothing here survives a restart of the emulator: the feature is added with a bind mount.
#
# usage: prepare_emulator.sh <path to adb> <path to built agent> [simulator port]
set -e
export MSYS_NO_PATHCONV=1
ADB=$1; AGENT=$2; PORT=${3:-3240}
"$ADB" root >/dev/null; "$ADB" wait-for-device
"$ADB" push "$(cygpath -w "$AGENT" 2>/dev/null || echo "$AGENT")" /data/local/tmp/boardsim-agent >/dev/null
if ! "$ADB" shell pm list features | grep -q android.hardware.usb.host; then
    "$ADB" shell '
        F=/vendor/etc/permissions/handheld_core_hardware.xml; T=/data/local/tmp/features.xml
        sed "s#</permissions>#<feature name=\"android.hardware.usb.host\" /></permissions>#" $F > $T
        chmod 644 $T; chcon u:object_r:vendor_configs_file:s0 $T; mount --bind $T $F
        setenforce 0; stop; start'
    sleep 5
    until [ "$("$ADB" shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && "$ADB" shell pm list features 2>/dev/null | grep -q usb.host; do sleep 2; done
fi
"$ADB" shell 'setenforce 0; chmod 755 /data/local/tmp/boardsim-agent; pkill boardsim-agent; true'
# One network only: when the emulator changes from mobile data to Wi-Fi it drops the connections made over the other.
"$ADB" shell 'svc wifi disable; true'
"$ADB" shell "nohup /data/local/tmp/boardsim-agent 10.0.2.2 $PORT >/data/local/tmp/boardsim-agent.log 2>&1 &"
"$ADB" shell pm list features | grep usb
echo "ready: run boardsim.py on port $PORT"
