# Robo 3D R1 Plus · LYD Marlin 2.1.3

The current built-in profile (unchanged profile ID `robo3d-r1-plus`) targets the project's [LYD Marlin 2.1.3 v0.2.1 configuration](https://github.com/lydiaperspective/lyd-robo3d-r1-plus/tree/main/firmware/marlin) at firmware commit `3f84150`. This replaces the legacy SRAMP profile. Existing user-created printer/process profiles are preserved. Older custom machine profiles with a positive `zProbeOffsetMm` keep legacy M565 semantics; select the new built-in machine before creating a modern custom copy.

| Setting | Firmware reference |
|---|---|
| Baud | 250000 |
| Origin / travel | front-left; 220 × 220 × 200 mm |
| Extruder / nozzle / filament | 1 / 0.4 mm / 1.75 mm |
| Steps/mm X/Y/Z/E | 80 / 80 / 800 / 723.38 |
| Max feed rates X/Y/Z/E | 150 / 150 / 5 / 25 mm/s |
| Max accelerations X/Y/Z/E | 1000 / 1000 / 100 / 3000 mm/s² |
| Print / retract / travel acceleration | 800 / 1000 / 1000 mm/s² |
| Classic jerk X/Y/Z/E | 8 / 8 / 0.4 / 5 mm/s |
| Max target temperatures (firmware overshoot allowance) | 260°C nozzle / 100°C bed |
| Probe | nozzle-contact, 3×3 bilinear, 10 mm margin; 200 mm probe span |
| Z screw | TR8×4; 4 mm lead (verify if replaced) |

The physical safe surface may be smaller than firmware travel. Verify clips, protector, purge path and all homing/endstop behavior before printing. The current EEPROM values may differ from compile-time settings; check M503. The app does not increase firmware limits.

## Start, layer and end G-code

The modern profile sets millimetres, absolute XYZ and relative E; heats the bed, sets the nozzle to a 150°C standby target, waits for the bed, homes with G28, probes with G29, then waits for the selected print temperature. The editable optional purge line uses X5–80/Y5 and resets E; verify the path before use. Z lifts are 5 mm/s or slower. Each layer uses G92 E0 in the existing before-layer-change hook. End code waits for movement, turns off both heaters and the part fan, and requests disabling X/Y/E without explicitly disabling Z; firmware idle timeout may still disable Z.

Modern start code intentionally does **not** issue M565 or overwrite M851. Keep the individually calibrated probe offset in firmware EEPROM; a new app or print preset must not reset the user's first layer. Re-slice after changing printer profiles. Imported G-code is sent as-is and must be inspected separately.

## Process presets

These are conservative experimental starting points, not measured performance guarantees or exact imports of the user's separate desktop slicer JSON files.

| Preset | Layer | Main speed | Outer wall | Nozzle | Bed | Walls | Infill |
|---|---:|---:|---:|---:|---:|---:|---:|
| PLA balanced | 0.24 mm | 55 mm/s | 35 mm/s | 210°C | 60°C | 3 | 15% |
| PLA fast | 0.30 mm | 75 mm/s | 48 mm/s | 215°C | 60°C | 2 | 10% |
| PLA strong | 0.24 mm | 45 mm/s | 29 mm/s | 210°C | 60°C | 4 | 35% |

The fine-detail and low-cooling ABS profiles remain available. For the modern Robo profile the Orca adapter applies separate outer wall, top, bridge and support speeds; 120 mm/s travel, 800 mm/s² print, 1000 mm/s² travel, 300 mm/s² initial layer, gyroid infill and a starting 9 mm³/s PLA volumetric cap where supported by the bundled engine. The machine-limit settings are used for estimation, not to intentionally overwrite firmware acceleration/jerk limits. Speed depends on extrusion flow, geometry and machine condition; reduce it if adhesion, quality or extrusion suffers.

## Calibration

See [BED-ALIGNMENT.md](BED-ALIGNMENT.md) for the supervised automatic scan and manual screw adjustment tool. For the prior firmware's reference and historical diagnostic snapshot, see [PRINTER-PROFILE-LEGACY-SRAMP.md](PRINTER-PROFILE-LEGACY-SRAMP.md).
