---
name: compose-vector-icons-ui
description: Design and engineering standards for custom Compose vector iconography inside unified registries, 20x20 live-area fitting, monochrome tokens, chips, and smooth motion transitions. Load when creating or auditing icons, update sheets, toolbars, or player UI.
---

# Custom Compose Vector Iconography & Motion Craft

> **Sources**: `maxrave-dev/kotlin-footguns` (`compose-visuals-footguns`, `fit-icon-glyphs-to-the-live-area`, `slide-transition-defaults-to-half-a-height`, `transparent-chip-selection-signals`, `crossfade-container-sizes-to-the-visible-child`).

## 1. Unified Vector Icon Registry Discipline
- **Keep all vector icons in merged registry files** (`UhIconId` + `UhIconSpecsPart1/2.kt` + `UhSystemIconHelper` for notifications/PiP) — never spawn standalone XML drawable files or one-icon-per-file clutter.
- **Fit glyphs to the centered 20×20 live area on a 24×24 grid** (2dp padding on each side):
  - Never judge glyphs by a bounding *circle* (a single protruding stroke shrinks the whole icon excessively). Use axis-aligned square extent.
  - Never scale intentionally tiny glyphs (overflow dots, small chevrons) *up* to fill the 20×20 box.
- **Match icon meaning strictly to the action**: Audit every screen, bottom sheet, and notification icon—never reuse generic reload/download/chevron placeholders when an action deserves a distinct, unmistakable silhouette (e.g., update check vs. auto-download vs. smart delta patch vs. verified install vs. release channel).
- **Avoid clipping corners inside small round `IconButton`s**: A 24dp circular clip radius is `12dp`, while a 20×20 square corner sits at `14.1dp`—give compact icon buttons breathing room or unclipped inner boxes.

## 2. Surfaces, Chips, Crossfades & Motion
- **Clip before clickable**: Always apply `.clip(shape)` *before* `.clickable(...)` so touch ripples match rounded corners accurately.
- **Transparent & monochrome chips**: Zero resting elevation does not prevent pressed shadow halos under translucent chips—remove conflicting borders when solid fills activate, pair every role color with its proper `on*` token, and never insert selection-only leading icons that shift row width under the user's finger.
- **Crossfade & `AnimatedContent` sizing**: Crossfades align to TopStart and size to the largest active child—box swapping states inside a shared alignment/frame so thin bars never snap or jump during transitions.
- **Vertical slide transitions**: Compose defaults `slideInVertically` / `slideOutVertically` to *half* the element's height, making bars pop halfway in. Pass full height (`{ it }` / `{ -it }`), pair shorter fades with longer slides, and make exits slightly quicker than enters.

## 3. Anti-Downgrade & Parity Checklist
- [ ] Confirm all new icons live in the merged registry (`UhIconId` + `UhIconSpecsPart1/2.kt`) with zero file spam.
- [ ] Confirm every glyph sits cleanly inside its 24×24 grid (`20×20` live area) with consistent stroke weight.
- [ ] Confirm every System Update, sheet, and player icon matches its semantic action with zero stub placeholders.
- [ ] Confirm dark/AMOLED/light monochrome contrast holds and zero pressed-ripple clipping or chip reflow occurs.
- [ ] Confirm state transitions slide/crossfade smoothly without jumping heights or dead touch windows.
