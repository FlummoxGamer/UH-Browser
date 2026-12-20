---
name: tab-memory-battery-lifecycle
description: Multi-tab content-process memory budgeting, modern onTrimMemory handling, safe tab freeze/discard/restore, StateFlow conflation safety, and named Job lifecycle rules. Load when tuning tab sleep, memory cleanup, background services, or resume recovery.
---

# Multi-Tab Memory, Process & Battery Lifecycle

> **Sources**: Android `ComponentCallbacks2.onTrimMemory` docs, GeckoView session lifecycle docs, and `maxrave-dev/kotlin-footguns` (`state-and-background-footguns`).

## 1. Safe Tab Sleep, Freeze & Recovery
- **Never force-reload healthy live tabs on foreground resume**: Returning from another app or Settings must keep the selected tab's live session untouched. Queue recovery *only* when `engineSession == null` or the renderer actually crashed (`onCrash`/`onKill`).
- **Protect active, pinned, and playing media tabs**: Never sleep or suspend the selected tab, pinned tabs, tabs in PiP, or tabs with active audio/video playback or ongoing downloads.
- **Reclaim memory LRU under real pressure**: On low-RAM trim callbacks, evict/sleep the *oldest unused background tabs* first (ordered by `lastAccessed`), keeping a small recent warm window intact so fast tab switching never triggers needless reloads.
- **Modern `onTrimMemory` API guards**: Avoid deprecated trim constants on newer SDKs without guarded compatibility checks (`TRIM_MEMORY_BACKGROUND` / `TRIM_MEMORY_UI_HIDDEN` / `TRIM_MEMORY_RUNNING_CRITICAL` semantics vary on Android 14+).

## 2. Reactive State & Background Work Discipline
- **Respect `StateFlow` conflation** (`stateflow-conflation-inverts-state`): A conflating `MutableStateFlow` keeps only the latest slot—never emit rapid paired transitions expecting collectors to see intermediate values. Model one-shot events with `SharedFlow`/channels or explicit state objects.
- **Named `Job` cancel-before-relaunch** (`named-job-lifecycle-discipline`): Keep one `private var xJob: Job? = null` per async concern and cancel it before relaunching so rapid tab switches or resumes never race stale results into the UI.
- **Expose read-only `asStateFlow()`** and derive pure boolean flags (`derive-the-flag-dont-store-and-correct-it`) instead of storing duplicate booleans that drift out of sync.
- **Zero idle background polling**: Stop progress timers, `MutationObserver` loops, and service polling immediately when playback pauses or tabs background.

## 3. Battery & Foreground Service Hygiene
- **Keep foreground services strictly justified**: Detach/stop foreground priority as soon as playback is paused *and* not in PiP; keep ongoing notification/service alive only while actively playing or rendering PiP.
- **Release bitmaps, caches & listeners cleanly** on `onDestroy` / `onTrimMemory`; never retain `Activity` contexts in singletons.

## 4. Anti-Downgrade & Parity Checklist
- [ ] Confirm switching away briefly (e.g., to Settings or another app) never reloads a healthy active tab.
- [ ] Confirm pinned tabs, playing media tabs, and PiP tabs are strictly excluded from automatic sleep.
- [ ] Confirm rapid tab switching cancels superseded async work and never flashes stale tab state.
- [ ] Confirm idle paused pages run zero unconditional timers or wakelocks.
- [ ] Confirm low-RAM recovery releases oldest unused background tabs cleanly and restores state on revisit.
