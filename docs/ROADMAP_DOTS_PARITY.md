# Roadmap: Mate to OpenAI "dots" parity (mobile only)

Reference product: OpenAI **dots**, always-on personal agents in ChatGPT (launched late September 2026). The feature list below comes from press coverage and one hands-on demo (TechCrunch, Android Authority, MindStudio, Geeky Gadgets; Oct 2026). It is not OpenAI documentation, so re-check each item before you build it.

## 1. What a dot is (the target)

| # | Dot capability | Source of the claim |
|---|---|---|
| T1 | One named, persistent entity with one continuous conversation (not many chats) | TechCrunch, Android Authority |
| T2 | Always on: works in the background and reaches out first (text, call, notification) | all |
| T3 | Proactive research on a cadence: reviews memory, conversations and granted resources, then proposes actions (read-only tools) | TechCrunch, Android Authority |
| T4 | Scheduled and recurring tasks: morning briefing, price tracker, weekly report; a "Scheduled" list and a "Recent Activity" view | Geeky Gadgets |
| T5 | Memory plus **Custom Rules**: what it may do alone, what needs approval, what it must never do | Geeky Gadgets, Android Authority |
| T6 | Connectors: Gmail, Google Calendar, iCloud mail and calendar, Slack, Teams, texts, 4,000+ plugin apps | Android Authority, MindStudio |
| T7 | Its own cloud computer and browser; user can watch and take over | Android Authority, Geeky Gadgets |
| T8 | Same agent continues across channels (app, Slack, Teams, phone) | Android Authority |
| T9 | Safety: asks before risky actions, sensitive actions stay with the user, no payments yet | all |
| T10 | Setup on desktop first; voice and phone calls with low latency | Geeky Gadgets, MindStudio |

Reported weaknesses to beat, not copy: alerts arrive late (a calendar conflict flagged 3 minutes before the event), rules are not reliably obeyed, permission prompts are too frequent, controls are coarse, and data use is unclear.

## 2. Where Mate stands today

Already in place (verified in the code):
- On-device command engine with English, Urdu and Roman Urdu parsing, unlimited and-chaining, a 100-command pack and trained autocomplete (`engine/commands`).
- Auton reasoner and ReAct loop, tool registry, resumable DAG workflows, subagents (`engine/tools`).
- 3-layer memory with commitments (`MemoryEngine`, `MateTasksStore`).
- Missions, scheduled and recurring chains, reminders, briefings, attention budget and trigger bus (`ProactiveEngine.kt`, `ReminderScheduler`).
- Tiered autonomy T0 to T3, approvals, audit log and undo (`AutonomyManager`).
- Phone control through accessibility, WhatsApp, notification reader and reply, call screening (`MateControls`, `CommunicationActions`).
- Voice wake word, offline TTS and STT (`BroVoiceService`).
- Opt-in Gemini Brain that only proposes one structured command; LAN LLM and MCP bridge behind a strict network gate (`NetworkPolicyGate`).
- Pulse, Missions and Mind screens.

Main gaps against dots: Mate has no persistent named entity (T1), its LLM only proposes a single command and cannot run a multi-step plan (T3), there are no Gmail, Slack or Teams connectors (T6), rules are a fixed policy and not user-written (T5), it cannot text or call the user (T2, T10), and there is no live activity or take-over view (T7).

Mobile-only adaptation of T7: the dot's "cloud computer" becomes the phone itself (accessibility control, already built) plus an optional cloud brain using the user's own API key.

## 3. Roadmap, one step at a time

Do the steps in order. Each step ends with a "Done when" check so you know it is finished.

