# App opening and screen controls in Mate 0.4.0

Mate queries installed launchable applications dynamically and groups launcher activities by package. Commands match the launcher label or package name, ignoring letter case, spaces and punctuation. An optional “the” prefix and “app” suffix are accepted. Missing or ambiguous names produce a clarification. Apps without launchable activities cannot be opened by this catalog.

Open requests for setting, settings, Android settings, system settings, com.android.settings, Settings launcher labels and packages ending in .settings are refused with “I dont have access to open this app”. The explicit Screen controls setup button remains a user-operated entry to accessibility configuration.

When the accessibility service is connected, the command executor starts the launch intent through that service and waits up to five seconds to observe the requested package in the foreground. There is no notification launch step. With accessibility disconnected, commands from a visible Mate Activity can still launch apps, while background commands explain the missing service. A locked device must be unlocked first.

“Close app”, “Close this app” and “Close Calculator” use Android's Home global action and verify the launcher package. A named close command checks that the named app is currently foreground. This leaves the app and returns Home. Android continues to manage its background process.

Click, semantic scrolling and directional gestures retain their existing single-action review. Give the command, switch to its target app, invoke Mate's accessibility shortcut, then review and run. Matching and gesture bounds come from the current window. These actions require a fresh unlocked screen and refuse protected targets.

## Verification record

On 2026-11-01, both AppControlDeviceTest tests passed on C51 Android 14. Verified direct opening of Calculator and Chrome, close-to-Home for both apps, four blocked Settings requests, matching the installed launchable catalog by package, left/right swipe page changes, semantic click changing the button state, and scroll changing the list position. Existing permission was reconnected after instrumentation restarts. Temporary test APK and test history were removed afterward. Other individual installed apps and spoken app-name accuracy remain user trials.

Tests on the connected C51 use Calculator and Chrome for direct opening and close-to-home, enumerate the installed launcher catalog to check package matching, and reject four Settings aliases. A temporary test application provides a labelled button, vertical list and horizontal page state for click, scroll and left/right swipe checks. Test command records are removed after each test.

Android marked the accessibility connection crashed during package replacement and instrumentation process restarts. The already-granted selection was disconnected and restored during testing. Recheck the service connection if a future update shows enabled permission but unavailable controls.
