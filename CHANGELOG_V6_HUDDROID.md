# HudDroid V6 dashboard refresh

- Rebuilt the Monitor tab around the supplied HUD reference: live FPS gauge, compact CPU/GPU/RAM/temperature cards, FPS history, quick profiles, device overview, storage summary, and shortcuts.
- Reused the existing metrics repository and FPS history view; dashboard values are sourced from the live MetricsSnapshot.
- Kept Overlay and Settings tabs and existing Root/Shizuku access flows.
- Removed legacy dashboard cards from the visible monitor screen while retaining hidden binding targets needed by the current activity implementation.
- Version bumped to 1.3.0 (versionCode 4).

Build and device verification are still required before treating this source as a release APK.
