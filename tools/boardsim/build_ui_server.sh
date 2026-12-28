#!/bin/sh
# Builds UiServer.java and starts it in the emulator, reachable on tcp:9009 on this computer, or on $UI_PORT.
# usage: build_ui_server.sh <Android SDK> <folder for the built files>      (JAVA_HOME must be a JDK)
set -e
export MSYS_NO_PATHCONV=1
SDK=$1; OUT=$2; HERE=$(dirname "$0"); ADB="$SDK/platform-tools/adb"
w() { cygpath -m "$1" 2>/dev/null || echo "$1"; }
mkdir -p "$OUT"
JAR=$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar
D8=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)/lib/d8.jar
"$JAVA_HOME/bin/javac" -nowarn --release 11 -proc:none -cp "$(w "$JAR")" -d "$(w "$OUT")" "$(w "$HERE")/UiServer.java"
"$JAVA_HOME/bin/java" -cp "$(w "$D8")" com.android.tools.r8.D8 --min-api 30 --output "$(w "$OUT")" "$(w "$OUT")"/UiServer*.class
"$ADB" shell "pkill -f '[U]iServer'; rm -f /data/local/tmp/boardsim-ui.dex" || true
"$ADB" push "$(w "$OUT")/classes.dex" /data/local/tmp/boardsim-ui.dex >/dev/null
"$ADB" shell "chmod 444 /data/local/tmp/boardsim-ui.dex; CLASSPATH=/data/local/tmp/boardsim-ui.dex nohup app_process /system/bin UiServer >/data/local/tmp/boardsim-ui.log 2>&1 &"
"$ADB" forward tcp:${UI_PORT:-9009} localabstract:boardsim-ui >/dev/null
sleep 1.5; "$ADB" shell cat /data/local/tmp/boardsim-ui.log
