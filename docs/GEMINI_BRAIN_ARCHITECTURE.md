# Gemini Brain architecture

Mate tries Auton’s local interpretation first. Unrecognized or ambiguous commands can reach Gemini Brain after consent and the exact-host network check. A validated proposal is staged in the current session. The user reviews the local description and confirms before Mate runs it through its existing permissions, trust and action checks.

## Native REST contract

- Gemini Brain uses `POST /v1beta/models/{model}:generateContent` at `https://generativelanguage.googleapis.com`, authenticated with `x-goog-api-key`. Hydrogen is the primary model. An optional Flash-Lite request can follow a model, configuration or server failure. Google publishes both IDs and structured output support. [REST reference](https://aistudio.google.com/api-reference/generate-content) [Hydrogen model](https://aistudio.google.com/docs/models/gemini-4-hydrogen) [Flash-Lite model](https://aistudio.google.com/docs/models/gemini-3.5-flash-lite)
- Hydrogen uses `LOW` for ordinary requests and `MEDIUM` for complex ones. Flash-Lite uses `MINIMAL` for ordinary requests and `MEDIUM` for complex ones. The request selects JSON with `responseMimeType` and `responseJsonSchema`, the JSON Schema field in the native REST reference. The schema uses the documented subset. [Thinking levels](https://aistudio.google.com/docs/thinking) [Generation configuration](https://aistudio.google.com/api-reference/generate-content#Resource:GenerationConfig) [JSON Schema support](https://aistudio.google.com/docs/structured-output#json-schema-support)
- Instance-specific entitlement, quotas and latency require the approved on-device connection test. Mate caps timeout, body sizes and output tokens locally. It makes at most one request to each configured model per interpretation. Authentication failures, timeouts, quota responses and malformed output end that interpretation attempt.

## Validation and execution

The request carries a normalized subset of command vocabulary and opaque references. Request-scoped references preserve quoted literals, names and times on the device. Known sensitive terms, unsupported literal framing and user inputs without enough command vocabulary stay local. The cloud path receives no conversation history, screen, memory, notifications or contact list. Gemini keys are sealed with a separate Android Keystore alias in the credential store excluded from backup.

The versioned response has an interpretation status and a bounded tool proposal. The validator accepts only registered tools from its explicit interpretation catalog, checks exact types and fields, resolves request references locally and rejects missing edges, cycles, invalid time references, and unrepresentable conditions. Free-form model instructions and clarification text never enter the executor. Mate generates local clarification text from supported fields. Accepted dependency order becomes the normal Mate workflow order. Schedules go through the existing mission path, which allocates persistent IDs locally.

The proposal expires after 30 seconds or on network-policy change and is bound to the originating chat. The user can say or type `Run suggested command` to authorize the displayed proposal. Protected app checks and communication approvals still apply at execution. The first authenticated request belongs to the approved device campaign.

## Phrase learning

With learning enabled, a user-reviewed phrase can become a local lesson after verified execution. Eligible lessons are limited to device facts and torch on or off, with no request references and a pattern matching the minimized command. The memory list shows verified uses and can forget individual lessons. These lessons reuse local parsing and require no weight updates.

## Settings and request accounting

Mind → Tools & Privacy → Gemini Brain exposes consent, Keystore-backed key management, the documented model choices, reasoning, phrase learning, cloud cancellation and usage. Smart Assistance is the suggested mode after opt-in. Offline Only and Privacy Mode block Gemini. Enabling Gemini leaves the app-wide Network Mode under the user's control. The Gemini host can be added to the allowlist directly from the panel.

Test connection sends a synthetic request that expects exactly a JSON object containing `connected: true`. A successful HTTP response alone is insufficient. Verification applies to the current configuration, and the last successful test time is retained as historical metadata. Request cancellation affects Gemini calls and invalidates pending Gemini offers.

The app defaults to 20 Gemini attempts per device-local day. Every generation attempt, including a synthetic test or fallback, reserves a slot before transport. Usage records contain local counts, elapsed time, returned model metadata and token counts supplied by Google. Google account billing determines actual charges and data-handling terms. [Google Gemini API terms](https://aistudio.google.com/docs/terms)
