# Lyd Slice Mobile

Native Android 3D-print preparation app for importing STL models, arranging a build plate, configuring print settings, slicing, and sending G-code over USB serial or (planned) OctoPrint.

## Current status

The app integrates an ARM64 OrcaSlicer-derived native engine for local STL slicing, with an interactive 3D model view and G-code toolpath preview. USB printing now uses a connected-device foreground service with a persistent progress notification, notification pause/resume/stop actions, and a partial CPU wake lock during active jobs. The USB serial session is shared outside the Compose screen so navigating away does not close it. Device discovery, Android USB permission handling, firmware/temperature queries, and acknowledgement-based G-code streaming are included. USB hardware communication and print behaviour still require testing on the target Robo 3D R1 Plus.

## Target hardware

- Android 16 (API 36)
- Samsung Galaxy Tab S10 Lite
- Robo 3D R1 Plus
- OctoPrint

## Project structure

- `app/` — Android application and Compose UI
- `app/src/main/java/com/lydiaperspective/lydslice/data/` — printer, model, and print-setting data types
- `app/src/main/java/com/lydiaperspective/lydslice/ui/` — application screens and theme
- `docs/ROADMAP.md` — implementation plan and technical decisions

## Install and update with Obtainium

Slice Mobile publishes a rolling development APK as a GitHub prerelease named **Development build**. Obtainium can monitor that release and install each new APK.

### One-time maintainer setup (required for update-compatible APKs)

The development APK must be signed with the same private key for every release. The GitHub Actions workflow expects these repository Actions secrets:

- `ANDROID_SIGNING_KEYSTORE_BASE64` — Base64-encoded contents of a dedicated JKS signing keystore.
- `ANDROID_SIGNING_STORE_PASSWORD` — keystore password.
- `ANDROID_SIGNING_KEY_ALIAS` — key alias.
- `ANDROID_SIGNING_KEY_PASSWORD` — key password.

Create a dedicated development key (keep the keystore and passwords backed up securely; never commit them):

```bash
keytool -genkeypair -v -keystore lyd-slice-dev.jks -alias lyd-slice-dev -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 lyd-slice-dev.jks
```

Add the four values under GitHub repository **Settings → Secrets and variables → Actions → New repository secret**. Use the alias entered above. Do not share the keystore or passwords. Losing this key prevents Android from installing future updates over builds signed with it.

The workflow assigns a monotonically increasing Android version code and publishes the signed APK as `lyd-slice-dev.apk` on the rolling `dev` prerelease. Pull requests continue to produce unsigned-debug test artifacts only; they do not replace the Obtainium release.

### Add Slice Mobile in Obtainium

