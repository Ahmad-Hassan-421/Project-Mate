# Mate for Android

Phase 06 adds silent local command capture, full voice shutdown on Sleep, Show Names, grouped settings, a searchable Features catalog, and an offline Compose splash. See the [phase-by-phase verification report](docs/PROMPT06_REVERIFICATION_REPORT.md).

Mate 0.8.2 runs typed local commands, launches supported apps, and supports on-device English speech recognition. Turn on the top-center **Voice activation** switch while Mate is open, then use it outside the app by saying **Bro** or **Hey Mate**. Wait for **On your command sir** and the ready status, then give an order. The microphone notification includes **Off**. Mate includes the offline British English male voice for arm64 devices. See [voice activation details](docs/VOICE_ACTIVATION.md).

**Chats** opens the side panel for new and saved conversations. **Activities** at its bottom groups results by local calendar day. **Delete chat history** removes exchanges and linked activity records for the selected range after confirmation. Existing 0.1.0 conversations use the same Room schema.

## Use a screen command

1. Open **Screen controls** in chat. In Android Accessibility settings, enable **Mate screen controls** and assign it to the accessibility shortcut/button.
2. Open the target app. Say “Bro”, wait for the acknowledgement, then say “What can I click?” or “Show buttons”.
3. Say “Click Search”, “Tap number 3”, “Scroll down” or “Swipe left”. Actions use a fresh accessible screen, with exact labels preferred and a 75% composite fuzzy threshold for unique low-risk targets.
4. Use **Chats → Screen Explorer** for the last external inventory, or enable its floating **Explore** entry for a live panel over another app. The accessibility shortcut opens Mate Quick Controls when no reviewed screenshot task is pending. When the screen changes, say “Refresh buttons” for a fresh number mapping.
5. Optional screenshot fallback still uses a reviewed shortcut action on Android 14+. Screenshots remain in memory. Protected windows and ambiguous targets can prevent execution. Right and left navigate adjacent content. Up advances and down goes back through a scrollable feed.
6. NayaPay and Android Settings are protected from Mate's launch and screen-control commands.

The APK has no cloud endpoint or provider credentials. Speech requires Android 12+ and a compatible installed English model. Quiet background waiting uses the bundled Vosk recognizer. After an answer, a ten-second command-start window returns to Bro standby. “Go to sleep” turns Voice Activation off and releases the microphone. Turn the switch back on to use wake words again. Use **Open WhatsApp** or an installed launcher name to open an app directly with screen controls connected. **Close app** returns Home. Settings voice commands are blocked. See [app control details](docs/APP_CONTROLS.md).

See [build instructions](BUILD_AND_RUN.md) and the [worksheet](docs/IMPLEMENTATION_WORKSHEET.md).
