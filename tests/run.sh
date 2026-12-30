#!/usr/bin/env bash
# JVM unit tests for the pure core (no Android, no device needed).
set -euo pipefail
cd "$(dirname "$0")/.."
for cand in "$HOME/.local/jdk" "$HOME/workspace/android-toolchain/jdk"; do
  if [ -x "$cand/bin/java" ]; then
    export JAVA_HOME="$cand"
    export PATH="$JAVA_HOME/bin:$PATH"
    break
  fi
done
mkdir -p build/test-classes
javac -encoding UTF-8 -d build/test-classes \
  src/com/defha/voiceisolator/Fft.java \
  src/com/defha/voiceisolator/Dsp.java \
  src/com/defha/voiceisolator/WavIo.java \
  src/com/defha/voiceisolator/Resampler.java \
  src/com/defha/voiceisolator/Sha256.java \
  src/com/defha/voiceisolator/MixMath.java \
  src/com/defha/voiceisolator/ModelInfo.java \
  src/com/defha/voiceisolator/Names.java \
  src/com/defha/voiceisolator/Trim.java \
  src/com/defha/voiceisolator/OutFormats.java \
  src/com/defha/voiceisolator/ModelArchive.java \
  src/com/defha/voiceisolator/TrimSelection.java \
  src/com/defha/voiceisolator/WavePeaks.java \
  src/com/defha/voiceisolator/LegalNotices.java \
  src/com/defha/voiceisolator/Appearance.java \
  src/com/defha/voiceisolator/Strings.java \
  src/com/defha/voiceisolator/WorkState.java \
  src/com/defha/voiceisolator/DownloadPlan.java \
  src/com/defha/voiceisolator/SavePlan.java \
  src/com/defha/voiceisolator/Enhance.java \
  src/com/defha/voiceisolator/BatchQueue.java \
  src/com/defha/voiceisolator/Lyrics.java \
  src/com/defha/voiceisolator/LyricsRecovery.java \
  src/com/defha/voiceisolator/VideoExportPlan.java \
  src/com/defha/voiceisolator/ResultVideoPlan.java \
  src/com/defha/voiceisolator/Fx.java \
  src/com/defha/voiceisolator/ClipPlan.java \
  src/com/defha/voiceisolator/BurnPlan.java \
  src/com/defha/voiceisolator/MelSpectrogram.java \
  src/com/defha/voiceisolator/WhisperTokenizer.java \
  src/com/defha/voiceisolator/LyricsModelInfo.java \
  tests/TestMain.java
java -cp build/test-classes TestMain
