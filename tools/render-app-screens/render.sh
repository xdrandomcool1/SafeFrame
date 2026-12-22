#!/bin/bash
# Renders the app's Compose screens to PNG with Robolectric: no emulator, no phone.
#   rsync -a --exclude build/ --exclude .gradle/ --exclude local.properties SafeFrame-Android/ /tmp/sf-shots/
#   ANDROID_HOME=... JAVA_HOME=<jdk 17> tools/render-app-screens/render.sh /tmp/sf-shots
# The pictures land in <copy>/app/shots/. It rewrites build files, so give it a copy. About 2 minutes
# on the build VM (tools/gcp-build-vm).
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
cd "$1"   # a throwaway copy of SafeFrame-Android, never the repository itself
rm -rf app/tests/unit && mkdir -p app/tests/unit && cp "$HERE/ShotTest.kt" app/tests/unit/
sed -i '/wear/s/, ":wear"//' settings.gradle.kts
sed -i '/org.gradle.java.home/d; s/-Xmx3072m/-Xmx5g/' gradle.properties
echo "sdk.dir=${ANDROID_HOME:-$HOME/android-sdk}" > local.properties
python3 - <<'P'
p='app/build.gradle.kts'; s=open(p).read()
s=s.replace('unitTests.isReturnDefaultValues = true','unitTests.isReturnDefaultValues = true\n        unitTests.isIncludeAndroidResources = true\n        unitTests.all { it.systemProperty("roborazzi.test.record","true"); it.systemProperty("robolectric.pixelCopyRenderMode","hardware"); it.maxHeapSize="4g"; it.testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.SHORT; events("failed","passed") } }',1)
s=s.replace('    testImplementation("junit:junit:4.13.2")','''    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.04.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.32.2")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.32.2")''',1)
s=s.replace('testImplementation("org.json:json:20231013")','//testImplementation("org.json:json:20231013")')
open(p,'w').write(s)
P
grep -n include settings.gradle.kts
export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}" JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}"
sh ./gradlew --console=plain :app:testDebugUnitTest --continue
