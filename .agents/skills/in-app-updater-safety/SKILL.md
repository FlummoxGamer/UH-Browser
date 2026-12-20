---
name: in-app-updater-safety
description: Background launch update detection, cached-manifest fast UI, Smart Delta eligibility, SHA-256 and signing verification, atomic PackageInstaller staging, and update UI/notification hygiene. Load when modifying the updater, System Update screen, or update bottom sheets.
---

# In-App Updater, Delta Patching & Install Safety

> **Sources**: Android `PackageInstaller.Session` docs and `krutikJain/android-agent-skills` (`android-ci-cd-release-playstore`).

## 1. Reliable Global Launch Detection (Independent of Settings)
- **Trigger checks from app startup & foreground host (`HomeActivity` / `Application`), never only when visiting System Update**: A user staying on Home or browsing tabs must immediately see the update bottom sheet and indicators when a newer build exists.
- **Guard against premature suppression**:
  - Verify `launchUpdateChecked` / `launchSheetPromptedCode` are not permanently latched if the first check ran offline, failed, or hit a transient race before network/core warmup completed.
  - Ensure `onResume`/reconnect retry cleanly re-checks and surfaces the sheet without needing a manual Settings visit.
  - Verify **all gating conditions** at the overlay host (`showLaunchSheet && manifest != null && !showComposeSplash && !isInPipMode && !isHtml5VideoFullscreen`) so a stale state flag never silently hides the sheet.
- **Fast-paint then enrich**: Publish a cached or freshly fetched raw manifest immediately so the launch sheet renders instantaneously, then compute expensive Smart Delta base-APK SHA-256 verification and release-history enrichment asynchronously.

## 2. Channel, Version & Integrity Guarantees
- **Channel alignment**: Dev builds must align to the Dev update channel unless the user *explicitly* selected Stable in Settings; never cross-contaminate skipped versions across channels (`(versionCode, channel)` tuple).
- **Zero unverified installs**: Always verify ZIP structure, expected SHA-256 digest (when provided), and signing-certificate match against the installed package before moving to `ReadyToInstall` or committing a `PackageInstaller.Session`.
- **Safe `PackageInstaller` lifecycle**: Stage into a session, handle `STATUS_PENDING_USER_ACTION` properly via foreground activity guard, persist staged session IDs, handle upgrade cleanup (`cleanStaleApkAfterUpgrade`), and keep notification permission prompts (`POST_NOTIFICATIONS` API 33+) contextual.

## 3. Update UI, Iconography & Notification Sync
- Use distinct, cohesive custom Compose icons across all updater states (check, available, downloading, paused, Smart Delta patching, verifying, ready-to-install, up-to-date, error, channel switch) from the merged `UhIconId` registry.
- Keep `UpdateAvailableBottomSheet` non-dismissible during critical stages (`Patching`, `Verifying`, `Installing`).
- Sync badge indicators across Home menu, Settings row, System Update card, and notifications from one `UpdateRepository` source of truth.

## 4. Anti-Downgrade & Parity Checklist
- [ ] Confirm cold launch on Home detects and displays the update bottom sheet without opening Settings.
- [ ] Confirm offline launch → reconnect triggers the one-shot retry and surfaces the sheet cleanly.
- [ ] Confirm Smart Delta hashing runs off the main thread and never delays showing the update sheet.
- [ ] Confirm SHA-256 + signature verification gates every install, and stale APKs are cleaned after upgrade.
- [ ] Confirm every updater icon, badge, and status pill matches its exact semantic state.
