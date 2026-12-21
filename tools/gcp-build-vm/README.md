# SafeFrame build VM on Google Compute Engine

Three scripts for an Android build machine that runs 06:00–23:00 (Europe/Budapest) and is
stopped at night, so a 300 USD trial credit lasts the 90 days.

| Script | Runs on | Does |
| --- | --- | --- |
| `create-vm.sh` | Mac | API, schedule permission, start/stop schedule, VM, then `bootstrap-vm.sh` on it |
| `bootstrap-vm.sh` | VM | JDK 17, Android SDK 34 / build-tools 34.0.0 / NDK 26.3.11579264, Rust + 3 Android targets, Gradle settings |
| `build-on-vm.sh` | Mac | starts the VM if needed, syncs the working tree, builds `test` / `debug` / `release`, copies APKs back |

```sh
gcloud auth login && gcloud config set project <PROJECT_ID>
sh tools/gcp-build-vm/create-vm.sh                       # n2d-standard-8 Spot, us-central1-a, 60 GB
sh tools/gcp-build-vm/build-on-vm.sh                     # unit tests
sh tools/gcp-build-vm/build-on-vm.sh debug               # emulator APK
SF_ALLOW_KEYS_ON_VM=1 sh tools/gcp-build-vm/build-on-vm.sh release
```

Settings (environment): `SF_MACHINE` (default `n2d-standard-8`), `SF_SPOT` (`1`/`0`),
`SF_REGION`, `SF_ZONE`, `SF_DISK_GB` (60), `SF_VM_NAME` (`sf-build`), `SF_START_CRON` /
`SF_STOP_CRON` / `SF_TIMEZONE`. Without Spot: `SF_SPOT=0 SF_MACHINE=t2d-standard-4`.

Notes:

- **Costs while stopped:** only the disk. No static IP is reserved (a reserved, unused one is billed).
- **Spot:** Google may stop the VM at any time; a running build is lost, the disk stays, the
  schedule starts it again at 06:00 (or `build-on-vm.sh` starts it).
- **23:00 is a hard stop**, also in the middle of a build.
- **Signing keys** never stay on the VM: `release` copies them into `/dev/shm` (RAM) for one
  `--no-daemon` build and deletes them afterwards, also on failure or Ctrl-C. Without
  `SF_ALLOW_KEYS_ON_VM=1` it refuses. Check the v3 signer of the APK before handing it out
  (AGENTS.md rule 7). The relay URL and Google/FCM ids are copied from `local.properties`, the
  other secrets only in `release`.
- `build-on-vm.sh` runs `gcloud compute config-ssh`, which adds a managed block for the
  project's VMs to `~/.ssh/config` (alias `sf-build.<zone>.<project>`).
- The SDK licences are shown by `bootstrap-vm.sh`; you accept them yourself.
- Set a budget alert by hand: Billing → Budgets & alerts.
