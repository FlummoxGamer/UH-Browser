---
name: browser-benchmarks-budgets
description: Browser startup latency budgets (cold/warm/hot), Macrobenchmark, Baseline Profiles, Perfetto tracing, JankStats frame-pacing, and release-like measurement discipline. Load when auditing startup speed, scrolling jank, frame drops, or memory/battery regressions.
---

# Browser Benchmarks, Startup & Frame-Pacing Budgets

> **Sources**: Android Performance / Macrobenchmark / Baseline Profiles / JankStats docs and `krutikJain/android-agent-skills` (`android-performance-observability`).

## 1. Classify Before Optimizing
- Separate bottlenecks clearly by symptom and evidence source before changing code:
  1. **Startup** (cold/warm/hot launch, eager init blocking first draw, runtime/extension warmup).
  2. **Rendering & frame pacing** (dropped frames, Compose recomposition churn, `SurfaceView` handoff flicker, WebRender compositor stalls).
  3. **I/O & memory** (main-thread disk/SharedPreferences/APK hashing, allocations, GC pauses, background tab wakeups).
  4. **Field reliability** (ANRs, renderer kills, network stalls/buffering).
- Change **one** variable at a time and verify against a stable baseline—never stack speculative micro-optimizations blindly.

## 2. Core Browser Startup & Runtime Budgets
- **Zero blocking I/O before Frame 1**: Keep base-APK SHA-256 hashing, network update checks, release-history parsing, and full extension sync strictly async after first frame draw.
- **Lazy non-critical injection**: Keep only Frame-0 shields/dark boot at `document_start`; defer reader, translation, media PiP, and element picker to `document_idle` and load heavy DevTools scripts strictly on demand.
- **Stable Compose hot paths**: Avoid allocating lists/lambdas/regexes on every frame inside toolbars, video progress scrubbers, or scroll overlays; derive animated offsets via `Modifier.offset { ... }` lambdas so scroll/drag ticks skip recomposition.
- **Keep `SurfaceView` & PiP transitions jitter-free**: Snap near-standard aspect ratios cleanly and batch layout updates so PiP resize animations never oscillate frame-by-frame.

## 3. Release-Like Measurement & Verification
- Treat debug-build intuition skeptically—rely on release/profileable builds, Macrobenchmark, Baseline Profiles, `JankStats`, and Perfetto traces whenever verifying real user-facing speed.
- Tie every optimization to concrete user metrics: time-to-first-frame, tab-switch latency, 90/120Hz frame pacing, buffering/start-to-play latency, RSS memory, and ANR/crash rate.

## 4. Anti-Downgrade & Parity Checklist
- [ ] Confirm zero synchronous disk/hash/network calls run on the main thread during cold launch or sheet presentation.
- [ ] Confirm scroll/scrub/drag animations stay in the draw/layout phase (`offset {}` / `graphicsLayer {}`) rather than recomposing full trees.
- [ ] Confirm one bottleneck is isolated and verified per optimization step with clear before/after reasoning.
- [ ] Confirm heavy optional features stay lazily initialized until first user use.
- [ ] Confirm privacy, adblocking, and correctness checks remain intact after every performance tuning change.
