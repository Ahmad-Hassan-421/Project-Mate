# Mate Agent 2.1.x review: errors, gaps, issues and improvements

Scope: static review of `:app`, `:engine:commands` and `:engine:tools`, plus the existing JVM test suites, Android lint (`lintDebug`) and a parser robustness probe (3,000 random and adversarial inputs, 500-step and-chains, 5,000-character inputs; no crash and no regex blow-up was found).

Baseline before changes: `:engine:commands:test`, `:engine:tools:test` and `:app:testDebugUnitTest` pass; `:app:lintDebug` reports 0 errors and 41 warnings.

Status column: **Fixed** = changed in this pass. **Deferred** = recorded, intentionally not changed (reason given).

## A. Errors and bugs

| ID | Area | Finding | Status |
|----|------|---------|--------|
| E1 | `MateApp.onCreate` | The start-up recovery coroutine runs ~10 steps in one `launch` with no exception handler. Any thrown exception (corrupt backup alias row, DB error) is uncaught on `Dispatchers.IO` and crashes the process on every launch (crash loop), and later recovery steps never run. | Fixed: each step is isolated and logged. |
| E2 | Do Not Disturb / Focus | `dndRestoreUntilMs` and `dndPriorFilter` are written by "Do Not Disturb until …" and "start focus mode" but never read anywhere. DND is never turned back off. | Fixed: `DndRestorer` restores on a precise alarm, on app start, on the 15-minute sweep and on unlock. |
| E3 | DND | Turning DND on a second time overwrites the saved prior filter with the already-DND value, so a restore could never return to the user's real setting. | Fixed: the prior filter is kept while a restore is pending. |
| E4 | Screenshots | `captureScreenshotApi30` calls `cont.cancel(...)` on failure. That cancels the calling coroutine (the whole command) instead of returning an error reply, and `takeAndSaveScreenshot` never reports the failure. A null output stream also leaves an empty MediaStore row. | Fixed: failures resume with an exception, are caught, return a reply, and orphan rows are removed. |
| E5 | Manifest | `READ_MEDIA_IMAGES` / `READ_EXTERNAL_STORAGE` are checked by `find_photos` and `delete_screenshots` but not declared, so the permission can never be granted and those commands always fail. | Fixed: both declared (`READ_EXTERNAL_STORAGE` capped at API 32). |
| E6 | Quiet Hours / nudge cap | `MissionManager.budget` is a `by lazy` built once from preferences. Changing quiet hours or the hourly nudge cap in Settings has no effect until the process is killed. | Fixed: `AttentionBudgetManager.configure()` is applied before each use; queued digests and counters are kept. |
| E7 | Voice service | `BroVoiceService.onDestroy` calls `serviceJob.complete()` rather than `cancel()`, so child coroutines (timers, sleep callbacks) outlive the service. | Fixed. |
| E8 | Briefings | Morning/evening briefing de-duplication is an in-memory date. Every process restart between 07:00-09:59 or 20:00-21:59 creates another briefing. | Fixed: de-duplication also checks the database. |
| E9 | `clear_bg_apps` | `getInstalledApplications(0)` only returns apps declared in `<queries>` on Android 11+, so the cleanup touches almost nothing while reporting a count. | Fixed: enumerates launcher apps, which the manifest already declares. |
| E10 | `scripts/test-offline.ps1` | The script is corrupted: several stale copies of its tail are appended after the `finally` block, there are unterminated strings, and it targets UI labels (`Ask Mate`, `Chats`, `Activity`) that no longer exist. It cannot be parsed. | Fixed: rewritten against the current Pulse UI (still needs an on-device run). |
| E12 | Manifest | `ReminderReceiver` declares `USER_PRESENT`, which Android 8+ never delivers to manifest receivers. Unlock handling already happens through the dynamic receivers. | Fixed: dead declaration removed. |
| E11 | Lint `InlinedApi` | `Settings.ACTION_NOTIFICATION_ASSISTANT_SETTINGS` is API 29 but `minSdk` is 26. | Fixed: version guard. |

## B. Security and privacy issues

| ID | Finding | Status |
|----|---------|--------|
| S1 | `PhoneCallReceiver` is exported with no sender permission, so any app can broadcast a fake `PHONE_STATE` RINGING intent and trigger Quiet Guard side effects (vibration suppression, activity records) for a banned number. | Fixed: guarded with `android:permission="android.permission.READ_PHONE_STATE"`, which the real telephony broadcast satisfies. |
| S2 | `MateBootReceiver` is exported. It only needs system broadcasts, so any app could fire recovery (resume chains and DAGs) on demand. | Fixed: `exported="false"`. |
| S3 | Dynamic receivers for `USER_PRESENT`, `SCREEN_ON` and `BATTERY_CHANGED` are registered `RECEIVER_EXPORTED`. | Fixed: `RECEIVER_NOT_EXPORTED` (system broadcasts are still delivered). |
| S4 | Approval and reminder notifications show message text, recipient and mission details on the lock screen, even with Privacy Mode on (other notifications already honour Privacy Mode). | Fixed: Privacy Mode shows generic text, and all of these notifications use private lock-screen visibility with a redacted public version. |
| S5 | `ApiKeyVault.read` permanently overwrites a stored key with `UNAVAILABLE` on any decrypt exception, including transient Keystore errors. | Deferred: fail-closed behaviour is deliberate and covered by `ApiKeyVaultTest`; changing it needs a device Keystore test matrix. |

## C. Gaps

| ID | Finding | Status |
|----|---------|--------|
| G1 | No CI: nothing runs the engine tests, app unit tests or lint on push or pull request. | Fixed: `.github/workflows/ci.yml`. |
| G2 | Welcome screen hard-codes "DOT v2.0" while the app is 2.1.0. | Fixed: uses `BuildConfig.VERSION_NAME`. |
| G3 | README and the changelog describe Room schema v8; `MateTasksStore` is at v9 (migration 8→9 added with the command pack). | Fixed: README corrected, changelog entry added. |
| G4 | No regression tests for budget re-configuration or DND restore decisions. | Fixed: tests added (`AttentionBudgetManagerTest`, `DndRestorePolicyTest`). |
| G5 | Build output hygiene: the working tree holds ~200 `*.log` files, 23 APKs and a tarball in the repo root. They are git-ignored, so not published. | Deferred: local clutter only, no repo impact. |
| G6 | `targetSdk = 34`; Google Play requires 35+ for new submissions (already noted in `BUILD_AND_RUN.md`). | Deferred: raising it changes foreground-service, exact-alarm and edge-to-edge behaviour and needs a device test pass. |
| G7 | Dependency versions are behind (Compose Material3 1.2.0, Room 2.6.1, Activity 1.8.2, lifecycle 2.7.0); `kapt` could move to KSP. | Deferred: needs a coordinated Compose/Kotlin upgrade and device regression. |
| G8 | Remaining lint warnings: hard-coded strings in overlay views (`SetTextI18n`), missing monochrome launcher icon, `DrawAllocation` in `NumberedActionOverlay`. | Deferred: cosmetic, no behaviour impact. |

## D. Improvements made

| ID | Improvement |
|----|-------------|
| I1 | Reminder and approval notifications: Privacy Mode aware text plus lock-screen redaction (see S4). |
| I2 | DND/Focus now self-restores, including after reboot and process death (alarm re-armed from `BootRecoveryCoordinator`). |
| I3 | CI workflow with Gradle caching, engine and app unit tests, and lint report upload. |
| I4 | Start-up recovery is fault tolerant and logs which step failed. |
| I5 | `docs/REVIEW_FINDINGS_2026-12.md` (this file) gives a durable record of the review. |
