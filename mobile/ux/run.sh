#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
out="$PWD/build/ux"
mkdir -p "$out"
sdkDir="${ROBOLECTRIC_SDK_DIR:-$HOME/.m2/repository/org/robolectric/android-all-instrumented/15-robolectric-13954326-i7}"
androidJar="$sdkDir/android-all-instrumented-15-robolectric-13954326-i7.jar"
test -f "$androidJar" || { echo "Missing Robolectric SDK: $androidJar" >&2; exit 1; }
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
rm -f "$out"/*.png
for aar in "$cache"/androidx.test/monitor/1.8.0/*/*.aar "$cache"/androidx.test.espresso/espresso-idling-resource/*/*/*.aar; do
    unzip -p "$aar" classes.jar > "$out/$(basename "$aar").jar"
done
cpPaths=$(find "$cache" -name '*.jar' | grep -E '/org.robolectric/|/(junit-4.13.2|hamcrest-core-1.3|asm[^/]*-9.8|asm-util-9.7|asm-analysis-9.7|javax.inject-1|javax.annotation-api-1.3.2|guava-33.2.1-jre|failureaccess-1.0.2|bcprov-jdk18on-1.81|conscrypt-openjdk-uber-2.5.2|kotlin-stdlib-2.0.20|sqlite4java-1.0.392|icu4j-77.1|annotation-jvm-1.9.1|snakeyaml-2.4|auto-value-annotations-1.11.0)\.jar$' | paste -sd : -)
classPath="$out:$out/*:$cpPaths:$androidJar"
suite=RitmUx
tests=(ux/RitmUx.java)
if [[ "${1:-}" == "--audit" ]]; then
    suite=RitmAudit
    tests+=(ux/RitmAudit.java)
fi
javac -encoding UTF-8 -cp "$sdk/platforms/android-35/android.jar:$classPath" -d "$out" "${tests[@]}"
java -Djava.awt.headless=true -Drobolectric.offline=true -Drobolectric.dependency.dir="$sdkDir" -Dshots="$out" -cp "$classPath" org.junit.runner.JUnitCore "local.wearable.tracker.$suite"