1. Install Obtainium from its [official GitHub releases](https://github.com/ImranR98/Obtainium/releases).
2. Open Obtainium and choose **Add App**.
3. Enter this repository URL as the app source: `https://github.com/lydiaperspective/lyd-slice-mobile`.
4. Use **GitHub Releases** as the source type if Obtainium asks.
5. Enable **Include prereleases**. This is essential: the rolling `dev` release is deliberately marked as a prerelease.
6. If an APK asset filter is available, set it to `^lyd-slice-dev\\.apk# Lyd Slice Mobile

Native Android 3D-print preparation app for importing STL models, arranging a build plate, configuring print settings, slicing, and sending G-code over USB serial or (planned) OctoPrint.

## Current status

The app integrates an ARM64 OrcaSlicer-derived native engine for local STL slicing, with an interactive 3D model view and G-code toolpath preview. USB printing now uses a connected-device foreground service with a persistent progress notification, notification pause/resume/stop actions, and a partial CPU wake lock during active jobs. The USB serial session is shared outside the Compose screen so navigating away does not close it. Device discovery, Android USB permission handling, firmware/temperature queries, and acknowledgement-based G-code streaming are included. USB hardware communication and print behaviour still require testing on the target Robo 3D R1 Plus.

## Target hardware

- Android 16 (API 36)
- Samsung Galaxy Tab S10 Lite
- Robo 3D R1 Plus
- OctoPrint

## Project structure

- `app/` — Android application and Compose UI
- `app/src/main/java/com/lydiaperspective/lydslice/data/` — printer, model, and print-setting data types
- `app/src/main/java/com/lydiaperspective/lydslice/ui/` — application screens and theme
- `docs/ROADMAP.md` — implementation plan and technical decisions

## Install and update with Obtainium

Slice Mobile publishes a rolling development APK as a GitHub prerelease named **Development build**. Obtainium can monitor that release and install each new APK.

### One-time maintainer setup (required for update-compatible APKs)

The development APK must be signed with the same private key for every release. The GitHub Actions workflow expects these repository Actions secrets:

- `ANDROID_SIGNING_KEYSTORE_BASE64` — Base64-encoded contents of a dedicated JKS signing keystore.
- `ANDROID_SIGNING_STORE_PASSWORD` — keystore password.
- `ANDROID_SIGNING_KEY_ALIAS` — key alias.
- `ANDROID_SIGNING_KEY_PASSWORD` — key password.

Create a dedicated development key (keep the keystore and passwords backed up securely; never commit them):

```bash
keytool -genkeypair -v -keystore lyd-slice-dev.jks -alias lyd-slice-dev -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 lyd-slice-dev.jks
```

Add the four values under GitHub repository **Settings → Secrets and variables → Actions → New repository secret**. Use the alias entered above. Do not share the keystore or passwords. Losing this key prevents Android from installing future updates over builds signed with it.

The workflow assigns a monotonically increasing Android version code and publishes the signed APK as `lyd-slice-dev.apk` on the rolling `dev` prerelease. Pull requests continue to produce unsigned-debug test artifacts only; they do not replace the Obtainium release.

 so Obtainium selects the intended development APK rather than another release asset.
7. Check the detected app/release details and confirm the selected APK is exactly `lyd-slice-dev.apk`.
8. Add the app, then use **Check for updates** once to verify Obtainium can see the current development release.

The first install may require allowing Obtainium to install apps from that source in Android settings. Obtainium checks and downloads updates; Android still displays its normal installation confirmation where required. Future successful pushes to `main` run the Android build workflow and update the rolling `dev` prerelease. Obtainium can then detect the newer APK during its next update check.

### Switching from an earlier debug build

Android only permits an in-place update when the new APK is signed with the same signing certificate as the installed app. If an earlier Slice Mobile build was installed directly from Android Studio or another debug-build workflow, its certificate may differ from the stable development signing key used for Obtainium releases.

If Android reports a signature/package conflict, do not repeatedly retry the install. First export or otherwise preserve any app data you need, if the app provides a way to do so. Uninstalling the old app may delete its local data; only uninstall it once you are prepared for that possibility. Then install `lyd-slice-dev.apk` through Obtainium. Future releases signed with the same development key should update in place.

## Open in Android Studio

1. Clone this repository.
2. Open the repository root in Android Studio (a recent stable version with Android 16 SDK support is recommended).
3. Install Android SDK Platform 36 and the Android SDK Build-Tools requested by Gradle.
4. Sync the project and run the `app` configuration on an Android 16 device or emulator.

The Gradle wrapper JAR is not included in this initial scaffold. If Gradle is installed locally, run `gradle wrapper` from the project root to generate wrapper files, then commit them.

## Print profiles and tuning

The settings screen includes built-in Robo R1 Plus starting profiles for PLA balanced/detail/draft and ABS low-cooling use, plus editable custom profiles saved on the device. A quality-versus-speed control adjusts layer height and print speed together, and printer/material-aware guidance warns about settings outside documented starting ranges. Presets are advisory starting points, not validated G-code recipes.

See [docs/PRINTER-PROFILE.md](docs/PRINTER-PROFILE.md) for the research notes, profile values, caveats and source links.

## Printer profiles

The Printer tab lets you select a built-in machine preset or create and save custom printer profiles. The initial presets include the Robo 3D R1 Plus and a generic FFF printer. Editing a built-in preset automatically creates a custom copy; it does not overwrite the original. Printer configuration includes build volume and plate geometry, heated-bed/chamber options, extruders and nozzle sizes, filament diameter, temperature ceilings, G-code flavor, printhead clearances, gantry height, and start/end G-code.

See [docs/PRINTER-SETTINGS.md](docs/PRINTER-SETTINGS.md) for the Cura-inspired settings list, preset caveats, and current implementation boundaries.

## Slicing engine and preview

- The app uses the pinned OrcaSlicer Mobile `libslic3r` ARM64 native engine through its JNI ABI.
- Android builds fetch a checksum-verified engine archive from the Feresa Slicer project during `preBuild`; the native binaries are not committed to this repository.
- The Workspace includes an interactive 3D STL preview and switches to a layer/toolpath preview after slicing.
- Multiple STL files are parsed and composed into a single binary STL plate before native slicing. Binary and ASCII STL input are supported.
- Auto-arrange uses a deterministic shelf-packing layout with 3 mm spacing, checks the configured rectangular build volume, and updates the plate preview.
- The plate composer supports stored XY centre positions, Z rotation and Z offset; interactive touch controls for those transforms are still pending.
- The composer currently limits a plate to 100 models and 500,000 triangles total, with a 64 MB per-file input limit. Circular/custom build plates are not supported by auto-arrange.
- The native engine currently targets `arm64-v8a` and Android API 28+.
- G-code output is local and can be exported through Android's Save File picker.
- The Print tab supports direct USB host serial connection through USB OTG and can send either the current sliced file or an imported G-code file. It waits for firmware `ok` acknowledgements and streams the selected file as-is, including its configured start G-code.
- Active USB print transfers run in a connected-device foreground service with a persistent notification and pause/resume/stop actions. The service holds a partial CPU wake lock while printing; the screen also prevents display sleep while visible. This improves background reliability but cannot prevent cable disconnects, device shutdowns, firmware faults, or forced process termination.
- Camera timelapse capture and camera-based print-failure detection are planned roadmap items, not implemented yet.
- Slicing performs preflight checks for supported rectangular beds, positive machine dimensions, nozzle/filament values, temperature ceilings, layer height, and speed/infill ranges.
- The model is centered on the configured plate, placed on Z=0, and rejected if its bounds exceed the configured build volume.
- Generated output is checked for actual G-code movement commands before the app marks slicing as successful.
- The adapter emits warnings when printer start/end G-code is missing and while the R1 Plus profile remains unverified.

The OrcaSlicer-derived integration is distributed under AGPL-3.0. See `LICENSE`, `licenses/feresa/NOTICE.md`, and `licenses/feresa/THIRD_PARTY_NOTICES.md`. The app must preserve the corresponding source and license obligations when redistributed.

Generated G-code must be inspected in the preview and checked against the physical R1 Plus firmware, dimensions, temperatures, motion limits, and start/end G-code before printing.

## Safety

Never send generated G-code to a printer until it has been checked for the correct machine dimensions, temperatures, motion limits, start/end G-code, and firmware compatibility.
