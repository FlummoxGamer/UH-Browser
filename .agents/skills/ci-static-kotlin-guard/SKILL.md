---
name: ci-static-kotlin-guard
description: Zero-local-APK CI parity and strict static Kotlin/Compose/JS/XML verification matching GitHub Actions Gradle builds. Load before finishing any Kotlin, Compose, JavaScript, or manifest change when native APK packaging is skipped.
---

# Strict CI Parity & Static Kotlin Verification

> **Sources**: `maxrave-dev/kotlin-footguns` (`footgun-scan`), `krutikJain/android-agent-skills` (`android-ci-cd-release-playstore`), and Kotlin 2.x K2 compiler safety rules.

## 1. Compile with `compile_applet`; Never Manual `./gradlew` or Local APKs
- Always verify Kotlin compilation using the built-in **`compile_applet`** tool before finishing any code batch.
- Never run manual `./gradlew` via `run_command` in the AI Studio sandbox (`isAiStudioAndroid = true` omits `dev`/`stable` flavors so `:app:compileDevDebugKotlin` fails, and cold CLI Gradle runs hit ~15-minute `RPC::DEADLINE_EXCEEDED` timeouts). Never run `:app:assemble*` or `:app:bundle*` locally — leave APK/AAB packaging to GitHub Actions CI.

## 2. Kotlin K2 & Footgun Detector Sweep
- **Shadowing & qualifier collisions**: Never write fully qualified references like `app.harvester.companion.Foo` inside a scope that declares a local `val app = ...` — import symbols at top level instead.
- **Expression-form LUB traps**: Never put a `while`/`for` loop inside `return try { ... } catch { ... }` or `return if/when` — loops evaluate to `Unit`, producing `LUB(Unit, T) = Any`.
- **Triple-quoted raw string `$` interpolation**: `\` does NOT escape `$` inside `"""..."""` (`"""\$Number"""` interpolates `kotlin.Number`). Always use `\${'$'}Identifier` or a normal escaped string `"\\\$Identifier"`.
- **Unbounded retry / hot loops**: Never write `while (true)`/`while (isActive)` reconnect/polling loops without `delay(...)` or backoff; avoid `.retry()` with no bound.
- **SQL & Room safety**: Avoid `NOT IN (SELECT ...)` without `NOT NULL`, unescaped `LIKE '%$var%'`, and string-interpolated `execSQL(...)`.
- **Coroutines & jobs**: Cancel any stored `var xJob: Job?` before relaunching; never use `runBlocking` on UI/main threads; always rethrow `CancellationException` inside `suspend` catches.
- **Exact signatures, external types & nullability**: Grep callers/overrides across `app/src/main/java/` AND audit every external SDK/library property and method used in changed lines (`DownloadState.fileName`, `DownloadState.contentType`, `Intent.action`, `Response.body`, `DisplayCutout`, third-party extractors). Watch out for `String?.equals(...)`, which accepts a nullable receiver and fools reviewers into calling non-null `.endsWith()`, `.startsWith()`, `.contains()`, `.trim()`, or `.substring()` on the next expression without `?.` or `.orEmpty()`.
- **Anti-compaction full-diff re-audit**: When `kotlinc` is absent in the sandbox, NEVER rely on a compaction summary for earlier waves. Inspect EVERY changed file from all waves directly for receiver nullability, unresolved imports, Compose parameter names, and runtime protocol routing before claiming CI readiness.

## 3. Compose, Manifest & Non-Kotlin Checks
- **Compose scope checks**: Verify `.clip(shape)` precedes `.clickable()`, `pointerInput(Unit)` does not capture stale changing lambdas/state, `WindowInsets(0)` is only used when a parent actually consumed insets, and `DropdownMenu` children use `fillMaxWidth()` (never `fillMaxSize()`).
- **API-level guards**: Guard every Android API 27–36 call for `minSdk = 26`.
- **Non-Kotlin verification**: Run `node --check` on every modified `.js` file and parse every modified `.xml` file with `xml.etree.ElementTree`.
- **R8 & release hygiene**: Verify reflection-invoked methods/classes remain protected in `proguard-rules.pro`.

## 4. Anti-Downgrade & Parity Checklist
- [ ] Confirm zero build artifacts exist inside the repository root or `app/`.
- [ ] Confirm zero local `val` names shadow package prefixes on qualified expressions.
- [ ] Confirm every referenced import, `UhIconId`, `SettingsPrefs` key, and `R.*` resource exists.
- [ ] Confirm zero non-safe calls on nullable internal or external (`DownloadState.*`, `Intent.*`, `Response.body`, `FFmpegSession.*`) receivers across ALL waves (not just the last wave).
- [ ] Confirm every modified `.js` passes `node --check` and every `.xml` parses cleanly.
- [ ] Confirm `versionCode`/`versionName` and release notes are updated consistently when shipping a batch (never bump on fix-only turns unless requested).
