#!/usr/bin/env bash
# Fetch the binary libraries this app builds against, from their
# official source, pinned by SHA-256. They are not stored in this
# repository (text-only snapshot); build.sh runs this automatically.
# Re-running is safe: when every extracted file already matches its
# pinned hash, nothing is downloaded. Requires: curl, sha256sum,
# python3.
set -euo pipefail
cd "$(dirname "$0")"

# ONNX Runtime 1.20.0 (MIT, see libs/LICENSE-onnxruntime.txt), official
# Maven Central Android artifact. Only the Java API jar and the
# arm64-v8a / armeabi-v7a native libraries are extracted (the app's
# ABIs); the AAR's x86/x86_64 libraries and headers are not used.
AAR_URL="https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.20.0/onnxruntime-android-1.20.0.aar"
AAR_SHA="07a8f71ef890afed8c6087a56220e6d558a492804276ee2dd7cb7f6262242027"

# dest-in-repo  path-in-aar  sha256
FILES="
libs/onnxruntime-1.20.0.jar classes.jar 69f3821a90d07c9d2c4f5bc7640cdb0ff5df28962a5bd87fd95f3410bbfc421c
libs/jni/arm64-v8a/libonnxruntime.so jni/arm64-v8a/libonnxruntime.so 52329b7c8e5fcd5c1aa88b01093215faaef362e3f3d0e374cb8b10d1e4704677
libs/jni/arm64-v8a/libonnxruntime4j_jni.so jni/arm64-v8a/libonnxruntime4j_jni.so ac94a0df9d6f2e4eb2a18723807e4cb2e38b5a78bceb9c367bcbf84633171649
libs/jni/armeabi-v7a/libonnxruntime.so jni/armeabi-v7a/libonnxruntime.so 634fc9868e3ac188f78feb75c9fd8bfe6cb5f52bda84df0863fbaebe083e6350
libs/jni/armeabi-v7a/libonnxruntime4j_jni.so jni/armeabi-v7a/libonnxruntime4j_jni.so bd95ce75c1e0ec91b563c9953b52b595a2edfc5fb4ca6e5f0ca30f0935824838
"

all_ok=1
while read -r dest _ sha; do
  [ -n "$dest" ] || continue
  if [ ! -f "$dest" ] || ! echo "$sha  $dest" | sha256sum -c - >/dev/null 2>&1; then
    all_ok=0
  fi
done <<EOF
$FILES
EOF
if [ "$all_ok" = 1 ]; then
  echo "ok (cached) ONNX Runtime 1.20.0 in libs/"
  echo "All dependencies present and verified."
  exit 0
fi

mkdir -p build/fetch
echo "==> onnxruntime-android-1.20.0.aar (Maven Central)"
curl -fsSL --retry 3 -o build/fetch/onnxruntime-android-1.20.0.aar.part "$AAR_URL"
echo "$AAR_SHA  build/fetch/onnxruntime-android-1.20.0.aar.part" | sha256sum -c -
mv build/fetch/onnxruntime-android-1.20.0.aar.part build/fetch/onnxruntime-android-1.20.0.aar

FILES="$FILES" python3 - <<'PYEOF'
import hashlib, os, zipfile
aar = zipfile.ZipFile('build/fetch/onnxruntime-android-1.20.0.aar')
for line in os.environ['FILES'].strip().splitlines():
    dest, inner, sha = line.split()
    data = aar.read(inner)
    got = hashlib.sha256(data).hexdigest()
    if got != sha:
        raise SystemExit(f'SHA-256 mismatch for {inner}: {got} != {sha}')
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    with open(dest, 'wb') as f:
        f.write(data)
    print(f'ok {dest}')
PYEOF
rm -f build/fetch/onnxruntime-android-1.20.0.aar

echo "All dependencies present and verified."
