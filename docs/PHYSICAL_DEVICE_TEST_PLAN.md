# Physical C51 test plan

Start after Phase 14 authorization. Identify the real C51, check package and signing compatibility, and install in place while retaining data. Enter the Gemini API key in Mate. Use a minimal structured generation request to verify the connection.

Test offline commands, multilingual and conversational inputs, multi-step workflows, authorized WhatsApp communication including the literal `helo`, locked and rebooted scheduling, Quiet Guard with a consenting second phone, privacy and backup, and actual voice and performance. For communications record the exact observed interface evidence. For CPU, RAM, battery and timing record the environment, build and observation window with each measurement.

The Phase 0 instrumentation source compiled. Running those tests and collecting physical evidence remain pending. The campaign uses the physical C51.

## Scheduled missions

- Schedule a local battery check followed by a screen action in Run quietly mode. Verify the battery step runs, the screen step waits, and Run now resumes the saved workflow at the waiting step.
- Enable foreground interaction for a new mission. Observe Android's activity launch behavior and the previous app's visibility. Repeat while a call, protected app, or system permission prompt is active.
- Exercise short deadlines with a locked screen, delayed unlock, and an expired outgoing message. Verify expiry prevents a send even through Run now or an older approval notification.
- Reboot and observe Mate before and after first unlock. Verify the saved missions and deadlines recover after credential-protected storage becomes available. Powered-off actions wait for Android and Mate to run again, subject to expiry. [Android Direct Boot](https://developer.android.com/privacy-and-security/direct-boot)
- Compare alarm behavior with exact-alarm access granted and denied, under battery restriction, and after a time or time zone change. Record the alarm method and how late each observed callback ran. [Android scheduling guidance](https://developer.android.com/develop/background-work/services/alarms)
- Edit a future fixture mission's actions, time, execution mode, and deadline. Verify the previous alarm cannot trigger the new workflow early, and that an old approval cannot resume the edited mission. Check the schedule after restarting Mate.
- Observe workflow steps and outcome evidence in Missions and history. Cancel a waiting fixture without changing its previous recorded results. Exercise scoped deletion with isolated chat, audit, alias, and Quiet Guard fixtures.

## Network and credentials

- Run the isolated Android Keystore instrumentation fixture. Verify random sealing, authenticated decryption, and rejection of modified ciphertext.
- Enter an authorized test key inside Mate. Verify masked entry, set and remove operations, and that changing the HTTPS origin requires binding the key again.
- Check that Privacy Mode and Offline Mode stop connector traffic. Switch policy while a test request is active and verify cancellation. Use a local test endpoint or an explicitly approved provider request.
- Inspect log and backup artifacts using test fixtures. Record whether any credential values were exposed and verify Android backup and transfer exclusions.

## Gemini Brain

- Check the installed settings before entering the key. Verify that local facts, aliases and supported workflows use no Gemini request.
- Authorize a minimal structured test with the key entered in Mate. Record the chosen model, observed HTTP outcome, token counts when supplied, and elapsed time without logging payload or key.
- Use an unfamiliar phrase with a safe device action, review the local proposal, then confirm it. Verify expiry, cancellation and switching chat prevent confirmation of the old proposal.
- Test a quoted synthetic literal and distinct fixture recipient. Verify the proposal and ordinary communication approval show the original literal and recipient. Observe the real execution evidence after any separately authorized send.
- Check that disabling cloud assistance or switching Privacy Mode or Offline Mode stops new requests, including during an in-flight test. Confirm that protected app policy still applies and that a model error returns local clarification.

## Quiet Guard

- On a consenting second phone, place SIM calls from a matched number, an unmatched number and a different full number with a similar suffix. Record behavior with and without the Call Screening role and measure whether the first alert was visible. [Android call screening](https://developer.android.com/reference/android/telecom/CallScreeningService)
- Test WhatsApp notification decline and the corroborated Accessibility fallback. Use distinct similarly named contacts and a duplicate displayed name. Observe whether the call is declined, rings, or remains unresolved, on both devices.
- Exercise the notification, SMS notice, WhatsApp notice and activity-recording settings independently. Verify that the notice text matches the request and record delivery only if observed separately.
- Test optional ringer and Do Not Disturb changes. Change each setting manually during the temporary change and verify the user's setting survives restoration. Observe startup recovery after intentionally interrupting an isolated test.

## Voice

- Measure from the `Bro` wake phrase to the short acknowledgment and from microphone readiness to timeout. Test the default five-second start window, a saved custom duration and the configurable clarification window. Begin a command before the deadline and finish speaking after it.
- Test press-to-speak, wake activation, a text command followed by a spoken confirmation in the same conversation, a Gemini request indicator, and `Go to sleep`. Verify that sleep releases the microphone.
- Play speech that contains wake and cancellation words. Check that Mate ignores its own output. Test a real user's Stop interruption with acoustic echo cancellation when available, and the Stop task controls during embedded playback and an active request.
- Compare idle standby, repeated commands and sleep with matched screen, volume, network and power settings. Record signal of microphone use, wake CPU, battery change and embedded voice throughput. Record actual speech recognition separately from injected transcript and prerecorded fixture tests.

## Brain Backup

- Run the isolated Room fixtures against the installed build. Verify previous schedules and enabled Quiet Guard rules survive the additive migration.
- Test v1 and v2 backups with synthetic data. Review the itemized preview without writing, reject an incorrect passphrase and a damaged file, then restore selected groups and compare their counts. Confirm existing schedules and the Gemini key remain intact.
- Restore synthetic trust rules and Quiet Guard entries with explicit confirmation. Verify they stay disabled until reviewed in settings. Verify restored standing missions are paused.
- Observe export and preview time at a representative snapshot size. If alias finalization is interrupted in an isolated fixture, verify startup recovery and the retry or discard controls.
