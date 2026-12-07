# Mate master upgrade plan

Baseline source is `d371701` on `main`, clean before the audit. Package `dev.mate.assistant` uses Kotlin 1.9.22, Gradle 8.5, AGP 8.2.1, Compose, min SDK 26 and compile/target SDK 34. Gradle runs with Android Studio JBR and uses JVM target 17.

| Phase | Deliverable and acceptance gate |
| --- | --- |
| 0 | Audit source, compare historical results, rebuild and establish rollback point |
| 1 | Carry execution evidence from tools through workflows, history, missions and responses |
| 2 | Persist workflow identity, approvals and external dispatch attempts, then test crash recovery and concurrency |
| 3 | Classify background capabilities and implement execution modes, expiry and alarm recovery |
| 4 | Harden outbound transport and encrypted credential storage before Gemini traffic |
| 5 | Improve Quiet Guard identity checks, independent controls and outcome reporting |
| 6 | Test offline interpretation and distinguish actual inference from provider availability |
| 7 | Implement local-first Gemini routing, strict proposals, minimization and safe fallback |
| 8 | Add Gemini settings, consent, connection test and measured usage |
| 9 | Improve listening, clarification and speech lifecycle in both input paths |
| 10 | Unify history and add safe mission editing and data controls |
| 11 | Bound backup parsing and make restore previewable and transactional |
| 12 | Attribute build size, optimize verified bottlenecks and align release metadata |
| 13 | Run device-independent regression suite and record signed APK metadata |
| 14 | Stop for explicit C51 connection and installation authorization |
| 15 | Verify device and signer, upgrade in place, configure key in Mate |
| 16 | Run authorized real-device scenarios and measure performance |
| 17 | Fix device findings and verify the release candidate |

Engineering policy for shared execution changes is deep planning, dependency-level inspection, full affected-suite verification, and no delegation. Room migrations must remain additive or explicitly preserve data. Production or device operations require their own checkpoint.

## Rollback

- Use `d371701` as the source reference. Inspect upgrade changes through `git diff` and recover baseline files into a separate checkout when needed. Preserve user edits and ignored SDK, voice assets and signing files.
- Preserve existing package identity and signing continuity. Before a device upgrade, verify signing compatibility and the database migration path. Keep the current installation and its data intact. An older APK may be unable to read a newer database, so reverting code and installing an older APK are different recovery operations.
- The Phase 0 debug APK hash is recorded in the progress log. The build output path will be reused by subsequent builds. Release candidate retention and device rollback planning belong to the installation checkpoint.
