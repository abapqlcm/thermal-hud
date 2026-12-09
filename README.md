# Thermal HUD

Floating overlay for Android showing three live values: **FPS of the foreground app**, **CPU temperature**, **battery temperature**. Uses [Shizuku](https://shizuku.rikka.app/) (shell uid, no root).

- Compact glass pill, drag anywhere, tap to expand to a card with sparklines, pinch (or drag the card's corner grip) to resize; size slider in the app. Size and position are remembered.
- **FPS** is measured, never estimated: `dumpsys SurfaceFlinger --latency <layer>` on the foreground app's buffer layer (SurfaceView for games), counting frames whose *actual present* timestamp falls in the last second. Fallbacks: `dumpsys gfxinfo <pkg> framestats` (HWUI frames completed in the last second, only while the app is drawing via HWUI), then `service call SurfaceFlinger 1013` page-flip counter delta (all frames presented on the display). Every source is retried with back-off. If none works the HUD shows `--`.
- **CPU temp**: hottest of the CPU thermal zones in `/sys/class/thermal` (cpu*, soc_max, mtktscpu, ...), read through the Shizuku shell in one batched command; if no CPU-named zone exists, the hottest plausible non-battery/charger/modem zone (labelled).
- **Diagnostics** (main screen): current FPS source, foreground app, layer, CPU zone, last error, and a *Run diagnostics* report (raw shell output, copy/share).
- **Battery temp**: `ACTION_BATTERY_CHANGED` / `EXTRA_TEMPERATURE`.
- **Thermal unlock** (in the app only): `cmd thermalservice override-status 0`, `cmd power set-fixed-performance-mode-enabled true`, `cmd game mode performance <pkg>`. Automatically restored when turned off, when the service stops, or when the battery reaches 45 °C. Kernel-level throttling needs root and is not touched.

Build: GitHub Actions (`.github/workflows/build.yml`) produces the APK as an artifact.