### Step 1. Stabilise the base (1 to 2 weeks)
- Improve: run the instrumented tests on a real phone and fix failures; raise `targetSdk` to 35 and re-test foreground services, exact alarms and edge-to-edge; move kapt to KSP; update Compose, Room and Activity.
- Improve: split `ActionOrchestrator` (1,000 lines), `MateToolRegistrar` (about 1,000) and `MateTasksStore` (about 1,300) into smaller files before they grow further.
- Improve: crash and error reporting that stays on the device (a local log screen in Mind).
- Done when: CI is green, device tests pass, and the app builds at target 35.

### Step 2. A named, persistent "dot" (T1)
- Add: onboarding that asks the user to name the dot and pick a personality (tone, formality, language).
- Add: a single continuous thread. Keep history search, but remove "new chat" as the main concept; the dot always resumes the same conversation.
- Add: store the name and persona in `AgentPreferences` and inject them into every prompt and spoken reply.
- Commands: "call yourself <name>", "be more formal", "be shorter", "reply in Urdu", "what is your name", "forget this conversation".
- Improve: the orb in Pulse shows the dot's state (idle, thinking, working, needs approval).
- Done when: the user names the dot, restarts the app, and finds the same thread and persona.

### Step 3. A real agent brain (T3, T7)
- Add: a planner loop where an LLM (Gemini, LAN model or a user-supplied OpenAI-compatible endpoint) chooses tools from `ToolRegistry` step by step, with a step limit and a token budget. Today Gemini only returns one proposed command.
- Add: per-step policy check through `AutonomyPolicyEngine`, so every tool call keeps its risk tier and approval.
- Add: a pure on-device fallback so the dot still handles the existing command set offline.
- Add: a tool description format the LLM can read (name, arguments, risk tier) generated from the registry.
- Commands: "figure out how to <goal>", "plan <goal> and ask me before you act", "do it step by step".
- Improve: show the plan before running it, and let the user edit or cancel steps (builds on the existing DAG engine).
- Done when: a goal such as "find a free slot next week and draft a message to Sara" runs as a multi-step plan with approvals.

### Step 4. Custom Rules (T5, T9)
- Add: a Rules screen in Mind where the user writes rules in plain language ("always ask before sending a message", "never open banking apps", "reply to my brother without asking").
- Add: compile each rule into a structured rule the policy engine enforces in code (tool, scope, tier, allow, ask or never). The LLM may help translate, but enforcement must not depend on the LLM. This fixes the reported weakness that dots do not reliably follow rules.
- Add: a rule tester ("what would you do if…?") and a log of which rule fired for each action.
- Commands: "add a rule: …", "list my rules", "remove rule 3", "pause rule 3", "why did you ask me?".
- Improve: map today's trust rules (`TrustRuleEntity`) into this screen so there is one place for permissions.
- Done when: a written rule blocks or allows an action deterministically and the audit log names the rule.

### Step 5. Memory the user can see and control (T5)
- Add: a Memory manager: browse, edit, pin, forget and export memories, grouped by person, place, preference and commitment.
- Add: "why do you know this?" showing the source of each memory.
- Add: memory-aware prompts so the brain in Step 3 receives only the relevant memories.
- Commands: "remember that…", "forget that…", "what do you know about <person>", "what did I tell you about <topic>", "stop remembering <topic>".
- Improve: per-category switches (never remember health, finance or contacts).
- Done when: the user can find, correct and delete any stored fact from one screen.

### Step 6. Proactive research and timely alerts (T2, T3)
- Add: a periodic review job that reads memory, commitments, calendar and notifications with read-only tools and creates suggestions, not actions.
- Add: exact-time alerts. Schedule an alarm for "30 minutes before" every calendar event and deadline instead of relying on a 15-minute sweep, to avoid the late alerts dots had.
- Add: conflict detection (two events overlap, travel time too short, deadline with no work scheduled).
- Add: a Suggestions inbox in Pulse (accept, snooze, never show this kind again).
- Commands: "what should I know today", "what is coming up this week", "any conflicts tomorrow", "stop suggesting <kind>".
- Improve: keep the attention budget and Quiet Hours; learn from dismissals.
- Done when: a double-booked event is flagged at least an hour before it starts.

