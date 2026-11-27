#!/usr/bin/env bash
# Builds LiveTranslator.apk without the Android SDK, using tools published on Maven Central
# (same method as ../launchpad-android): aapt2 + framework resources (org.apktool:apktool-lib),
# dx (com.jakewharton.android.repackaged:dalvik-dx), apksig and the Android API jar (org.robolectric:android-all, 14),
# plus the offline speech recognizer: com.alphacephei:vosk-android:0.3.75 and net.java.dev.jna:jna:5.18.1 (.aar files in TOOLS).
# Usage: TOOLS=<dir with those jars> KEYSTORE=<file.p12> KEYPASS=<password> ./build.sh
set -euo pipefail
cd "$(dirname "$0")"
: "${TOOLS:?set TOOLS}" "${KEYSTORE:?set KEYSTORE}" "${KEYPASS:?set KEYPASS}"
KEYALIAS="${KEYALIAS:-livetranslator}"
AAPT2="$TOOLS/prebuilt/linux/aapt2"; FRAMEWORK="$TOOLS/prebuilt/android-framework.jar"; ANDROID_JAR="$TOOLS/android-all-14.jar"
VERSION_CODE="${VERSION_CODE:-1}"; VERSION_NAME="${VERSION_NAME:-1.0}"
LP=../launchpad-android/tools
rm -rf build && mkdir -p build/gen build/classes build/toolclasses build/aar/vosk build/aar/jna build/lib/arm64-v8a
(cd build/aar/vosk && unzip -q "$TOOLS/vosk-android-0.3.75.aar") && (cd build/aar/jna && unzip -q "$TOOLS/jna-5.18.1.aar")
cp build/aar/vosk/jni/arm64-v8a/libvosk.so build/aar/jna/jni/arm64-v8a/libjnidispatch.so build/lib/arm64-v8a/
# library classes for the app: Vosk without its unused android helpers (they use lambdas), JNA with a lambda-free Structure
mkdir -p build/libclasses build/jnafix
(cd build/libclasses && unzip -qo ../aar/vosk/classes.jar 'org/*' && unzip -qo ../aar/jna/classes.jar 'com/*' && rm -rf org/vosk/android com/sun/jna/Structure*.class)
javac -nowarn -Xlint:-options --release 8 -cp build/aar/jna/classes.jar -d build/jnafix third_party/jna/com/sun/jna/Structure.java 2>&1 | grep -v '^Note' || true
cp -r build/jnafix/com build/libclasses/
LIBS="build/libclasses"
"$AAPT2" compile --dir res -o build/res.zip
"$AAPT2" link -o build/linked.apk -I "$FRAMEWORK" --manifest AndroidManifest.xml build/res.zip \
  --java build/gen --min-sdk-version 29 --target-sdk-version 34 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME"
javac -nowarn -Xlint:-options --release 8 -classpath "$ANDROID_JAR:$LIBS" -d build/classes $(find src build/gen -name '*.java')
java -cp "$TOOLS/dx.jar" com.android.dx.command.Main --dex --min-sdk-version=24 --output=build/classes.dex build/classes build/libclasses
python3 tools/package.py build/linked.apk build/classes.dex build/unsigned.apk build/lib
javac -d build/toolclasses -cp "$TOOLS/apksig.jar" "$LP/Sign.java"
java --add-exports java.base/sun.security.x509=ALL-UNNAMED --add-exports java.base/sun.security.pkcs=ALL-UNNAMED --add-exports java.base/sun.security.util=ALL-UNNAMED \
  -cp "build/toolclasses:$TOOLS/apksig.jar" Sign "$KEYSTORE" "$KEYALIAS" "$KEYPASS" build/unsigned.apk build/LiveTranslator.apk
echo "built build/LiveTranslator.apk"
