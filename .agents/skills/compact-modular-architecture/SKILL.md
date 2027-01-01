---
name: compact-modular-architecture
description: Enforces clean, token-efficient modular Kotlin/Compose architecture with strict file-count discipline so features stay well-structured without spamming tiny files or creating god files. Load before creating new files, adding features, or refactoring packages.
---

# Compact Modular Architecture & File-Budget Discipline

This repository stays well under workspace file limits while remaining modular, readable, and token-efficient. Every new feature or refactor must follow these rules strictly.

## 1. Cohesion-First 1–3 Files Per Feature Rule
- Prioritize **repo file-count longevity** (stay comfortably below the 1,000-file AI workspace limit) over arbitrary small-line caps.
- **Never spam tiny single-class files** (e.g., separate 20–150 line files for `Action`, `State`, `Models`, `Dialog`, `Helper`, `Mapper`).
- Organize each feature into **1 to 3 cohesive same-package files**:
  1. `FeatureModelsAndStore.kt` — data models, sealed actions, state, reducer/prefs/Room DAO.
  2. `FeatureController.kt` — business logic, engine/bridge/network coordination, background IO.
  3. `FeatureUi.kt` — Compose screen, rows, and dialogs (split `FeatureDialogs.kt` only if UI exceeds ~1,200–1,400 lines or mixes separate screens).
- **Anti-fragmentation gate**: Before creating any new `.kt` file, check if a closely related sibling in the **same package** can hold a new clearly delimited `// --- Section: ... ---` block instead. A well-structured **600–1,200+ line** cohesive file is preferred over creating extra files.
- **Clean boundaries**: Split a file only when it begins mixing genuinely unrelated domains or grows unwieldy (~1,400–1,500+ lines).

## 2. Token-Efficient Section Headers
Whenever a file holds more than one top-level component, separate sections with standardized single-line markers:
```kotlin
// --- Section: FeatureState ---
...
// --- Section: FeatureReducer ---
```
Future sessions can `grep -n "// --- Section:"` and read only the exact ~80-line window they need instead of burning tokens reading entire files.

## 3. Safe Same-Package Consolidation Checklist
When merging sibling files in the same package:
1. Verify identical `package` declarations and zero `FileNameKt` Java/reflection references.
2. Check for **import simple-name collisions** (e.g., `android.graphics.Color` vs `androidx.compose.ui.graphics.Color`) and **import-vs-local-type shadowing** (e.g., an imported library class sharing a name with a local class in the same package).
3. Check for colliding top-level `private` declarations (`private const val TAG`, `private fun helper()`).
4. Merge and sort imports cleanly; preserve any `@file:` annotations at line 1.
5. Verify balanced `{}` and `()`, zero duplicate imports, and exact Manifest/NavGraph class names.

## 4. Compose Icon & XML Resource Discipline
- **Compose-only vector icons**: Never add a new single-icon XML file in `res/drawable/` for Compose UI. Add the icon ID to `UhIconId` in `theme/UhIcons.kt`, add its `<path>` data to `UhIconSpecsPart1.kt` or `UhIconSpecsPart2.kt`, and render with `uhIconPainter(id = UhIconId.YOUR_ICON)`.
- **Keep XML drawables strictly for Android system APIs**: Launcher icons, splash screen, `NotificationCompat` small/action icons, PiP `Icon.createWithResource`, and XML themes.
- **Zero legacy XML layouts**: `res/layout/fragment_browser.xml` (GeckoView surface host) is the only layout XML. Build all screens, sheets, and dialogs in Jetpack Compose.
