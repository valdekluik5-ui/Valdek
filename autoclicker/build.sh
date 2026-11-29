#!/usr/bin/env bash
# Builds FastClicker.apk with the Android SDK command-line tools (no Gradle).
# Needs: ANDROID_HOME with build-tools;34.0.0 and platforms;android-34, plus a JDK 17+.
# Signing: KEYSTORE=<file.p12> KEYPASS=<password> (alias "fastclicker"). Without them a throwaway key is made,
# and Android will then refuse to install later builds over this one (uninstall first).
set -euo pipefail
cd "$(dirname "$0")"
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
VERSION_CODE="${VERSION_CODE:-1}"; VERSION_NAME="${VERSION_NAME:-1.0}"

SHIZUKU=13.1.5

rm -rf build && mkdir -p build/classes build/gen build/libs
# Shizuku client library (Maven Central): the classes.jar inside each .aar
for lib in api provider aidl shared; do
  curl -sSfL -o "build/libs/$lib.aar" "https://repo1.maven.org/maven2/dev/rikka/shizuku/$lib/$SHIZUKU/$lib-$SHIZUKU.aar"
  unzip -p "build/libs/$lib.aar" classes.jar > "build/libs/$lib.jar"
done
LIBS=$(ls build/libs/*.jar | tr '\n' ':')

"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/linked.apk -I "$ANDROID_JAR" --manifest AndroidManifest.xml build/res.zip --java build/gen \
  --min-sdk-version 24 --target-sdk-version 34 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME"
javac --release 8 -nowarn -classpath "$ANDROID_JAR:$LIBS" -d build/classes $(find src build/gen -name '*.java')
"$BT/d8" --release --min-api 24 --lib "$ANDROID_JAR" --output build $(find build/classes -name '*.class') build/libs/*.jar
cp build/linked.apk build/unaligned.apk
(cd build && zip -q -X unaligned.apk classes.dex)
"$BT/zipalign" -p -f 4 build/unaligned.apk build/aligned.apk

if [ -z "${KEYSTORE:-}" ]; then
  KEYSTORE=build/throwaway.p12; KEYPASS=throwaway
  keytool -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 -storepass "$KEYPASS" -alias fastclicker \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Fast Clicker" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KEYPASS" --ks-key-alias fastclicker \
  --out build/FastClicker.apk build/aligned.apk
"$BT/apksigner" verify --verbose build/FastClicker.apk
echo "built build/FastClicker.apk"
