# HudDroid V5

- Rebranded the user-facing app label, main dashboard title, setup wizard, access prompts, and foreground notification to HudDroid.
- Kept the application ID and Kotlin namespace (`com.droidperf`) unchanged to preserve upgrade compatibility and existing data/preferences.
- Added a Live Telemetry panel to the main Monitor screen. It displays FPS average, 1% low, frame time, display refresh rate, device/battery temperature, and battery charge state from the existing MetricsSnapshot stream.
- Unavailable hardware counters are explicitly shown as an em dash rather than fabricated values.
- No extra polling loop was added; the panel reuses the existing sampled StateFlow to avoid increasing overlay or monitoring load.

Build status must be verified with Gradle on a machine with the configured Android/Gradle dependencies available.
- Added a lightweight 60-sample FPS history chart drawn by a custom Android View; it consumes existing snapshots and starts with a collecting state instead of showing fabricated graph data.
