#!/usr/bin/env bash
# Creates the SafeFrame build VM on Google Compute Engine (run on the Mac, gcloud CLI logged in).
#
#   sh tools/gcp-build-vm/create-vm.sh            # n2d-standard-8 Spot, us-central1-a
#   SF_SPOT=0 SF_MACHINE=t2d-standard-4 sh tools/gcp-build-vm/create-vm.sh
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
HERE="$(cd "$(dirname "$0")" && pwd)"

PROJECT="$(gcloud config get-value project 2>/dev/null)"
[ -n "$PROJECT" ] || { echo "No gcloud project set: gcloud config set project <PROJECT_ID>" >&2; exit 1; }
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
gcloud compute scp "$HERE/bootstrap-vm.sh" "$NAME:~/bootstrap-vm.sh" --zone "$ZONE" --project "$PROJECT"
gcloud compute ssh "$NAME" --zone "$ZONE" --project "$PROJECT" -- -t 'bash ~/bootstrap-vm.sh'

echo
echo "Done. Build from the Mac with: sh tools/gcp-build-vm/build-on-vm.sh"
echo "Set a budget alert by hand: console.cloud.google.com → Billing → Budgets & alerts (100 USD)."
