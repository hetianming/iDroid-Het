#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Release build of iDroid with the refined home screen.
#  - Java/resources come from this (Het) tree, including the new HomeActivity.
#  - Java/resources are the COMPLETE official tiann/iDroid source tree at the latest
#    beta tag synced by sync-and-build.sh (including every upstream fix), with only the
#    new home screen and custom features added.
#  - Native .so / firmware assets come from the matching official beta base APK, so the
#    kernel (libikernel.so) understands exactly the boot arguments this tree's Java passes.
#  - libidroidpanel.so is rebuilt from THIS tree's display.c + video.c with NDK so its JNI
#    symbols match this tree's Java (packNative / sameBytes included).
set -e
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
SDK="${ANDROID_HOME:-/root/android-sdk}"
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-37.0/android.jar"
[ -f "$JAR" ] || JAR="$SDK/platforms/android-37/android.jar"
[ -f "$JAR" ] || JAR="$SDK/platforms/android-36/android.jar"
BASE="${BASE_APK:-$ROOT/releases/iDroid-beta.apk}"
KS="$ROOT/build/release.keystore"
KS_PASS="${KS_PASS:-idroid2026}"
OUT="${OUT_APK:-$ROOT/build/iDroid-het-release.apk}"
# Application id: keep the Java package (dev.idroid.panel) intact for JNI symbol binding,
# but publish/install the APK under a .het id so it can coexist with the official build.
APP_ID="${APP_ID:-com.AndtmiOS.He}"
# Version tracks the exact official beta base APK so every upstream update is reflected
# automatically (no hardcoded stale version after an official release).
OFF_BADGING=$("$BT/aapt" dump badging "$BASE" 2>/dev/null | head -1)
OFF_VER_NAME=$(printf '%s' "$OFF_BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
OFF_VER_CODE=$(printf '%s' "$OFF_BADGING" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p")
[ -n "$OFF_VER_NAME" ] || OFF_VER_NAME="0.12.0-39-g27741987"
[ -n "$OFF_VER_CODE" ] || OFF_VER_CODE="1537"
VER="${VER_NAME:-${OFF_VER_NAME}-home}"
CODE="${VER_CODE:-$OFF_VER_CODE}"
# Never regress below our last shipped AndmiOS versionCode, or overwrite installs fail.
MIN_CODE=1700
if [ -z "$VER_CODE" ] && [ "$CODE" -lt "$MIN_CODE" ]; then CODE="$MIN_CODE"; fi
O="$ROOT/build/release"

[ -f "$JAR" ] || { echo "missing android.jar" >&2; exit 1; }
[ -f "$BASE" ] || { echo "missing base apk $BASE" >&2; exit 1; }
[ -f "$KS" ] || { echo "missing keystore" >&2; exit 1; }

rm -rf "$O" && mkdir -p "$O/classes" "$O/hidden" "$O/dex" "$O/gen" "$O/extract"

if [ -n "${MERGED_RES_APK:-}" ] && [ -f "$MERGED_RES_APK" ]; then
  echo "[1-2/8] use merged resources base (official MMSpace res + AndmiOS res)"
  cp -f "$MERGED_RES_APK" "$O/base.apk"
  if [ -n "${MERGED_R_JAVA:-}" ] && [ -f "$MERGED_R_JAVA" ]; then
    mkdir -p "$O/gen/dev/idroid/panel"
    cp -f "$MERGED_R_JAVA" "$O/gen/dev/idroid/panel/R.java"
  fi
else
  echo "[1/8] aapt2 compile resources"
  "$BT/aapt2" compile --dir "$ROOT/app/res" -o "$O/res.zip"

  echo "[2/8] aapt2 link (release, no debug)"
  "$BT/aapt2" link -o "$O/base.apk" -I "$JAR" \
    --manifest "$ROOT/app/AndroidManifest.xml" --java "$O/gen" \
    --rename-manifest-package "$APP_ID" \
    --version-code "$CODE" --version-name "$VER" "$O/res.zip"
fi

echo "[3/8] javac (hidden-api stubs + runtime jars + all app sources)"
if [ -d "$ROOT/app/hidden-api" ]; then
  javac --release 8 -Xlint:-options -cp "$JAR" -d "$O/hidden" \
    $(find "$ROOT/app/hidden-api" -name '*.java')
fi
RUNTIME_JARS="$(ls "$ROOT/app/libs/runtime"/*.jar 2>/dev/null || true)"
CP="$JAR:$O/hidden"
for rj in $RUNTIME_JARS; do CP="$CP:$rj"; done
javac --release 8 -Xlint:-options -cp "$CP" -d "$O/classes" \
  $(find "$ROOT/app/src" "$O/gen" -name '*.java')

echo "[4/8] d8 -> classes.dex"
if [ -n "${PORT_CLASSES_DEX:-}" ] && [ -f "$PORT_CLASSES_DEX" ]; then
  # Prebuilt multidex with the MMSpace OpenHarmony engine merged in (IdroidApp extends
  # com.mmspace.app.HostApplication). Use the assembled dex directly so JNI symbols and
  # the rootfs bridge stay byte-exact.
  cp -f "$PORT_CLASSES_DEX" "$O/dex/classes.dex"
  cp -f "$PORT_CLASSES2_DEX" "$O/dex/classes2.dex"
  (cd "$O/dex" && zip -q -j ../base.apk classes.dex classes2.dex)
else
  find "$O/classes" -name '*.class' > "$O/dex-args.txt"
  for rj in $RUNTIME_JARS; do printf '%s\n' "$rj" >> "$O/dex-args.txt"; done
  "$BT/d8" --lib "$JAR" --min-api 26 --output "$O/dex" "@$O/dex-args.txt"
  (cd "$O/dex" && zip -q -j ../base.apk classes.dex)
fi

echo "[5/8] native so + assets from official base, merged with our boot animation"
(cd "$O/extract" && unzip -q "$BASE" 'lib/*' 'assets/*')
if [ -d "$ROOT/app/assets" ]; then
  mkdir -p "$O/extract/assets"
  cp -Rf "$ROOT/app/assets/." "$O/extract/assets/"
fi

echo "[6/8] rebuild libidroidpanel.so from this tree (JNI match)"
NDK="${ANDROID_NDK:-$SDK/ndk/29.0.14206865}"
CC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang"
if [ -x "$CC" ]; then
  "$CC" -O2 -Wall -Wextra -shared -fPIC \
    -o "$O/extract/lib/arm64-v8a/libidroidpanel.so" \
    "$ROOT/app/jni/display.c" "$ROOT/app/jni/video.c" \
    -landroid -lnativewindow -llog -ldl
  echo "  JNI symbols:"
  "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm" -D \
    "$O/extract/lib/arm64-v8a/libidroidpanel.so" 2>/dev/null | grep ' T Java_' | awk '{print $3}' | sort || true
else
  echo "  WARN: no NDK clang; keeping base panel so"
fi
if [ -n "${PORT_DIST:-}" ] && [ -d "$PORT_DIST" ]; then
  # Merge MMSpace's native engine (libmmspace_*.so) and small assets (guest_apps,
  # rootfs.manifest.json, gpu notices). The 545MB rootfs.tar.xz is NOT bundled —
  # HarmonyActivity downloads it on demand to /sdcard/AndmiOS/rootfs.tar.xz.
  if [ -d "$PORT_DIST/lib" ]; then
    mkdir -p "$O/extract/lib/arm64-v8a"
    cp -Rf "$PORT_DIST/lib/." "$O/extract/lib/arm64-v8a/"
  fi
  if [ -d "$PORT_DIST/assets" ]; then
    mkdir -p "$O/extract/assets"
    cp -Rf "$PORT_DIST/assets/." "$O/extract/assets/"
  fi
fi
(cd "$O/extract" && zip -q -r ../base.apk lib assets)
# MediaPlayer needs an uncompressed, aligned asset to read via AssetFileDescriptor.
if [ -f "$O/extract/assets/boot_sound.mp3" ]; then
  zip -q -d "$O/base.apk" assets/boot_sound.mp3 || true
  (cd "$O/extract" && zip -q -0 ../base.apk assets/boot_sound.mp3)
fi

echo "[7/8] zipalign"
"$BT/zipalign" -f -p 4 "$O/base.apk" "$O/aligned.apk"

echo "[8/8] release sign"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$OUT" "$O/aligned.apk"

echo "=== verify ==="
"$BT/apksigner" verify --print-certs "$OUT" | head -12
"$BT/aapt2" dump badging "$OUT" | grep -iE 'launchable|versionName|versionCode|application-label|debuggable' | head -10
ls -lh "$OUT"
