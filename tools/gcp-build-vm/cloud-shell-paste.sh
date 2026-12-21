# Paste this whole block into Google Cloud Shell (shell.cloud.google.com).
# It writes two files to your Cloud Shell home and runs the first one; nothing else is changed there.
# Set the project first if Cloud Shell has none: gcloud config set project <PROJECT_ID>
cat > ~/sf-bootstrap-vm.sh <<'SFBOOT'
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
SFBOOT
cat > ~/sf-create-vm.sh <<'SFCREATE'
#!/usr/bin/env bash
# Cloud Shell version of create-vm.sh (written by cloud-shell-paste.sh).
#   bash ~/sf-create-vm.sh                         # n2d-standard-8 Spot, us-central1-a
#   SF_SPOT=0 SF_MACHINE=t2d-standard-4 bash ~/sf-create-vm.sh
#
# What it does (safe to run again; existing pieces are kept):
#   1. enables the Compute Engine API in the current gcloud project,
#   2. lets Google's Compute Engine service agent start/stop VMs (needed by the schedule),
#   3. creates the instance schedule: start 06:00, stop 23:00 Europe/Budapest,
#   4. creates the VM (Debian 12, x86_64, pd-balanced disk, ephemeral IP, schedule attached),
#   5. copies bootstrap-vm.sh to the VM and runs it (JDK 17, Android SDK/NDK, Rust).
# No key, password or token is sent anywhere by this script.
set -euo pipefail

NAME="${SF_VM_NAME:-sf-build}"
REGION="${SF_REGION:-us-central1}"
ZONE="${SF_ZONE:-${REGION}-a}"
MACHINE="${SF_MACHINE:-n2d-standard-8}"
SPOT="${SF_SPOT:-1}"
DISK_GB="${SF_DISK_GB:-60}"
SCHEDULE="${SF_SCHEDULE:-${NAME}-night-off}"
START_CRON="${SF_START_CRON:-0 6 * * *}"
STOP_CRON="${SF_STOP_CRON:-0 23 * * *}"
TZ_NAME="${SF_TIMEZONE:-Europe/Budapest}"
BOOT="$HOME/sf-bootstrap-vm.sh"

PROJECT="${SF_PROJECT:-${GOOGLE_CLOUD_PROJECT:-$(gcloud config get-value project 2>/dev/null)}}"
[ -n "$PROJECT" ] || { echo "No project: SF_PROJECT=<PROJECT_ID> bash ~/sf-create-vm.sh" >&2; exit 1; }
echo "Project: $PROJECT  VM: $NAME  $MACHINE  $ZONE  spot=$SPOT  disk=${DISK_GB}GB"

echo "== 1/5 Compute Engine API"
gcloud services enable compute.googleapis.com --project "$PROJECT"

echo "== 2/5 Service agent may start/stop VMs (instance schedules)"
NUMBER="$(gcloud projects describe "$PROJECT" --format='value(projectNumber)')"
# The agent account appears once Compute Engine has been used; creating it is idempotent.
gcloud beta services identity create --service=compute.googleapis.com --project "$PROJECT" >/dev/null 2>&1 || true
gcloud projects add-iam-policy-binding "$PROJECT" \
  --member="serviceAccount:service-${NUMBER}@compute-system.iam.gserviceaccount.com" \
  --role=roles/compute.instanceAdmin.v1 --condition=None >/dev/null

echo "== 3/5 Instance schedule $SCHEDULE ($START_CRON start, $STOP_CRON stop, $TZ_NAME)"
if gcloud compute resource-policies describe "$SCHEDULE" --region "$REGION" --project "$PROJECT" >/dev/null 2>&1; then
  echo "exists, kept"
else
  gcloud compute resource-policies create instance-schedule "$SCHEDULE" --project "$PROJECT" --region "$REGION" \
    --vm-start-schedule="$START_CRON" --vm-stop-schedule="$STOP_CRON" --timezone="$TZ_NAME" \
    --description="SafeFrame build VM: off at night"
fi

echo "== 4/5 VM $NAME"
if gcloud compute instances describe "$NAME" --zone "$ZONE" --project "$PROJECT" >/dev/null 2>&1; then
  echo "exists, kept"
else
  spot_flags=()
  # A Spot VM can be stopped by Google at any time; STOP keeps the disk, the schedule starts it at 06:00.
  [ "$SPOT" = "1" ] && spot_flags=(--provisioning-model=SPOT --instance-termination-action=STOP)
  gcloud compute instances create "$NAME" --project "$PROJECT" --zone "$ZONE" \
    --machine-type "$MACHINE" "${spot_flags[@]+"${spot_flags[@]}"}" \
    --image-family debian-12 --image-project debian-cloud \
    --boot-disk-size "${DISK_GB}GB" --boot-disk-type pd-balanced \
    --resource-policies "$SCHEDULE" \
    --labels purpose=safeframe-build
fi

echo "== 5/5 Toolchain on the VM (asks you to accept the Android SDK licences)"
gcloud compute instances start "$NAME" --zone "$ZONE" --project "$PROJECT" >/dev/null 2>&1 || true
gcloud compute scp "$BOOT" "$NAME:~/bootstrap-vm.sh" --zone "$ZONE" --project "$PROJECT"
gcloud compute ssh "$NAME" --zone "$ZONE" --project "$PROJECT" -- -t 'bash ~/bootstrap-vm.sh'

echo
echo "Done. Build from the Mac with: sh tools/gcp-build-vm/build-on-vm.sh (repo: tools/gcp-build-vm/)"
echo "Set a budget alert by hand: console.cloud.google.com → Billing → Budgets & alerts (100 USD)."
SFCREATE
bash ~/sf-create-vm.sh
