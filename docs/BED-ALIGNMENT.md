# Supervised USB bed scan and gantry alignment

This tool targets the original Robo R1 Plus running the LYD Marlin 2.1.3 firmware. It is not an automatic independent dual-Z synchronization routine. Both Z motors on this machine share a driver; do not use G34 or disable endstops to try to synchronize them.

## Before starting

- Verify the exact printer firmware and functional homing, both nozzle-contact switches, seated endstop brackets, and clear travel; disconnect any OctoPrint host.
- Remove the print, tools, and obstructions. Clean and cool the nozzle. Keep the printer idle with both heater targets at zero.
- Connect over USB in Print; select the modern Robo profile in Printer, enter the bed temperature (60°C for PLA) and confirm the supervised scan. Stay at the printer and app. Be ready to cut power if motion or heating is abnormal.

## Sequence and failure handling

The process-scoped USB calibration session excludes printing, jogging, disconnect/reconnect and independent polling. It verifies the M115 machine and probe capabilities, waits for queued movement (M400), checks M105, sets M140 and polls M105 until the selected bed temperature has remained within 1°C for 3 minutes (15-minute bound). It sends G21, G90, G28, checks that z_min is open via M119, runs G29 with a five-minute timeout, parses the fresh nine-point grid, waits for motion and turns heaters off. G29 may itself save EEPROM in this firmware. The app never sends M500, M851, M201, M203 or G34 during calibration. Homing invalidates interrupted-print recovery.

Stop requests are cooperative at acknowledged command boundaries, not an emergency stop. The physical power switch is the immediate emergency stop. If serial acknowledgment is lost or the controller reports an error, the tool invalidates the connection and instructs the user to switch off printer power: it cannot assert that heaters or movement have stopped. Android process death is also not a safe abort mechanism.

## Reading the map

Marlin's bilinear table columns advance left to right (+X), rows front to rear (+Y). The visual map displays rear at the top, front at the bottom. Positive values mean a higher relative probe point; color encodes height relative to the nine-point mean, while the cells show the raw values. Peak-to-valley = max − min. Average right minus average left is X slope across the probe span; rear minus front is Y slope. A least-squares plane fit reports residual peak-to-valley as a proxy for nonplanarity/noisy probing.

A 3 × 3 scan is a limited sample and cannot diagnose whether the X slope is from gantry tilt, bed tilt, loose mechanics or probe repeatability. Inspect mounting and both probe switches, and repeat the scan if warped/noisy. The optional estimate uses the verified nominal 200 mm probe span and a **measured** screw center spacing: correction = abs(right mean − left mean) × screw spacing / 200. This assumes all X slope is gantry tilt. The high relative bed side would require raising the gantry on that side if independently confirmed. Do not use this estimate as a blind adjustment.

## Physical confirmation

Let the printer cool. Raise the gantry using normal controls, turn off power and unplug USB/power. Measure from the same glass bed plane to the underside of the same X guide rod at both ends. Enter the measurements in the caliper calculator. With a verified TR8×4 screw, one complete revolution moves 4 mm, so 0.10 mm = 9°, 0.50 mm = 45°. Lower the higher side slowly by the measured difference, rechecking with the caliper. Keep probe brackets seated and do not force the gantry or nozzle down into the bed. Large discrepancies require inspection, not large blind turns. A starting goal is within 0.10 mm, subject to measurement repeatability.

Reconnect, repeat the scan at the same temperature and verify first-layer height separately. Global M851 offset cannot correct bed tilt or warp. No independent motor adjustment is performed by the software.

## Validation

Pure JVM tests cover the real owner-provided G29 output with interleaved temperature/busy messages, plane fit, flat mesh, malformed or incomplete mesh rejection, lead-screw arithmetic and modern start-code ordering. The GitHub Actions debug build runs these tests. Android USB transport, heat stabilization, error/cancel handling, native Orca settings and physical hardware behavior need supervised validation. Do not treat unit tests as printer commissioning.
