# DroidPerf modernization notes

## UI refresh
- Updated the application palette to a deeper blue-black surface with brighter mint/cyan accents.
- Reworked shared cards with a layered gradient surface, larger corner radius, and stronger border contrast.
- Added a device overview hero panel to the Monitor tab.
- Added clearer supporting descriptions to Overlay and Settings tabs.

## New monitoring profiles
Settings now includes three selectable profiles:
- Eco: 2000 ms sampling; hides selected optional metrics and disables network/latency collection.
- Balanced: 1000 ms sampling with the standard metric set.
- High Detail: 500 ms sampling with the standard metric set.

The profiles update existing persisted OverlayConfig settings; no privileged CPU/GPU clock changes or overclocking are performed.

## Overlay rendering efficiency
- `OverlayView.setStyle` now skips work when style values are unchanged and requests layout only when text size changes.
- Modern overlay updates request layout only when row count, labels, or displayed value character widths change. Ordinary same-width value updates redraw without a full measure/layout pass.

## Validation
- All Android XML resources were parsed successfully with an XML parser.
- APK build was not completed in this environment: the Gradle wrapper needs Gradle 8.9 from services.gradle.org, and the host could not resolve that domain. Install/build testing on a device remains outstanding.
