# Marjane PDA Locator (Android app)

## What this is
Android app for Marjane warehouse PDAs (barcode scanners). Goal: find a lost PDA.
Each PDA runs this same app and plays two roles:
- **Beacon**: BLE-advertises its name (`MARJANE_PDA_XX`) from a foreground service (`BleBackgroundService`).
- **Hunter**: a person opens the app on another PDA/phone and gets a radar (hot/warm/cold from RSSI) for the lost one, and can press "Ring Target PDA" to make it beep.

## Project context (the big picture)
- Client: Marjane store (Berkane). ~17 PDAs (Android 10/11) in a warehouse that keeps losing them.
- Requirement from the company: just a way to find a PDA when it's lost. Nothing more specific.
- Constraints: no access to the warehouse WiFi. Warehouse is full of items/metal, so BLE signal is noisy.
- Full system (only the Android part is in this repo):
  - PDA app (this repo): advertises `MARJANE_PDA_XX` over BLE and can hunt/ring another PDA.
  - ESP32-C6 anchors scan for the PDA beacon and collect RSSI. The plan is RSSI fingerprinting (zone/position from signal patterns), but the exact approach is NOT decided yet.
  - Anchors send raw RSSI samples to a gateway over ESP-NOW; the gateway forwards to a PC (Python), which does the filtering and the dashboard.
  - For now the anchors match on the beacon name `MARJANE_PDA_XX`. Don't change it without asking.
- Open question: fingerprinting may need a steadier or more frequent beacon signal from the PDA (advertise interval, TX power). Don't change the advertising settings unless I ask.
- Real-world usage: staff use it quickly on the shop floor, so simple UI, no setup steps, reliable over polished.
- Possible future: extend the same idea to shopping carts and employees (not in scope now).

## Status
- Works correctly with a single phone (1 beacon + 1 hunter).
- NOT yet working with many PDAs (~17): the ring trigger is a constant payload, so it would ring every PDA in range. Beacon name is hardcoded to `MARJANE_PDA_01`.
- Deadline is overdue. Prefer small, shippable changes over refactors.

## Tech
- Kotlin, package `com.merjane.pdalocator`, single module.
- UI is built in code (`buildUi()` in MainActivity), no XML layouts. Custom `RadarView`.
- Target devices: PDAs on Android 10 and 11 (TODO: confirm minSdk/targetSdk/compileSdk in build.gradle). Don't use newer APIs without a version check.
- BLE only (scan + advertise). No GPS, no network, no backend.
- Key files: `MainActivity.kt`, `BleBackgroundService.kt`, `BleProtocol.kt`, `Ringer.kt`, `RadarView.kt` (TODO: list any others).

## How the BLE protocol works
- Beacon: advertises the device name `MARJANE_PDA_XX`. Hunter finds it by name fragment `MARJANE_PDA` and reads `result.rssi`.
- Ring trigger: the hunter advertises a non-connectable packet with manufacturer data (`BleProtocol.MANUFACTURER_ID` + payload). Packet has no name. The target PDA scans, matches the manufacturer data, and calls `Ringer.start(...)`.
- RSSI thresholds in MainActivity: hot > -65, warm -65..-80, cold below.
- Ring trigger lasts 6 s, ringing audio 10 s.

## ESP-NOW and ESP32 constraints (shapes what the Android side can/can't do)
(Added from general protocol knowledge, TODO: verify against the actual firmware.)
- ESP-NOW only works between Espressif chips. **Android PDAs cannot speak ESP-NOW.** The only PDA -> anchor channel is BLE advertising/scanning. Never design anything that assumes the PDA talks to the gateway or PC directly.
- ESP-NOW payload is small (about 250 bytes per packet), no guaranteed delivery on broadcast, and sender and receiver must be on the same WiFi channel. So the anchors should send compact, raw RSSI samples, not heavy data.
- The ESP32-C6 has a single radio shared between BLE and WiFi/ESP-NOW, so anchors lose scan time when they transmit. Anchor-side sampling is already slow and imprecise, which is why RSSI filtering is done on the PC, not on the anchors.
- BLE advertising limits: a legacy advertising packet is about 31 bytes total, shared between the name and any extra data. So the beacon cannot carry much payload. Keep the name short, and don't add data fields without checking the size.
- Because of all this, the anchors only see: the PDA's name (or manufacturer data) and the RSSI. Anything else the Android app wants to tell the system has to fit in the advertising packet.
- The anchors and the PC are NOT in this repo. Never edit or assume their code.

## Hard constraints and gotchas
- Warehouse has lots of metal and interference, so RSSI is noisy. Never make decisions from a single reading.
- Permissions: Android 12+ needs BLUETOOTH_SCAN/ADVERTISE/CONNECT; Android 10-11 needs location + legacy BLUETOOTH perms. ACCESS_BACKGROUND_LOCATION is intentionally NOT requested (it breaks the permission request on Android 11+). Do not re-add it.
- The foreground service must keep advertising with the screen off.
- Scanning in MainActivity is foreground-only (stopped in onPause) on purpose.
- Do not change the manufacturer ID or the beacon name format without asking: the ESP32 anchors depend on them.

## Current task: per-PDA target ID
1. Each PDA stores its own ID (SharedPreferences, `PdaConfig`). Beacon name = `MARJANE_PDA_%02d`.
2. Ring payload = `[CMD_RING, targetId]`. A PDA only rings if targetId == its own ID (0xFF = ring all).
3. Hunter has a "target PDA number" field. Radar shows only that PDA (falls back to any if empty).
4. Beacon service uses the stored ID instead of hardcoded `_01` and restarts when the ID changes.

## Next tasks, in order
1. Target ID (above).
2. RSSI smoothing: moving average or median over the last 5-10 readings before hot/warm/cold.
3. ScanFilter instead of `startScan(null, ...)`.
4. (Later) Anything related to fingerprinting. Don't start without asking.

## Rules for you (Claude Code)
- Show a short plan before editing more than 2 files.
- Keep changes minimal. No rewrites to Compose or XML, no new libraries, no architecture changes.
- After each task: make sure it builds (`./gradlew assembleDebug`) and say what to test on the device.
- If something needs a real device to verify (BLE, audio, foreground service), say so instead of claiming it works.
- Never remove existing permission checks or try/catch around BLE calls.
- Ask me if anything about the BLE protocol or the ESP32 side is unclear. Don't guess.