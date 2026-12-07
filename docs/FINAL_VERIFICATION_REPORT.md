# Final verification report

## Candidate

| Field | Value |
| --- | --- |
| Version and build | 2.1.0 (32), signed debug APK |
| Application ID | `dev.mate.assistant` |
| Android SDK | Min 26, compile and target 34 |
| Room schema | `MateTasksStore` v8 |
| Distribution | Local APK for the C51 |
| App APK | `A:\Projects\Mate Agent\app\build\outputs\apk\debug\app-debug.apk` |
| Size | 181,124,179 bytes (172.73 MiB) |
| App APK SHA-256 | `d50aef77a31aa45011a601f57b5fbd66d038dcd3fdb2dbfe9c099e73fc58b4dd` |
| Debug signer SHA-256 | `d2dc29853f3cc5ce5ed1456e613da764baf20a408d5148c913ea48d784bce285` |
| Android test APK | `A:\Projects\Mate Agent\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk` |
| Android test APK SHA-256 | `9922edf17c21af08158abb592c9617dcf582c385c9151d259e6a12ea474b548e` |
| Build and install procedure | [Build guide](../BUILD_AND_RUN.md) |

Phases 0–12 covered the audit, execution evidence, durable workflows, scheduling, network hardening, Quiet Guard, offline interpretation, Gemini Brain and its settings, voice, history and data management, Brain Backup, and release preparation. Phase evidence and scope are recorded in the [progress log](UPGRADE_PROGRESS.md) and [issue matrix](ISSUE_RESOLUTION_MATRIX.md).

## Phase 13 offline results

- The three JVM suites reran and passed **144 tests** with zero failures, errors or skips. The totals were 62 command, 72 tool and 10 app tests.
- Gradle compiled the app and Android test source and assembled both APKs using the cached dependencies. The test APK uses AndroidJUnitRunner for the JUnit 3 and JUnit 4 fixtures. [AndroidJUnitRunner reference](https://developer.android.com/reference/androidx/test/runner/AndroidJUnitRunner)
- Android lint reported zero errors and 39 warnings. `git diff --check`, both package signatures, both APK alignments and the app APK ZIP integrity passed.

VERDICT: PASS for device-independent verification.

## Mandatory automated categories

| # | Category | Device-independent evidence |
| --- | --- | --- |
| 1 | Execution-state correctness | DAG tests distinguish unresolved, scheduled, dispatched, verified and mixed outcomes |
| 2 | Durable duplicate prevention | SQLite dispatch uniqueness and parallel claims, DAG concurrent submission |
| 3 | Workflow identity | Saved workflow binding and scoped claims, ordered Gemini dependencies and locally assigned IDs |
| 4 | Atomic approvals | SQLite approval claim race, stale and expired approval tests, scoped trust policy |
| 5 | Workflow recovery | DAG restart and unlock fixtures, dispatch before/during/after persistence cases |
| 6 | Scheduling expiry | Expiry precedence and denial of expired approval |
| 7 | Foreground and background capabilities | Registered tool requirements, quiet local prefixes, unlock and permission gates |
| 8 | Ambiguous contacts | Exact or uniquely verified contacts, duplicate names and similar numbers |
| 9 | Quiet Guard outcomes | Identity and restoration policy fixtures, dispatched vs verified tool evidence. Actual call outcomes require C51 tests |
| 10 | Network allowlist | Exact origin, scheme, port and address policy tests |
| 11 | DNS rebinding and redirects | Bound loopback production-transport fixtures and rejection of redirects |
| 12 | Response sizes | Oversize responses rejected by production transport fixture |
| 13 | Credential encryption failure | Failed sealing, read/write failure and legacy plaintext removal JVM fixtures |
| 14 | Privacy Mode and Offline Mode | Zero outbound attempts when blocked, revocation checks and cancellation during a request |
| 15 | Gemini response validation | Strict JSON proposal and structured connection-check fixtures |
| 16 | Unsupported Gemini models | Configured model validation and eligible fallback fixtures |
| 17 | Invalid API responses | Malformed plans, unsuccessful provider responses and invalid structured payloads |
| 18 | Gemini fallback | Eligible fallback, skipped authentication retries and request limits |
| 19 | Literal message content | Exact `helo` text, punctuation and repeated spaces preserved locally |
| 20 | Multilingual interpretation | 14 original development cases, 20 added development cases, 55 unchanged held-out cases |
| 21 | Phrase learning | Guarded local learning and deterministic reuse tests |
| 22 | Prompt injection resistance | Strict proposal schema, blocked instructions and command payload minimization |
| 23 | Unauthorized command rejection | Unsupported proposals, stale consent, risk gates and required user confirmation |
| 24 | Backup corruption | Wrong passphrase, tamper, unsupported envelope, bounded JSON and invalid row fixtures |
| 25 | Existing features | Entire command, tools and app JVM suites, Room v1→v8 migration fixtures and prior held-out dataset |

## Gemini and physical device

Gemini uses mocked responses in the offline suite. Live model availability, provider latency and account-specific quota require an authorized key entered directly in Mate under **Mind → Tools & Privacy → Gemini Brain**.

The [C51 test plan](PHYSICAL_DEVICE_TEST_PLAN.md) covers migration on Android SQLite, Keystore, Compose, foreground services, voice and acoustic behavior, real scheduling, Quiet Guard, communications, backup and measured resource use. `WorkflowPersistenceTest`, `MissionMutationDatabaseTest`, `RoomMigrationAndBackupTest`, `MateTasksStoreMigrationTest`, `ApiKeyVaultInstrumentedTest`, `Phase5LifecycleInstrumentedTest`, `MateCommandSchedulingTest` and `DotExperienceUiTest` cover isolated Android cases. The voice and app-control suites add acoustic, overlay and installed-app checks. Select each test explicitly after reviewing its device side effects.
