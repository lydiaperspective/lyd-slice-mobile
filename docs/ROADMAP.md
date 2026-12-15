# Development roadmap

## Phase 0 — Android foundation
- [x] Native Kotlin / Jetpack Compose project
- [x] Tablet-friendly navigation shell
- [x] Multiple STL document selection
- [x] Initial print-setting state model and controls
- [x] Robo 3D R1 Plus profile data type
- [ ] Build and run verification in Android Studio
- [x] Add an engine-facing slicing progress and G-code export workflow (requires a real engine implementation)

## Phase 1 — Model workspace
- [x] Add interactive 3D STL model preview
- Parse binary and ASCII STL files and calculate mesh bounds
- Persist imported files in app-managed storage
- [x] Add an interactive 3D viewport with orbit, pan and zoom
- Add model selection and touch gizmos
- [x] Support per-model XYZ placement and three-axis rotation in the plate composition data path
- [x] Validate model placement against the configured build volume
- [x] Implement deterministic shelf-based auto-arrangement with spacing and fit checks
- [x] Add manual numeric move/rotate controls for XYZ and all three rotation axes
- [x] Add six-orientation flat-contact geometry heuristic and larger-first plate packing
- [ ] Add interactive touch gizmos and collision-aware placement editing
- [ ] Compare sliced candidate orientations using support volume, overhang risk, and actual time/material estimates

## Phase 2 — Printer and material profiles
- Confirm the exact R1 Plus build volume and firmware-specific limits
- Add nozzle, filament, temperatures, retraction, acceleration and start/end G-code settings
- [x] Add material presets and editable custom print profiles
- [x] Scope saved print profiles to individual printer profiles and support copying between printers
- Persist projects and settings

## Phase 3 — Slicing engine
- [x] Evaluate and select an Android-packaged OrcaSlicer-derived native engine
- [x] Define an engine adapter and typed slice request/result
- [x] Integrate the checksum-pinned ARM64 native engine and JNI ABI
- [x] Generate G-code from multiple STL files composed into one plate mesh and the current printer/print settings
- [x] Add an interactive G-code toolpath preview
- [x] Add the UI workflow for progress reporting, completion/failure feedback, engine warnings, time/material estimates, and G-code export
- [x] Add multi-model plate composition and automatic arrangement
- [ ] Add cancellation and slicer job interruption
- [ ] Verify the R1 Plus profile, start/end G-code and generated output against known-good test prints before printing

## Phase 4 — OctoPrint
- Configure server URL and API key
- Store credentials using Android Keystore-backed encrypted storage
- Test connection and retrieve printer/job status
- Upload G-code and optionally start a print only after explicit confirmation
- Display upload and print progress

## Phase 5 — Direct USB printing
- [x] Add Android USB host serial-device discovery and permission request flow
- [x] Add serial connection with configurable baud rate
- [x] Add firmware identification and temperature query commands
- [x] Stream G-code one command at a time and wait for firmware acknowledgements
- [x] Add software pause/resume at acknowledged command boundaries with planner drain
- [x] Add explicit print-start confirmation and stop-transfer heater-off requests
- [x] Move active G-code streaming into an Android connected-device foreground service
- [x] Add persistent progress notification with pause/resume/stop actions
- [x] Hold a partial CPU wake lock during active USB printing and keep the display awake while the print screen is visible
- [x] Add manual continuation from an acknowledged G-code command checkpoint after a USB interruption (with modal-mode and absolute-E restoration; firmware position/state still requires manual verification)
- [ ] Verify USB adapter/serial driver and baud rate against the physical Robo 3D R1 Plus
- [ ] Test disconnect/reconnect, long G-code files, firmware errors and recovery
- [ ] Validate pause/stop behaviour on the target firmware before relying on it for unattended use
- [x] Add continuous live nozzle/bed temperature polling with actual and target values
- [x] Add G-code layer tracking and slicer-estimated transfer-time display
- [ ] Add optional USB-device attachment notification and persistent connection settings

## Phase 6 — Camera monitoring and print timelapses
- [ ] Add an opt-in camera setup screen with preview, permission handling, and camera positioning guidance
- [ ] Capture periodic still frames during a print and assemble/export a timelapse after completion
- [ ] Offer configurable capture intervals, resolution/quality, storage limits, and automatic cleanup
- [ ] Keep camera capture in a lifecycle-managed foreground component while a print is active
- [ ] Prototype local print-failure analysis using sampled frames (for example, detecting major print displacement, detached parts, or persistent extrusion irregularities)
- [ ] Start with alerts and user review; collect test examples and measure false-positive/false-negative rates
- [ ] Add optional user-configured automatic stop only after validation, with clear confirmation, safety limits, and a visible audit log
- [ ] Ensure camera processing never blocks the USB serial sender or delays printer acknowledgements
- [ ] Document camera privacy, local storage, and deletion controls

## Phase 7 — Guided printer setup and calibration
- [x] Add a read-only USB diagnostic stage for firmware identity, endstop states, EEPROM/configuration report, current position, and temperatures
- [x] Save diagnostic snapshots separately for each printer profile
- [x] Add profile-scoped five-point manual bed-gap assessment with point variation and report export
- [x] Parse firmware responses into structured capabilities and confidence-labelled values (initial M92/M203/M201 and M119 review)
- [ ] Add guided endstop-state verification without assuming switch polarity (read-only state display added; physical transition test still pending)
- [ ] Verify firmware-specific homing and bed-levelling routines before offering motion tests
- [ ] Add individually confirmed, bounded axis homing/travel checks with abort handling
- [ ] Establish usable bed footprint independently from firmware travel limits (profile envelope and verification warning now displayed)
- [ ] Add guided nozzle-to-bed Z-offset calibration and persist verified results (must remain separate from bed-plane correction)
- [ ] Add calibration report export and profile backup/restore

## Design constraints
- Keep geometry, packing, slicing, and OctoPrint networking outside Compose UI code.
- Treat print-time optimization as an objective requiring a real slicer estimate; the current auto-orientation score is only a geometric heuristic and does not simulate supports or slice time.
- Never silently start a print. Upload and print-start should be separate user-confirmed actions.
