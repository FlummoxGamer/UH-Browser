---
name: touch-arbitration-overlays
description: Multi-layer touch arbitration and overlay-safe gesture routing across Activity dispatchTouchEvent, Compose sheets/menus/dialogs, floating toolbars, fullscreen players, and webpage DOM modals. Load when implementing or fixing swipe, pinch, drag, or tap gestures.
---

# Touch Arbitration & Overlay-Safe Input Routing

> **Sources**: Android `ViewParent.requestDisallowInterceptTouchEvent` & input dispatch docs, and `maxrave-dev/kotlin-footguns` (`fullscreen-video-gesture-overlay`).

## 1. Strict Overlay Priority Rule (Never Leak Gestures Through UI)
- **Before claiming ANY touch in `Activity.dispatchTouchEvent(...)`**, check whether an overlay is active and owns the pointer:
  1. **Compose overlays**: `ModalBottomSheet`, `DropdownMenu`, `Dialog`, subtitle/track sheets, update sheets, search/edit bar, or expanded quick strips MUST set an active overlay flag/counter (e.g., via `DisposableEffect` or hoisted state) that immediately suspends underlying brightness/volume/seek/pinch gestures!
  2. **Touch Lock shield**: When locked, only the unlock pill receives taps; all other events are consumed.
  3. **Webpage DOM overlays**: When the user touches inside a scrollable website popup, dialog, settings panel, comment drawer, quality menu, or playlist sheet over a fullscreen player (`[role="dialog"]`, `[aria-modal="true"]`, scrollable `overflow: auto/scroll` ancestor, or known player menu containers), the content script must report `overlayTouchActive = true` on `pointerdown` so vertical scrolling inside the sheet NEVER triggers volume or brightness gestures!

## 2. Fullscreen Gesture Layer Architecture
- **Three-layer stack**: Surface underneath → gesture zones in the middle (consuming nothing when hidden/blocked) → interactive chrome on top claiming its own taps.
- **Keep `onTap` + `onDoubleTap` paired symmetrically** on every zone so neither side swallows single taps.
- **Auto-hide timers keyed on all postponement states**: Use `LaunchedEffect(chromeVisible, isDragging, isMenuOpen, isSheetOpen)` so dragging a slider or opening a sheet pauses the countdown cleanly and restarts a full window afterward.
- **Use `ACTION_CANCEL` cleanly once** when a gesture handler takes ownership mid-move so underlying webpage buttons never stay stuck in a pressed state, and reset *every* tracking flag on `ACTION_UP`, `ACTION_CANCEL`, and `onFullscreenExited()`.

## 3. Nested Drag & Scroll Etiquette
- Use explicit touch slop + axis dominance ratio (e.g., `abs(dy) > abs(dx) * 1.5f` for vertical brightness/volume vs. horizontal seek) and ignore gestures starting inside top/bottom system bar or player scrub-bar bands.
- Never attach capture-phase `touchmove` listeners in content scripts (keeps 120Hz APZ scrolling fast); rely on lightweight `pointerdown` hit classification with O(1) cache checks and passive `scroll` tracking.
- Always pair manual `PressInteraction.Press` emissions with the exact same instance's `Release`/`Cancel` in a coroutine scope.

## 4. Anti-Downgrade & Parity Checklist
- [ ] Confirm scrolling inside ANY Compose sheet, menu, dialog, or expanded strip never triggers brightness/volume/seek.
- [ ] Confirm scrolling inside ANY webpage popup/menu/comment drawer over fullscreen video never triggers brightness/volume/seek.
- [ ] Confirm tapping or dragging sliders/seekbars pauses auto-hide timers and does not jump back mid-drag.
- [ ] Confirm every gesture flag resets cleanly on `ACTION_UP`, `ACTION_CANCEL`, fullscreen exit, and PiP entry.
- [ ] Confirm zero capture-phase `touchmove` listeners are added to content scripts.
