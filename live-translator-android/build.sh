#!/usr/bin/env bash
# Builds LiveTranslator.apk without the Android SDK, using tools published on Maven Central
# (same method as ../launchpad-android): aapt2 + framework resources (org.apktool:apktool-lib),
# dx (com.jakewharton.android.repackaged:dalvik-dx), apksig and the Android API jar (org.robolectric:android-all, 14).
# Usage: TOOLS=<dir with those jars> KEYSTORE=<file.p12> KEYPASS=<password> ./build.sh
set -euo pipefail
cd "$(dirname "$0")"
: "${TOOLS:?set TOOLS}" "${KEYSTORE:?set KEYSTORE}" "${KEYPASS:?set KEYPASS}"
KEYALIAS="${KEYALIAS:-livetranslator}"
AAPT2="$TOOLS/prebuilt/linux/aapt2"; FRAMEWORK="$TOOLS/prebuilt/android-framework.jar"; ANDROID_JAR="$TOOLS/android-all-14.jar"
VERSION_CODE="${VERSION_CODE:-1}"; VERSION_NAME="${VERSION_NAME:-1.0}"
LP=../launchpad-android/tools
rm -rf build && mkdir -p build/gen build/classes build/toolclasses
"$AAPT2" compile --dir res -o build/res.zip
"$AAPT2" link -o build/linked.apk -I "$FRAMEWORK" --manifest AndroidManifest.xml build/res.zip \
  --java build/gen --min-sdk-version 29 --target-sdk-version 34 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME"
javac -nowarn -Xlint:-options --release 8 -classpath "$ANDROID_JAR" -d build/classes $(find src build/gen -name '*.java')
java -cp "$TOOLS/dx.jar" com.android.dx.command.Main --dex --min-sdk-version=24 --output=build/classes.dex build/classes
python3 "$LP/package.py" build/linked.apk build/classes.dex build/unsigned.apk
javac -d build/toolclasses -cp "$TOOLS/apksig.jar" "$LP/Sign.java"
java --add-exports java.base/sun.security.x509=ALL-UNNAMED --add-exports java.base/sun.security.pkcs=ALL-UNNAMED --add-exports java.base/sun.security.util=ALL-UNNAMED \
  -cp "build/toolclasses:$TOOLS/apksig.jar" Sign "$KEYSTORE" "$KEYALIAS" "$KEYPASS" build/unsigned.apk build/LiveTranslator.apk
echo "built build/LiveTranslator.apk"
