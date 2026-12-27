#!/bin/sh
# Essais du noyau + contrôle de types, SANS produire d'APK. Usage : verifier.sh [android.jar]
# Le SDK public récent n'étant pas toujours présent, android.jar 23 + doublures suffisent au contrôle partiel.
set -eu
cd "$(dirname "$0")/.."; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
L=$(dirname "$(dirname "$(readlink -f "$(command -v gradle)")")")/lib
S=$(ls "$L"/kotlin-stdlib-2*.jar); CP=$(ls "$L"/kotlin-*.jar "$L"/kotlinx-coroutines-core-jvm*.jar "$L"/annotations*.jar "$L"/trove4j*.jar 2>/dev/null | tr '\n' ':')
kc() { java -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect "$@"; }
kc -cp "$S" -d "$T/noyau" noyau/src; java -Dstdout.encoding=UTF-8 -cp "$T/noyau:$S" ci.optimum.transcribe.noyau.EssaisKt
J=${1:-/usr/lib/android-sdk/platforms/android-23/android.jar}
[ -f "$J" ] || { echo "Contrôle de types Android : NON TESTÉ (android.jar absent)"; exit 0; }
mkdir -p "$T/d" "$T/s"; javac -nowarn --release 8 -cp "$J" -d "$T/d" $(find controle/doublures -name '*.java') 2>/dev/null
cp essai-capture/src/main/kotlin/ci/optimum/transcribe/essai/*.kt "$T/s/"
perl -pi -e 's/startForegroundService\(/startService(/; s/AudioSource\.UNPROCESSED/AudioSource.MIC/' "$T"/s/*.kt
kc -no-jdk -cp "$T/d:$J:$S" -d "$T/o" noyau/src/main "$T/s"
echo "Contrôle de types Android : PASS (partiel : API 23 + doublures ; la compilation réelle reste à faire)"
