# DroidPerf V4 changes

- Added working one-tap overlay metric presets on the Monitor tab: Minimal, Gaming, Detailed, Thermal, and Battery.
- The selected preset is reflected in the dashboard and is persisted through the existing SettingsRepository.
- Removed duplicate Settings shortcuts for Overlay Options (already available in the Overlay tab) and Monitoring Profile (now directly available as dashboard quick profiles).
- Kept the existing sampling interval control, access management, diagnostics, overlay styles, and core telemetry collectors.
- Version bumped to 1.1.0.

No CPU/GPU overclocking or system tuning commands were added; presets only control which metrics are collected/displayed and the existing overlay configuration.
