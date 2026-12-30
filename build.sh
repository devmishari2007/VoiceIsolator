#!/usr/bin/env bash
# Build VoiceIsolator.apk without Gradle, using Android build-tools directly.
# Requirements: JDK 17, Android SDK platforms;android-34 + build-tools;34.0.0
# ONNX Runtime 1.20.0 is fetched at build time by fetch-deps.sh from
# Maven Central (SHA-256 pinned; not stored in this text-only repo).
# Signing key: voiceisolator-release.p12 + signing.properties in this folder
# (keep both out of Git; back them up to sign future updates so they
# install over the previous version keeping the model and results).
set -euo pipefail
cd "$(dirname "$0")"
./fetch-deps.sh

if [ -z "${ANDROID_HOME:-}" ]; then
  for cand in "$HOME/Android/Sdk" "$HOME/workspace/android-toolchain/sdk" /opt/android-sdk; do
    if [ -d "$cand" ]; then ANDROID_HOME="$cand"; break; fi
  done
fi
for cand in "$HOME/.local/jdk" "$HOME/workspace/android-toolchain/jdk"; do
  if [ -x "$cand/bin/java" ]; then
    export JAVA_HOME="$cand"
    export PATH="$JAVA_HOME/bin:$PATH"
    break
  fi
done
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
OUT="${1:-./VoiceIsolator.apk}"
VERSION_CODE="${VERSION_CODE:-15}"
VERSION_NAME="${VERSION_NAME:-2.0}"

mkdir -p build/classes build/gen build/dex "$(dirname "$OUT")"
rm -rf build/classes build/dex
mkdir -p build/classes build/dex

echo "==> Compiling resources"
"$BT/aapt2" compile --dir res -o build/res.zip

echo "==> Linking APK"
"$BT/aapt2" link -o build/unsigned.apk \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  --java build/gen \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
  build/res.zip

echo "==> Compiling Java"
find src build/gen -name '*.java' > build/sources.txt
javac -encoding UTF-8 -source 8 -target 8 \
  -classpath "$ANDROID_JAR:libs/onnxruntime-1.20.0.jar" \
  -d build/classes @build/sources.txt

echo "==> Dexing (app + ONNX Runtime Java API)"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output build/dex \
  $(find build/classes -name '*.class') \
  libs/onnxruntime-1.20.0.jar

echo "==> Adding dex + native ONNX Runtime (arm64-v8a, armeabi-v7a)"
python3 - <<'PY'
import zipfile, shutil, glob, os
shutil.copy('build/unsigned.apk', 'build/with-dex.apk')
with zipfile.ZipFile('build/with-dex.apk', 'a', zipfile.ZIP_DEFLATED) as z:
    for dex in sorted(glob.glob('build/dex/classes*.dex')):
        z.write(dex, os.path.basename(dex))
    for abi in ('arm64-v8a', 'armeabi-v7a'):
        for so in sorted(glob.glob('libs/jni/%s/*.so' % abi)):
            z.write(so, 'lib/%s/%s' % (abi, os.path.basename(so)))
PY

echo "==> Aligning"
"$BT/zipalign" -f 4 build/with-dex.apk build/aligned.apk

if [ ! -f signing.properties ]; then
  echo "==> Generating signing password (signing.properties, keep private)"
  python3 - <<'PY'
import secrets
with open('signing.properties', 'w') as f:
    f.write('storepass=' + secrets.token_urlsafe(24) + '\n')
    f.write('alias=voiceisolator\n')
PY
  chmod 600 signing.properties
fi
STOREPASS=$(grep '^storepass=' signing.properties | cut -d= -f2-)
ALIAS=$(grep '^alias=' signing.properties | cut -d= -f2-)

if [ ! -f voiceisolator-release.p12 ]; then
  echo "==> Generating release keystore"
  keytool -genkeypair -keystore voiceisolator-release.p12 -storetype PKCS12 \
    -storepass "$STOREPASS" -keypass "$STOREPASS" -alias "$ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Voice Isolator,O=defha,C=YE"
  chmod 600 voiceisolator-release.p12
fi

echo "==> Signing"
"$BT/apksigner" sign --ks voiceisolator-release.p12 \
  --ks-pass "pass:$STOREPASS" --key-pass "pass:$STOREPASS" \
  --ks-key-alias "$ALIAS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --v4-signing-enabled false \
  --out "$OUT" build/aligned.apk

"$BT/apksigner" verify --verbose "$OUT"
echo "APK ready: $OUT"
ls -lh "$OUT"
