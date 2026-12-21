#!/usr/bin/env bash
# Installs the SafeFrame Android build toolchain on the build VM (Debian 12, x86_64).
# Run ON THE VM (create-vm.sh does it for you): bash ~/bootstrap-vm.sh
# Safe to run again. Versions match SafeFrame-Android (compileSdk 34, build-tools 34.0.0,
# NDK 26.3.11579264, JDK 17, Rust stable with the three Android targets).
set -euo pipefail

SDK="$HOME/android-sdk"
NDK_VERSION="26.3.11579264"
BUILD_TOOLS="34.0.0"
PLATFORM="android-34"

echo "== packages"
sudo apt-get update -qq
sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq \
  openjdk-17-jdk-headless unzip curl rsync git build-essential pkg-config ca-certificates python3 >/dev/null
JAVA_HOME_17="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"

echo "== swap (only on machines under 20 GB RAM)"
mem_gb=$(( $(awk '/MemTotal/ {print $2}' /proc/meminfo) / 1024 / 1024 ))
if [ "$mem_gb" -lt 20 ] && [ ! -f /swapfile ]; then
  sudo fallocate -l 8G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile >/dev/null && sudo swapon /swapfile
  echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab >/dev/null
fi

echo "== Android command-line tools"
if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  # The newest Linux package from Google's own SDK repository index; a known build if that fails.
  zip_name="$(curl -fsSL https://dl.google.com/android/repository/repository2-3.xml \
    | grep -o 'commandlinetools-linux-[0-9]*_latest\.zip' | sort -t- -k3 -n | tail -1 || true)"
  zip_name="${zip_name:-commandlinetools-linux-11076708_latest.zip}"
  tmp="$(mktemp -d)"
  curl -fsSL "https://dl.google.com/android/repository/$zip_name" -o "$tmp/tools.zip"
  unzip -q "$tmp/tools.zip" -d "$tmp"
  mkdir -p "$SDK/cmdline-tools"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$tmp"
fi
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
export JAVA_HOME="$JAVA_HOME_17"

echo "== Android SDK licences (read and answer y yourself)"
"$SDKMANAGER" --sdk_root="$SDK" --licenses

echo "== SDK packages"
"$SDKMANAGER" --sdk_root="$SDK" --install "platform-tools" "platforms;$PLATFORM" "build-tools;$BUILD_TOOLS" "ndk;$NDK_VERSION"

echo "== Rust"
if [ ! -x "$HOME/.cargo/bin/rustup" ]; then
  curl --proto '=https' --tlsv1.2 -fsSL https://sh.rustup.rs | sh -s -- -y --profile minimal --default-toolchain stable
fi
"$HOME/.cargo/bin/rustup" update stable --no-self-update
"$HOME/.cargo/bin/rustup" target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android

echo "== Gradle settings (user level: wins over the repository's Windows java.home)"
mkdir -p "$HOME/.gradle"
heap_gb=$(( mem_gb / 2 )); [ "$heap_gb" -gt 8 ] && heap_gb=8; [ "$heap_gb" -lt 3 ] && heap_gb=3
cat > "$HOME/.gradle/gradle.properties" <<EOF
org.gradle.java.home=$JAVA_HOME_17
org.gradle.jvmargs=-Xmx${heap_gb}g -Dfile.encoding=UTF-8
org.gradle.parallel=true
org.gradle.caching=true
org.gradle.workers.max=$(nproc)
EOF

echo "== shell environment"
if ! grep -q 'SafeFrame build VM' "$HOME/.profile" 2>/dev/null; then
  cat >> "$HOME/.profile" <<EOF

# SafeFrame build VM
export JAVA_HOME=$JAVA_HOME_17
export ANDROID_HOME=$SDK
export ANDROID_SDK_ROOT=$SDK
export PATH="\$HOME/.cargo/bin:$SDK/platform-tools:\$PATH"
EOF
fi

echo
echo "Ready: $(nproc) vCPU, ${mem_gb} GB RAM, Gradle heap ${heap_gb} GB, NDK $NDK_VERSION"
java -version 2>&1 | head -1
"$HOME/.cargo/bin/rustc" --version