### Step 7. Calendar and contacts on the device (T6)
- Add: read and write the system calendar through `CalendarContract` (permission request flow, no cloud needed). Check whether the existing `CalendarOp` command uses the system calendar or an internal list, and move it to the system calendar.
- Add: read contacts with permission (already partly present) for people-aware memory.
- Commands: "what is on my calendar tomorrow", "move my 3 pm to 4", "block two hours for focus on Friday", "when am I free this week", "cancel my meeting with <name>", "add <event> on <date> at <time>".
- Done when: the dot reads and edits events that also show in Google Calendar on the phone.

### Step 8. Email connectors (T6)
- Add: Gmail through OAuth 2.0 with PKCE (read-only first, then send with approval); IMAP as a generic option; iCloud through app-specific passwords.
- Add: store tokens in the existing Keystore vault (`ApiKeyVault`) and add each host to the network allowlist.
- Commands: "any important email", "summarise my unread mail", "what did <name> email me", "draft a reply to <name>", "send it" (always approval), "archive newsletters".
- Improve: mail content is redacted before it goes to any cloud model, using the existing `OutboundPayloadSanitizer`.
- Done when: a daily briefing includes the three most important emails and sending always asks first.

### Step 9. Team and chat connectors (T6, T8)
- Add: Slack (OAuth, read channels and threads, post with approval), Microsoft Teams, Telegram bot (user's own token).
- Add: a generic MCP client over HTTPS (today the bridge is LAN-only or allow-listed) so users can plug in more tools, plus a connector catalogue screen with per-connector permissions.
- Commands: "summarise #<channel>", "who is blocking <project>", "post <text> in #<channel>", "what did <name> say in Slack".
- Done when: the user can ask about a Slack thread from Pulse and get a summary.

### Step 10. Scheduled and recurring tasks, dots style (T4)
- Add: a "Scheduled" tab in Missions with pause, resume, edit, run now and last result (the pause flag already exists on chains).
- Add: ready-made templates: morning briefing (calendar plus mail plus weather), evening wrap-up, price tracker, weekly report, "check <app or site> every few days".
- Add: finish the web monitor (`WebMonitorOp`): fetch a page, store a baseline, alert on change (needs the network allowlist and user consent).
- Add: a "Recent Activity" view with live status for tasks that are running now.
- Commands: "every weekday at 7 give me a briefing", "tell me if <page> price changes", "every Monday summarise my week", "pause all schedules", "run my briefing now", "what did you do while I was away".
- Done when: a recurring task runs on time after a reboot and shows its result in Recent Activity.

### Step 11. The dot reaches out: messages and calls (T2, T10)
- Add: proactive notifications with inline reply (`RemoteInput`) so the user can answer the dot from the shade.
- Add: a "call me" feature: a self-managed telecom connection so the dot can ring the user for urgent items, with a daily cap and Quiet Hours respect.
- Add: low-latency live voice conversation (streaming speech in and out, barge-in) on top of the existing wake word and TTS.
- Add: optional SMS reply and compose with approval (note the Google Play restrictions in Step 15).
- Commands: "call me if <condition>", "text me when <condition>", "don't call me before 9", "read my messages", "reply <text>", "text <name> that <message>".
- Done when: an urgent alert rings the phone, the user answers by voice, and the dot acts on the reply.

### Step 12. Live activity, take-over and read-only mode (T7, T9)
- Add: a live Activity screen with a step-by-step timeline, a Stop button, and a "take over" button that pauses the dot at the current screen.
- Add: a global Read-only switch (the dot may look and suggest, never act), plus per-connector read-only.
- Add: an on-screen indicator while the dot controls the phone (the overlay exists in `MateControls`; extend it).
- Commands: "stop", "take over", "go read-only", "go back to normal", "show what you are doing", "undo that".
- Improve: reduce approval fatigue: group several approvals into one summary, remember choices through rules (Step 4).
- Done when: the user can watch a multi-step task, pause it, finish it by hand and let the dot continue.

### Step 13. Everyday-life skills (T6, the "4,000 apps" gap)
Mate cannot match 4,000 plugins, so cover the highest-value mobile tasks natively:
- Travel and rides: open maps with a route, share ETA, find nearby places.
- Food and shopping: build a cart in a delivery app up to the checkout screen; the user pays.
- Media: play and search in Spotify and YouTube, control playback.
- Documents: read a PDF or photo with ML Kit, summarise, extract dates into the calendar.
- Notes and lists: shared checklists, voice notes to tasks.
- Commands: "find a flight to <city> next Friday and compare three", "order my usual from <app> but stop at checkout", "add the date on this photo to my calendar", "navigate to <place> and tell <name> my ETA".
- Done when: each skill works end to end on a real phone and stops before any payment.

### Step 14. Share across devices (T8) (optional, later)
- Add: a small relay or direct sync so the same dot thread can continue in Telegram, Slack or a desktop companion. This is the first step that needs a backend; keep it end-to-end encrypted and optional.
- Add: multiple dots (work, personal) as profiles with separate memory and rules.
- Done when: a message sent from a second channel continues the same thread on the phone.

### Step 15. Launch readiness
- Google Play policy: accessibility API use needs a declaration and in-app disclosure; SMS and call-log permissions need an approved use case or a direct-install channel. Decide early between Play and direct APK distribution.
- Privacy: a data-use page inside the app, a one-tap export and delete of all data, and a log of every outbound request (the network audit exists).
- Localisation: full Urdu and Roman Urdu UI, not just commands.
- Accessibility, widgets and a quick-settings tile ("Ask dot"), lock-screen shortcut, share-sheet target.
- Performance and battery: measure background cost of Steps 6, 10 and 11.
- Done when: a closed beta runs for two weeks without a data loss or a runaway background job.

## 4. Suggested order and size

| Phase | Steps | Result |
|---|---|---|
| A. Foundation | 1 | Stable, tested base |
| B. Identity and brain | 2, 3, 4, 5 | A named dot that plans, obeys written rules and shows its memory |
| C. Awareness | 6, 7, 8 | Calendar and mail aware, timely alerts |
| D. Reach | 9, 10, 11 | Team tools, recurring work, texts and calls |
| E. Trust and breadth | 12, 13 | Live control, read-only mode, daily-life skills |
| F. Scale | 14, 15 | Cross-device, multiple dots, store launch |

Phases A and B give the most visible gain. Do not start Step 11 (calls and texts) before Step 4 (rules) and Step 12 (read-only and take-over): reaching out is only safe once the user controls what the dot may do.

## 5. New command inventory (all steps)

Identity: call yourself, be more formal or shorter, reply in <language>, what is your name, forget this conversation.
Brain: figure out how to, plan and ask first, do it step by step.
Rules: add, list, remove, pause a rule; why did you ask me.
Memory: remember, forget, what do you know about, stop remembering.
Awareness: what should I know today, what is coming up, any conflicts, stop suggesting.
Calendar: what is on my calendar, move, block time, when am I free, cancel, add event.
Email: any important email, summarise unread, draft a reply, send it, archive.
Team: summarise a channel, who is blocking, post in a channel.
Scheduled: every <time> do <task>, tell me if <page> changes, pause all, run now, what did you do while I was away.
Reach out: call me if, text me when, do not call before, read my messages, reply, text <name>.
Control: stop, take over, go read-only, show what you are doing, undo that.
Life skills: find flights and compare, order but stop at checkout, add a date from a photo to the calendar, navigate and share ETA.

Each new command needs three things: an `AgentCommand` type in `engine/commands`, a parser pattern with tests in both English and Urdu forms, and an executor with a risk tier in `MateToolRegistrar`.
